"""TLS 1.3 TOFU (SHA-256 certificate pinning) connection helper and REST client."""

from __future__ import annotations

import asyncio
import hashlib
import hmac
import json
import os
import ssl
import time
from dataclasses import dataclass
from pathlib import Path
from typing import Any

from .models import (
    DeviceStatusInfo,
    EndpointsInfo,
    NetworkEndpointInfo,
    PairedDevice,
    PingInfo,
    normalize_fingerprint,
)


class BridgeTlsError(RuntimeError):
    """Base error for pinned TLS connections to the Android bridge."""


class CertificatePinningError(BridgeTlsError):
    """Raised when the peer leaf certificate SHA-256 does not match the pinned value."""

    def __init__(self, expected: str, actual: str | None) -> None:
        self.expected = expected
        self.actual = actual
        super().__init__(
            f"TLS certificate fingerprint mismatch: expected {expected[:16]}..., "
            f"got {actual[:16] + '...' if actual else 'none'}"
        )


class BridgeHttpError(BridgeTlsError):
    """Raised on unexpected HTTP status codes from the bridge API."""

    def __init__(self, status: int, reason: str, body: bytes = b"") -> None:
        self.status = status
        self.reason = reason
        self.body = body
        super().__init__(f"HTTP {status} {reason}")


def create_tofu_ssl_context() -> ssl.SSLContext:
    """Create a TLS 1.3/1.2 client context that delegates trust to explicit SHA-256 pinning."""
    ctx = ssl.SSLContext(ssl.PROTOCOL_TLS_CLIENT)
    ctx.check_hostname = False
    ctx.verify_mode = ssl.CERT_NONE
    ctx.minimum_version = ssl.TLSVersion.TLSv1_2
    # Advertise HTTP/1.1 via ALPN: Android Conscrypt + Ktor Netty's JdkAlpnSslEngine
    # throws AssertionError if a TLS client omits the ALPN extension altogether.
    ctx.set_alpn_protocols(["http/1.1"])
    return ctx


def verify_pinned_ssl_object(ssl_obj: Any, expected_sha256: str) -> str:
    """Verify the peer DER certificate SHA-256 directly on an SSLObject."""
    expected = normalize_fingerprint(expected_sha256)
    if ssl_obj is None:
        raise CertificatePinningError(expected, None)
    der = ssl_obj.getpeercert(binary_form=True)
    if not der:
        raise CertificatePinningError(expected, None)
    actual = hashlib.sha256(der).hexdigest().lower()
    if not hmac.compare_digest(actual, expected):
        raise CertificatePinningError(expected, actual)
    return actual


def verify_pinned_certificate(writer: asyncio.StreamWriter, expected_sha256: str) -> str:
    """Verify the peer DER certificate SHA-256 immediately after handshake."""
    return verify_pinned_ssl_object(writer.get_extra_info("ssl_object"), expected_sha256)


async def open_pinned_connection(
    host: str,
    port: int,
    expected_sha256: str,
    *,
    timeout: float = 2.0,
    ssl_context: ssl.SSLContext | None = None,
) -> tuple[asyncio.StreamReader, asyncio.StreamWriter]:
    """Open a TLS connection and strictly verify the peer SHA-256 before returning.

    If verification fails, the socket is closed immediately before any HTTP data
    or Bearer token is ever written.
    """
    ctx = ssl_context or create_tofu_ssl_context()
    reader, writer = await asyncio.wait_for(
        asyncio.open_connection(host, port, ssl=ctx, server_hostname="allinone.local"),
        timeout=timeout,
    )
    try:
        verify_pinned_certificate(writer, expected_sha256)
    except Exception:
        writer.close()
        try:
            await writer.wait_closed()
        except Exception:
            pass
        raise
    return reader, writer


@dataclass(frozen=True, slots=True)
class RawHttpResponse:
    status: int
    reason: str
    headers: dict[str, str]
    body: bytes


async def _read_chunked_body(reader: asyncio.StreamReader) -> bytes:
    chunks: list[bytes] = []
    while True:
        size_line = await reader.readline()
        if not size_line:
            raise EOFError("Unexpected EOF while reading chunked body")
        size_token = size_line.split(b";", 1)[0].strip()
        chunk_size = int(size_token, 16)
        if chunk_size == 0:
            # Consume trailing headers up to empty CRLF.
            while True:
                trailer = await reader.readline()
                if trailer in (b"", b"\r\n", b"\n"):
                    break
            break
        data = await reader.readexactly(chunk_size)
        chunks.append(data)
        crlf = await reader.readexactly(2)
        if crlf != b"\r\n":
            raise ValueError("Invalid chunk terminator")
    return b"".join(chunks)


