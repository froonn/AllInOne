"""Test fixtures: real ECDSA P-256 TLS 1.3 mock Android Bridge + WebDAV server."""

from __future__ import annotations

import asyncio
import datetime
import hashlib
import json
import ssl
from dataclasses import dataclass, field
from pathlib import Path
from typing import Any
from urllib.parse import unquote, urlsplit

from cryptography import x509
from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import ec
from cryptography.x509.oid import NameOID


@dataclass
class GeneratedCert:
    cert_path: Path
    key_path: Path
    sha256_hex: str


def generate_ecdsa_self_signed_cert(tmp_dir: Path, name: str = "bridge") -> GeneratedCert:
    """Generate an ECDSA P-256 self-signed cert identical in shape to Android TlsIdentityManager."""
    key = ec.generate_private_key(ec.SECP256R1())
    subject = issuer = x509.Name(
        [x509.NameAttribute(NameOID.COMMON_NAME, "AllInOne Test Bridge")]
    )
    now = datetime.datetime.now(datetime.timezone.utc)
    cert = (
        x509.CertificateBuilder()
        .subject_name(subject)
        .issuer_name(issuer)
        .public_key(key.public_key())
        .serial_number(x509.random_serial_number())
        .not_valid_before(now - datetime.timedelta(minutes=5))
        .not_valid_after(now + datetime.timedelta(days=30))
        .sign(key, hashes.SHA256())
    )
    der = cert.public_bytes(serialization.Encoding.DER)
    sha256_hex = hashlib.sha256(der).hexdigest().lower()

    cert_path = tmp_dir / f"{name}.crt"
    key_path = tmp_dir / f"{name}.key"
    cert_path.write_bytes(cert.public_bytes(serialization.Encoding.PEM))
    key_path.write_bytes(
        key.private_bytes(
            serialization.Encoding.PEM,
            serialization.PrivateFormat.PKCS8,
            serialization.NoEncryption(),
        )
    )
    return GeneratedCert(cert_path=cert_path, key_path=key_path, sha256_hex=sha256_hex)


