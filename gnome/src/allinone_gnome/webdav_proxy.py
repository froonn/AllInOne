"""Streaming HTTP/1.1 loopback proxy for WebDAV (/dav/* -> pinned TLS upstream)."""

from __future__ import annotations

import asyncio
import logging
from urllib.parse import urlsplit, urlunsplit

from .models import ActiveRoute
from .router import RouteManager
from .tls_client import CertificatePinningError, open_pinned_connection

LOGGER = logging.getLogger(__name__)

CHUNK_SIZE = 65536
HEADER_LIMIT_BYTES = 65536

_HOP_BY_HOP_HEADERS = frozenset(
    {
        "connection",
        "keep-alive",
        "proxy-authenticate",
        "proxy-authorization",
        "te",
        "trailer",
        "trailers",
        "upgrade",
        "expect",
    }
)


def rewrite_destination_header(
    value: str,
    *,
    upstream_host: str,
    upstream_port: int,
) -> str:
    """Rewrite WebDAV Destination URL from local proxy origin to upstream HTTPS origin."""
    trimmed = value.strip()
    if trimmed.startswith("/"):
        return trimmed
    parts = urlsplit(trimmed)
    if not parts.scheme or not parts.netloc:
        return trimmed
    host_port = (
        f"[{upstream_host}]:{upstream_port}"
        if ":" in upstream_host and not upstream_host.startswith("[")
        else f"{upstream_host}:{upstream_port}"
    )
    return urlunsplit(("https", host_port, parts.path, parts.query, ""))


def rewrite_location_header(
    value: str,
    *,
    upstream_host: str,
    upstream_port: int,
    proxy_host: str,
    proxy_port: int,
) -> str:
    """Rewrite upstream absolute Location URLs back to the local loopback proxy."""
    parts = urlsplit(value.strip())
    if not parts.scheme or not parts.netloc:
        return value
    expected_hosts = {upstream_host, f"[{upstream_host}]"}
    if parts.hostname in expected_hosts and (parts.port or 443) == upstream_port:
        return urlunsplit(
            ("http", f"{proxy_host}:{proxy_port}", parts.path, parts.query, parts.fragment)
        )
    return value


def _is_allowed_proxy_path(target: str) -> bool:
    """Restrict the unauthenticated loopback proxy strictly to /dav and /dav/*."""
    path = urlsplit(target).path
    return path == "/dav" or path.startswith("/dav/")


async def _write_simple_error(
    writer: asyncio.StreamWriter,
    status: int,
    reason: str,
    message: str,
) -> None:
    body = (message + "\n").encode("utf-8")
    raw = (
        f"HTTP/1.1 {status} {reason}\r\n"
        f"Content-Type: text/plain; charset=utf-8\r\n"
        f"Content-Length: {len(body)}\r\n"
        f"Connection: close\r\n"
        f"\r\n"
    ).encode("latin-1") + body
    writer.write(raw)
    await writer.drain()


async def _read_headers(
    reader: asyncio.StreamReader,
    *,
    timeout: float,
) -> tuple[str, list[tuple[str, str]]] | None:
    """Read an HTTP/1.1 start line + headers. Returns None on clean EOF."""
    first_line = await asyncio.wait_for(reader.readline(), timeout=timeout)
    if not first_line:
        return None
    start_line = first_line.decode("latin-1").rstrip("\r\n")
    headers: list[tuple[str, str]] = []
    total = len(first_line)
    while True:
        line = await asyncio.wait_for(reader.readline(), timeout=timeout)
        if not line:
            raise EOFError("Unexpected EOF while reading HTTP headers")
        total += len(line)
        if total > HEADER_LIMIT_BYTES:
            raise ValueError("HTTP headers exceed maximum size")
        if line in (b"\r\n", b"\n"):
            break
        decoded = line.decode("latin-1").rstrip("\r\n")
        if ":" in decoded:
            name, val = decoded.split(":", 1)
            headers.append((name.strip(), val.strip()))
    return start_line, headers