async def pinned_http_request(
    host: str,
    port: int,
    method: str,
    path: str,
    *,
    token: str,
    expected_sha256: str,
    body: bytes = b"",
    extra_headers: dict[str, str] | None = None,
    timeout: float = 2.0,
) -> RawHttpResponse:
    """Perform a single pinned HTTPS/1.1 request with Bearer authentication."""
    reader, writer = await open_pinned_connection(
        host, port, expected_sha256, timeout=timeout
    )
    try:
        host_header = f"[{host}]:{port}" if ":" in host else f"{host}:{port}"
        headers = {
            "Host": host_header,
            "Authorization": f"Bearer {token}",
            "Connection": "close",
            "User-Agent": "AllInOne-GNOME/0.1",
        }
        if body:
            headers["Content-Length"] = str(len(body))
        if extra_headers:
            headers.update(extra_headers)

        head_lines = [f"{method} {path} HTTP/1.1"]
        for key, val in headers.items():
            head_lines.append(f"{key}: {val}")
        raw_req = ("\r\n".join(head_lines) + "\r\n\r\n").encode("latin-1") + body
        writer.write(raw_req)
        await asyncio.wait_for(writer.drain(), timeout=timeout)

        status_line = await asyncio.wait_for(reader.readline(), timeout=timeout)
        if not status_line:
            raise EOFError("Empty HTTP response from bridge")
        parts = status_line.decode("latin-1").strip().split(" ", 2)
        if len(parts) < 2 or not parts[0].startswith("HTTP/"):
            raise ValueError(f"Malformed HTTP status line: {status_line!r}")
        status = int(parts[1])
        reason = parts[2] if len(parts) > 2 else ""

        resp_headers: dict[str, str] = {}
        while True:
            line = await asyncio.wait_for(reader.readline(), timeout=timeout)
            if line in (b"", b"\r\n", b"\n"):
                break
            decoded = line.decode("latin-1").strip()
            if ":" in decoded:
                k, v = decoded.split(":", 1)
                resp_headers[k.strip().lower()] = v.strip()

        if method.upper() == "HEAD" or status in (204, 304):
            resp_body = b""
        elif "chunked" in resp_headers.get("transfer-encoding", "").lower():
            resp_body = await asyncio.wait_for(_read_chunked_body(reader), timeout=timeout)
        elif "content-length" in resp_headers:
            length = int(resp_headers["content-length"])
            resp_body = (
                await asyncio.wait_for(reader.readexactly(length), timeout=timeout)
                if length > 0
                else b""
            )
        else:
            resp_body = await asyncio.wait_for(reader.read(), timeout=timeout)

        return RawHttpResponse(
            status=status,
            reason=reason,
            headers=resp_headers,
            body=resp_body,
        )
    finally:
        writer.close()
        try:
            await writer.wait_closed()
        except Exception:
            pass