@dataclass
class MockBridgeServer:
    """Live TLS 1.3 mock of Android BridgeServer (/api/* + /dav/*) for end-to-end tests."""

    cert: GeneratedCert
    token: str = "test-secret-token-64"
    device_name: str = "Galaxy S24"
    wg_ip: str | None = None
    local_endpoints: list[dict[str, str]] = field(default_factory=list)
    webdav_enabled: bool = True
    access_policy: str = "LAN_AND_WIREGUARD"
    battery_percent: int = 84
    is_charging: bool = False
    ringing: bool = False
    ring_duration_sec: int = 0
    files: dict[str, bytes] = field(default_factory=dict)
    share_files: dict[str, bytes] = field(default_factory=dict)
    recorded_requests: list[tuple[str, str, dict[str, str]]] = field(default_factory=list)

    _server: asyncio.AbstractServer | None = None
    bind_host: str = "127.0.0.1"
    port: int = 0
    endpoints_port_override: int | None = None

    async def start(self) -> int:
        ssl_ctx = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
        ssl_ctx.minimum_version = ssl.TLSVersion.TLSv1_2
        ssl_ctx.load_cert_chain(str(self.cert.cert_path), str(self.cert.key_path))
        self._server = await asyncio.start_server(
            self._handle,
            host=self.bind_host,
            port=self.port,
            ssl=ssl_ctx,
        )
        self.port = int(self._server.sockets[0].getsockname()[1])
        return self.port

    async def stop(self) -> None:
        if self._server is not None:
            self._server.close()
            await self._server.wait_closed()
            self._server = None

    async def _read_chunked(self, reader: asyncio.StreamReader) -> bytes:
        out: list[bytes] = []
        while True:
            line = await reader.readline()
            size = int(line.split(b";", 1)[0].strip(), 16)
            if size == 0:
                while True:
                    trailer = await reader.readline()
                    if trailer in (b"", b"\r\n", b"\n"):
                        break
                break
            out.append(await reader.readexactly(size))
            await reader.readexactly(2)
        return b"".join(out)

    async def _handle(
        self,
        reader: asyncio.StreamReader,
        writer: asyncio.StreamWriter,
    ) -> None:
        try:
            first = await reader.readline()
            if not first:
                return
            method, target, _ = first.decode("latin-1").strip().split(" ", 2)
            headers: dict[str, str] = {}
            while True:
                line = await reader.readline()
                if line in (b"", b"\r\n", b"\n"):
                    break
                k, v = line.decode("latin-1").strip().split(":", 1)
                headers[k.strip().lower()] = v.strip()

            if "chunked" in headers.get("transfer-encoding", "").lower():
                body = await self._read_chunked(reader)
            elif "content-length" in headers:
                cl = int(headers["content-length"])
                body = await reader.readexactly(cl) if cl > 0 else b""
            else:
                body = b""

            self.recorded_requests.append((method, target, headers))

            auth = headers.get("authorization", "")
            if auth != f"Bearer {self.token}":
                await self._send_json(writer, 401, {"error": "Unauthorized"})
                return

            path = urlsplit(target).path
            if method == "GET" and path == "/api/ping":
                await self._send_json(
                    writer,
                    200,
                    {
                        "ok": True,
                        "v": 1,
                        "device": self.device_name,
                        "server_time_ms": 1733500000000,
                    },
                )
            elif method == "GET" and path == "/api/endpoints":
                await self._send_json(
                    writer,
                    200,
                    {
                        "port": self.endpoints_port_override or self.port,
                        "wg_ip": self.wg_ip,
                        "local_ips": self.local_endpoints,
                        "webdav_enabled": self.webdav_enabled,
                        "access_policy": self.access_policy,
                    },
                )
            elif method == "GET" and path == "/api/status":
                await self._send_json(
                    writer,
                    200,
                    {
                        "device": self.device_name,
                        "battery_percent": self.battery_percent,
                        "is_charging": self.is_charging,
                        "webdav_enabled": self.webdav_enabled,
                        "access_policy": self.access_policy,
                        "connected_peers": 1,
                        "uptime_ms": 124500,
                    },
                )
            elif path == "/api/ring" and method in ("POST", "DELETE"):
                if method == "DELETE" or "action=stop" in target:
                    self.ringing = False
                    self.ring_duration_sec = 0
                else:
                    self.ringing = True
                    self.ring_duration_sec = 30
                    if "duration=" in target:
                        try:
                            self.ring_duration_sec = int(target.split("duration=", 1)[1].split("&", 1)[0])
                        except ValueError:
                            pass
                await self._send_json(
                    writer,
                    200,
                    {
                        "ok": True,
                        "ringing": self.ringing,
                        "duration_sec": self.ring_duration_sec,
                    },
                )
            elif method == "GET" and path.startswith("/api/share/files/"):
                file_id = path[len("/api/share/files/"):]
                data = self.share_files.get(file_id)
                if data is None:
                    await self._send_json(writer, 404, {"error": "File not found"})
                else:
                    await self._send_raw(
                        writer,
                        200,
                        "OK",
                        {"Content-Type": "application/octet-stream"},
                        data,
                    )
            elif path == "/dav" or path.startswith("/dav/"):
                await self._handle_dav(writer, method, path, headers, body)
            else:
                await self._send_json(writer, 404, {"error": "Not Found"})
        finally:
            writer.close()
            try:
                await writer.wait_closed()
            except Exception:
                pass

    async def _handle_dav(
        self,
        writer: asyncio.StreamWriter,
        method: str,
        path: str,
        headers: dict[str, str],
        body: bytes,
    ) -> None:
        rel = unquote(path[len("/dav"):].lstrip("/"))

        if method == "OPTIONS":
            await self._send_raw(
                writer,
                200,
                "OK",
                {
                    "DAV": "1, 2",
                    "Allow": "OPTIONS, PROPFIND, GET, HEAD, PUT, DELETE, MOVE, COPY, LOCK, UNLOCK",
                },
                b"",
            )
        elif method == "PROPFIND":
            items = "".join(
                f"<D:response><D:href>/dav/{k}</D:href></D:response>"
                for k in sorted(self.files)
            )
            xml = (
                '<?xml version="1.0" encoding="utf-8"?>'
                f'<D:multistatus xmlns:D="DAV:">{items}</D:multistatus>'
            ).encode("utf-8")
            await self._send_raw(
                writer, 207, "Multi-Status", {"Content-Type": "application/xml; charset=utf-8"}, xml
            )
        elif method == "PUT":
            existed = rel in self.files
            self.files[rel] = body
            status, reason = (204, "No Content") if existed else (201, "Created")
            await self._send_raw(writer, status, reason, {}, b"")
        elif method in ("GET", "HEAD"):
            if rel not in self.files:
                await self._send_raw(writer, 404, "Not Found", {}, b"")
                return
            data = self.files[rel]
            rng = headers.get("range")
            if rng and rng.startswith("bytes="):
                start_s, end_s = rng[len("bytes="):].split("-", 1)
                start = int(start_s)
                end = int(end_s) if end_s else len(data) - 1
                sliced = data[start : end + 1]
                await self._send_raw(
                    writer,
                    206,
                    "Partial Content",
                    {
                        "Accept-Ranges": "bytes",
                        "Content-Range": f"bytes {start}-{end}/{len(data)}",
                        "Content-Type": "application/octet-stream",
                    },
                    b"" if method == "HEAD" else sliced,
                    explicit_content_length=len(sliced),
                )
                return
            await self._send_raw(
                writer,
                200,
                "OK",
                {"Accept-Ranges": "bytes", "Content-Type": "application/octet-stream"},
                b"" if method == "HEAD" else data,
                explicit_content_length=len(data),
            )
        elif method == "MOVE":
            dest = headers.get("destination", "")
            dest_path = urlsplit(dest).path
            dest_rel = unquote(dest_path[len("/dav"):].lstrip("/"))
            if rel not in self.files:
                await self._send_raw(writer, 404, "Not Found", {}, b"")
                return
            self.files[dest_rel] = self.files.pop(rel)
            await self._send_raw(writer, 201, "Created", {}, b"")
        elif method == "LOCK":
            token = "opaquelocktoken:mock-lock-1"
            xml = f'<?xml version="1.0"?><D:prop xmlns:D="DAV:"><D:lockdiscovery><D:activelock><D:locktoken><D:href>{token}</D:href></D:locktoken></D:activelock></D:lockdiscovery></D:prop>'.encode(
                "utf-8"
            )
            await self._send_raw(
                writer,
                200,
                "OK",
                {"Lock-Token": f"<{token}>", "Content-Type": "application/xml"},
                xml,
            )
        elif method == "UNLOCK":
            await self._send_raw(writer, 204, "No Content", {}, b"")
        elif method == "DELETE":
            if self.files.pop(rel, None) is None:
                await self._send_raw(writer, 404, "Not Found", {}, b"")
            else:
                await self._send_raw(writer, 204, "No Content", {}, b"")
        else:
            await self._send_raw(writer, 405, "Method Not Allowed", {}, b"")

    async def _send_json(
        self, writer: asyncio.StreamWriter, status: int, data: dict[str, Any]
    ) -> None:
        raw = json.dumps(data).encode("utf-8")
        await self._send_raw(
            writer,
            status,
            "OK" if status == 200 else "Error",
            {"Content-Type": "application/json"},
            raw,
        )

    async def _send_raw(
        self,
        writer: asyncio.StreamWriter,
        status: int,
        reason: str,
        headers: dict[str, str],
        body: bytes,
        *,
        explicit_content_length: int | None = None,
    ) -> None:
        cl = len(body) if explicit_content_length is None else explicit_content_length
        lines = [f"HTTP/1.1 {status} {reason}", f"Content-Length: {cl}", "Connection: close"]
        for k, v in headers.items():
            lines.append(f"{k}: {v}")
        writer.write(("\r\n".join(lines) + "\r\n\r\n").encode("latin-1") + body)
        await writer.drain()