async def _stream_exact(
    src: asyncio.StreamReader,
    dst: asyncio.StreamWriter,
    length: int,
    *,
    timeout: float,
) -> None:
    remaining = length
    while remaining > 0:
        to_read = min(CHUNK_SIZE, remaining)
        chunk = await asyncio.wait_for(src.read(to_read), timeout=timeout)
        if not chunk:
            raise EOFError(f"Unexpected EOF with {remaining} bytes remaining")
        dst.write(chunk)
        await asyncio.wait_for(dst.drain(), timeout=timeout)
        remaining -= len(chunk)


async def _stream_chunked(
    src: asyncio.StreamReader,
    dst: asyncio.StreamWriter,
    *,
    timeout: float,
) -> None:
    """Forward an HTTP/1.1 chunked body chunk-by-chunk without full buffering."""
    while True:
        size_line = await asyncio.wait_for(src.readline(), timeout=timeout)
        if not size_line:
            raise EOFError("Unexpected EOF while reading chunk size")
        size_token = size_line.split(b";", 1)[0].strip()
        chunk_size = int(size_token, 16)
        dst.write(size_line)
        if chunk_size == 0:
            while True:
                trailer = await asyncio.wait_for(src.readline(), timeout=timeout)
                dst.write(trailer)
                if trailer in (b"", b"\r\n", b"\n"):
                    break
            await asyncio.wait_for(dst.drain(), timeout=timeout)
            return

        remaining = chunk_size
        while remaining > 0:
            data = await asyncio.wait_for(
                src.read(min(CHUNK_SIZE, remaining)), timeout=timeout
            )
            if not data:
                raise EOFError("Unexpected EOF inside HTTP chunk")
            dst.write(data)
            await asyncio.wait_for(dst.drain(), timeout=timeout)
            remaining -= len(data)

        crlf = await asyncio.wait_for(src.readexactly(2), timeout=timeout)
        dst.write(crlf)
        await asyncio.wait_for(dst.drain(), timeout=timeout)