async def pinned_download_to_file(
    host: str,
    port: int,
    path: str,
    dest_path: Path,
    *,
    token: str,
    expected_sha256: str,
    timeout: float = 60.0,
    chunk_size: int = 65536,
) -> int:
    """Stream an authenticated HTTPS GET directly to disk without buffering in RAM."""
    reader, writer = await open_pinned_connection(
        host, port, expected_sha256, timeout=min(timeout, 10.0)
    )
    dest_path.parent.mkdir(parents=True, exist_ok=True)
    tmp_path = dest_path.with_name(f".{dest_path.name}.part")
    written = 0
    try:
        host_header = f"[{host}]:{port}" if ":" in host else f"{host}:{port}"
        raw_req = (
            f"GET {path} HTTP/1.1\r\n"
            f"Host: {host_header}\r\n"
            f"Authorization: Bearer {token}\r\n"
            f"Connection: close\r\n"
            f"User-Agent: AllInOne-GNOME/0.1\r\n"
            f"\r\n"
        ).encode("latin-1")
        writer.write(raw_req)
        await asyncio.wait_for(writer.drain(), timeout=timeout)

        status_line = await asyncio.wait_for(reader.readline(), timeout=timeout)
        if not status_line:
            raise EOFError("Empty HTTP response while downloading file")
        parts = status_line.decode("latin-1").strip().split(" ", 2)
        status = int(parts[1])
        reason = parts[2] if len(parts) > 2 else ""

        resp_headers: dict[str, str] = {}
        while True:
            line = await asyncio.wait_for(reader.readline(), timeout=timeout)
            if line in (b"", b"\r\n", b"\n"):
                break
            decoded = line.decode("latin-1").strip()
            if ":" in decoded:
                k, v = decoded.split(":", 1)
                resp_headers[k.strip().lower()] = v.strip()

        if status != 200:
            raise BridgeHttpError(status, reason)

        with open(tmp_path, "wb") as out:
            if "chunked" in resp_headers.get("transfer-encoding", "").lower():
                while True:
                    size_line = await asyncio.wait_for(reader.readline(), timeout=timeout)
                    if not size_line:
                        raise EOFError("Unexpected EOF in chunked download")
                    chunk_len = int(size_line.split(b";", 1)[0].strip(), 16)
                    if chunk_len == 0:
                        break
                    rem = chunk_len
                    while rem > 0:
                        data = await asyncio.wait_for(
                            reader.read(min(chunk_size, rem)), timeout=timeout
                        )
                        if not data:
                            raise EOFError("Unexpected EOF inside download chunk")
                        out.write(data)
                        written += len(data)
                        rem -= len(data)
                    await asyncio.wait_for(reader.readexactly(2), timeout=timeout)
            elif "content-length" in resp_headers:
                rem = int(resp_headers["content-length"])
                while rem > 0:
                    data = await asyncio.wait_for(
                        reader.read(min(chunk_size, rem)), timeout=timeout
                    )
                    if not data:
                        raise EOFError("Unexpected EOF during download")
                    out.write(data)
                    written += len(data)
                    rem -= len(data)
            else:
                while True:
                    data = await asyncio.wait_for(reader.read(chunk_size), timeout=timeout)
                    if not data:
                        break
                    out.write(data)
                    written += len(data)

        os.replace(tmp_path, dest_path)
        return written
    except Exception:
        tmp_path.unlink(missing_ok=True)
        raise
    finally:
        writer.close()
        try:
            await writer.wait_closed()
        except Exception:
            pass


class BridgeApiClient:
    """Typed async client for Android Bridge REST endpoints over TOFU TLS."""

    def __init__(self, device: PairedDevice) -> None:
        self._device = device

    async def _get_json(self, host: str, port: int, path: str, timeout: float) -> dict[str, Any]:
        resp = await pinned_http_request(
            host,
            port,
            "GET",
            path,
            token=self._device.token,
            expected_sha256=self._device.cert_sha256,
            timeout=timeout,
        )
        if resp.status != 200:
            raise BridgeHttpError(resp.status, resp.reason, resp.body)
        data = json.loads(resp.body.decode("utf-8"))
        if not isinstance(data, dict):
            raise ValueError(f"Expected JSON object from {path}")
        return data

    async def ping(self, host: str, port: int, *, timeout: float = 0.4) -> tuple[PingInfo, float]:
        started = time.monotonic()
        data = await self._get_json(host, port, "/api/ping", timeout=timeout)
        latency_ms = (time.monotonic() - started) * 1000.0
        info = PingInfo(
            ok=bool(data.get("ok", False)),
            v=int(data.get("v", 1)),
            device=str(data.get("device") or self._device.device_name),
            server_time_ms=int(data.get("server_time_ms", 0)),
        )
        return info, latency_ms

    async def endpoints(self, host: str, port: int, *, timeout: float = 1.0) -> EndpointsInfo:
        data = await self._get_json(host, port, "/api/endpoints", timeout=timeout)
        raw_locals = data.get("local_ips") or []
        parsed_locals = tuple(
            NetworkEndpointInfo(
                interface=str(item.get("interface") or ""),
                address=str(item.get("address") or ""),
                kind=str(item.get("kind") or "other"),
            )
            for item in raw_locals
            if isinstance(item, dict) and item.get("address")
        )
        raw_wg = data.get("wg_ip")
        return EndpointsInfo(
            port=int(data.get("port", port)),
            wg_ip=str(raw_wg).strip() if raw_wg else None,
            local_ips=parsed_locals,
            webdav_enabled=bool(data.get("webdav_enabled", False)),
            access_policy=str(data.get("access_policy") or "LAN_AND_WIREGUARD"),
        )

    async def status(self, host: str, port: int, *, timeout: float = 1.5) -> DeviceStatusInfo:
        data = await self._get_json(host, port, "/api/status", timeout=timeout)
        return DeviceStatusInfo(
            device=str(data.get("device") or self._device.device_name),
            battery_percent=int(data.get("battery_percent", -1)),
            is_charging=bool(data.get("is_charging", False)),
            webdav_enabled=bool(data.get("webdav_enabled", False)),
            access_policy=str(data.get("access_policy") or "LAN_AND_WIREGUARD"),
            connected_peers=int(data.get("connected_peers", 0)),
            uptime_ms=int(data.get("uptime_ms", 0)),
        )