class WebDavLoopbackProxy:
    """Localhost-only HTTP/1.1 streaming reverse proxy into the pinned TLS Android WebDAV."""

    def __init__(
        self,
        route_manager: RouteManager,
        *,
        host: str = "127.0.0.1",
        port: int = 18080,
        connect_timeout: float = 4.0,
        io_timeout: float = 60.0,
    ) -> None:
        self._route_manager = route_manager
        self._host = host
        self._port = port
        self._connect_timeout = connect_timeout
        self._io_timeout = io_timeout
        self._server: asyncio.AbstractServer | None = None
        self._bound_port: int = port

    @property
    def host(self) -> str:
        return self._host

    @property
    def port(self) -> int:
        return self._bound_port

    @property
    def dav_url(self) -> str:
        return f"dav://{self._host}:{self._bound_port}/dav/"

    @property
    def http_dav_url(self) -> str:
        return f"http://{self._host}:{self._bound_port}/dav/"

    @property
    def is_running(self) -> bool:
        return self._server is not None and self._server.is_serving()

    async def start(self) -> int:
        if self._server is not None:
            return self._bound_port
        self._server = await asyncio.start_server(
            self._handle_client,
            host=self._host,
            port=self._port,
            reuse_address=True,
        )
        sockets = self._server.sockets
        if sockets:
            self._bound_port = int(sockets[0].getsockname()[1])
        LOGGER.info("WebDAV loopback proxy listening on %s", self.http_dav_url)
        return self._bound_port

    async def stop(self) -> None:
        if self._server is None:
            return
        self._server.close()
        await self._server.wait_closed()
        self._server = None

    async def _open_upstream(
        self,
    ) -> tuple[ActiveRoute, asyncio.StreamReader, asyncio.StreamWriter] | None:
        device = self._route_manager.device
        route = self._route_manager.active_route
        if route is None:
            route = await self._route_manager.select_best_route()
        if route is None:
            return None

        try:
            reader, writer = await open_pinned_connection(
                route.candidate.host,
                route.candidate.port,
                device.cert_sha256,
                timeout=self._connect_timeout,
            )
            return route, reader, writer
        except CertificatePinningError:
            raise
        except Exception as exc:
            LOGGER.info(
                "Upstream %s failed (%s); re-running route cascade",
                route.candidate.authority,
                exc,
            )
            refreshed = await self._route_manager.select_best_route()
            if refreshed is None:
                return None
            reader, writer = await open_pinned_connection(
                refreshed.candidate.host,
                refreshed.candidate.port,
                device.cert_sha256,
                timeout=self._connect_timeout,
            )
            return refreshed, reader, writer

    async def _handle_client(
        self,
        client_reader: asyncio.StreamReader,
        client_writer: asyncio.StreamWriter,
    ) -> None:
        try:
            while True:
                try:
                    parsed = await _read_headers(client_reader, timeout=self._io_timeout)
                except (asyncio.TimeoutError, EOFError, ConnectionResetError):
                    return
                if parsed is None:
                    return

                start_line, req_headers = parsed
                parts = start_line.split(" ")
                if len(parts) != 3 or not parts[2].startswith("HTTP/"):
                    await _write_simple_error(
                        client_writer, 400, "Bad Request", "Malformed HTTP request line"
                    )
                    return
                method, target, version = parts

                if not _is_allowed_proxy_path(target):
                    await _write_simple_error(
                        client_writer,
                        404,
                        "Not Found",
                        "AllInOne loopback proxy only forwards /dav/* requests",
                    )
                    return

                keep_alive = await self._proxy_single_request(
                    method=method,
                    target=target,
                    version=version,
                    req_headers=req_headers,
                    client_reader=client_reader,
                    client_writer=client_writer,
                )
                if not keep_alive:
                    return
        except Exception as exc:
            LOGGER.debug("Proxy client session closed with error: %s", exc)
        finally:
            client_writer.close()
            try:
                await client_writer.wait_closed()
            except Exception:
                pass

    async def _proxy_single_request(
        self,
        *,
        method: str,
        target: str,
        version: str,
        req_headers: list[tuple[str, str]],
        client_reader: asyncio.StreamReader,
        client_writer: asyncio.StreamWriter,
    ) -> bool:
        try:
            opened = await self._open_upstream()
        except CertificatePinningError as exc:
            await _write_simple_error(
                client_writer,
                502,
                "Bad Gateway",
                f"TLS certificate fingerprint mismatch: {exc}",
            )
            return False
        except Exception as exc:
            await _write_simple_error(
                client_writer,
                502,
                "Bad Gateway",
                f"Failed to connect to Android bridge: {exc}",
            )
            return False

        if opened is None:
            await _write_simple_error(
                client_writer,
                503,
                "Service Unavailable",
                "Android bridge is unreachable on USB, Wi-Fi/Hotspot, and WireGuard",
            )
            return False

        route, up_reader, up_writer = opened
        try:
            header_map = {k.lower(): v for k, v in req_headers}
            client_wants_close = header_map.get("connection", "").lower() == "close" or (
                version == "HTTP/1.0" and header_map.get("connection", "").lower() != "keep-alive"
            )
            is_chunked_req = "chunked" in header_map.get("transfer-encoding", "").lower()
            content_length_raw = header_map.get("content-length")
            req_content_length = int(content_length_raw) if content_length_raw is not None else 0
            expect_continue = "100-continue" in header_map.get("expect", "").lower()

            # Build forwarded headers for upstream TLS server
            extra_hop_tokens = {
                tok.strip().lower()
                for tok in header_map.get("connection", "").split(",")
                if tok.strip()
            }
            drop_set = _HOP_BY_HOP_HEADERS | extra_hop_tokens | {"host", "authorization"}

            upstream_host = route.candidate.host
            upstream_port = route.candidate.port
            upstream_host_hdr = (
                f"[{upstream_host}]:{upstream_port}"
                if ":" in upstream_host
                else f"{upstream_host}:{upstream_port}"
            )

            out_lines = [
                f"{method} {target} HTTP/1.1",
                f"Host: {upstream_host_hdr}",
                f"Authorization: Bearer {self._route_manager.device.token}",
                "Connection: close",
            ]
            for name, val in req_headers:
                lower = name.lower()
                if lower in drop_set:
                    continue
                if lower == "destination":
                    val = rewrite_destination_header(
                        val,
                        upstream_host=upstream_host,
                        upstream_port=upstream_port,
                    )
                out_lines.append(f"{name}: {val}")

            up_writer.write(("\r\n".join(out_lines) + "\r\n\r\n").encode("latin-1"))
            await asyncio.wait_for(up_writer.drain(), timeout=self._io_timeout)

            if expect_continue:
                client_writer.write(b"HTTP/1.1 100 Continue\r\n\r\n")
                await asyncio.wait_for(client_writer.drain(), timeout=self._io_timeout)

            if is_chunked_req:
                await _stream_chunked(client_reader, up_writer, timeout=self._io_timeout)
            elif req_content_length > 0:
                await _stream_exact(
                    client_reader,
                    up_writer,
                    req_content_length,
                    timeout=self._io_timeout,
                )

            # Read upstream response headers (skipping any 1xx interim responses)
            while True:
                resp_parsed = await _read_headers(up_reader, timeout=self._io_timeout)
                if resp_parsed is None:
                    await _write_simple_error(
                        client_writer, 502, "Bad Gateway", "Upstream closed connection early"
                    )
                    return False
                resp_status_line, resp_headers = resp_parsed
                resp_parts = resp_status_line.split(" ", 2)
                status_code = int(resp_parts[1])
                if 100 <= status_code < 200 and status_code != 101:
                    continue
                break

            resp_map = {k.lower(): v for k, v in resp_headers}
            resp_hop_tokens = {
                tok.strip().lower()
                for tok in resp_map.get("connection", "").split(",")
                if tok.strip()
            }
            resp_drop = _HOP_BY_HOP_HEADERS | resp_hop_tokens

            has_no_body = (
                method.upper() == "HEAD"
                or status_code in (204, 304)
                or (100 <= status_code < 200)
            )
            is_chunked_resp = "chunked" in resp_map.get("transfer-encoding", "").lower()
            resp_len_raw = resp_map.get("content-length")
            has_known_length = has_no_body or is_chunked_resp or (resp_len_raw is not None)
            can_keep_alive = (not client_wants_close) and has_known_length

            resp_out = [resp_status_line]
            for name, val in resp_headers:
                lower = name.lower()
                if lower in resp_drop:
                    continue
                if lower == "location":
                    val = rewrite_location_header(
                        val,
                        upstream_host=upstream_host,
                        upstream_port=upstream_port,
                        proxy_host=self._host,
                        proxy_port=self._bound_port,
                    )
                resp_out.append(f"{name}: {val}")
            resp_out.append(f"Connection: {'keep-alive' if can_keep_alive else 'close'}")

            client_writer.write(("\r\n".join(resp_out) + "\r\n\r\n").encode("latin-1"))
            await asyncio.wait_for(client_writer.drain(), timeout=self._io_timeout)

            if not has_no_body:
                if is_chunked_resp:
                    await _stream_chunked(up_reader, client_writer, timeout=self._io_timeout)
                elif resp_len_raw is not None:
                    length = int(resp_len_raw)
                    if length > 0:
                        await _stream_exact(
                            up_reader, client_writer, length, timeout=self._io_timeout
                        )
                else:
                    # EOF-delimited upstream body
                    while True:
                        chunk = await asyncio.wait_for(
                            up_reader.read(CHUNK_SIZE), timeout=self._io_timeout
                        )
                        if not chunk:
                            break
                        client_writer.write(chunk)
                        await asyncio.wait_for(client_writer.drain(), timeout=self._io_timeout)

            return can_keep_alive
        finally:
            up_writer.close()
            try:
                await up_writer.wait_closed()
            except Exception:
                pass
