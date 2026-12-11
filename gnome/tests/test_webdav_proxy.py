"""End-to-end tests for the streaming WebDAV loopback proxy."""

from __future__ import annotations

import asyncio
from pathlib import Path

from allinone_gnome.models import (
    PairedDevice,
    PairedDeviceConfig,
    PairedSecrets,
    RouteCandidate,
    RouteKind,
)
from allinone_gnome.router import RouteManager
from allinone_gnome.webdav_proxy import (
    WebDavLoopbackProxy,
    rewrite_destination_header,
)
from conftest import MockBridgeServer, generate_ecdsa_self_signed_cert


class StaticDiscoverer:
    def __init__(self, usb: RouteCandidate | None = None, local: list[RouteCandidate] | None = None) -> None:
        self.usb = usb
        self.local = local or []

    async def ensure_usb_forward(self, remote_port: int, local_port: int) -> RouteCandidate | None:
        return self.usb

    async def discover_gateways(self, remote_port: int) -> list[RouteCandidate]:
        return list(self.local)

    async def discover_avahi(self, expected_fp_prefix: str | None) -> list[RouteCandidate]:
        return []


async def _raw_http(
    port: int,
    raw_request: bytes,
) -> tuple[int, dict[str, str], bytes]:
    reader, writer = await asyncio.open_connection("127.0.0.1", port)
    try:
        writer.write(raw_request)
        await writer.drain()
        status_line = await reader.readline()
        # Handle optional 100 Continue interim response
        if status_line.startswith(b"HTTP/1.1 100"):
            while True:
                line = await reader.readline()
                if line in (b"\r\n", b"\n", b""):
                    break
            status_line = await reader.readline()
        status = int(status_line.decode("latin-1").split(" ", 2)[1])
        headers: dict[str, str] = {}
        while True:
            line = await reader.readline()
            if line in (b"", b"\r\n", b"\n"):
                break
            k, v = line.decode("latin-1").strip().split(":", 1)
            headers[k.strip().lower()] = v.strip()
        if "content-length" in headers:
            body = await reader.readexactly(int(headers["content-length"]))
        else:
            body = await reader.read()
        return status, headers, body
    finally:
        writer.close()
        await writer.wait_closed()


def test_rewrite_destination_header() -> None:
    rewritten = rewrite_destination_header(
        "http://127.0.0.1:18080/dav/Docs/my%20file.txt",
        upstream_host="192.168.1.42",
        upstream_port=8443,
    )
    assert rewritten == "https://192.168.1.42:8443/dav/Docs/my%20file.txt"


def test_webdav_proxy_full_lifecycle_and_streaming(tmp_path: Path) -> None:
    async def _run() -> None:
        cert = generate_ecdsa_self_signed_cert(tmp_path)
        upstream = MockBridgeServer(cert=cert, token="dav-secret")
        up_port = await upstream.start()

        device = PairedDevice(
            config=PairedDeviceConfig(device_name="Galaxy S24", port=up_port),
            secrets=PairedSecrets(token="dav-secret", cert_sha256=cert.sha256_hex),
        )
        discoverer = StaticDiscoverer(
            usb=RouteCandidate(RouteKind.USB, "127.0.0.1", up_port, "adb:S24")
        )
        rm = RouteManager(device, discoverer=discoverer)
        proxy = WebDavLoopbackProxy(rm, host="127.0.0.1", port=0)
        proxy_port = await proxy.start()

        try:
            # 1. Non-/dav path must be blocked (404) and never forwarded upstream
            st, _, _ = await _raw_http(
                proxy_port,
                f"GET /api/status HTTP/1.1\r\nHost: 127.0.0.1:{proxy_port}\r\nConnection: close\r\n\r\n".encode(),
            )
            assert st == 404
            assert upstream.recorded_requests == []

            # 2. OPTIONS /dav/ injects Bearer auth and returns DAV: 1, 2
            st, hdrs, _ = await _raw_http(
                proxy_port,
                f"OPTIONS /dav/ HTTP/1.1\r\nHost: 127.0.0.1:{proxy_port}\r\nAuthorization: Bearer evil\r\nConnection: close\r\n\r\n".encode(),
            )
            assert st == 200
            assert "1, 2" in hdrs["dav"]

            # 3. Large streaming PUT (512 KiB) with Expect: 100-continue
            blob = bytes(range(256)) * 2048  # 512 KiB
            put_req = (
                f"PUT /dav/big.bin HTTP/1.1\r\n"
                f"Host: 127.0.0.1:{proxy_port}\r\n"
                f"Expect: 100-continue\r\n"
                f"Content-Length: {len(blob)}\r\n"
                f"Connection: close\r\n\r\n"
            ).encode() + blob
            st, _, _ = await _raw_http(proxy_port, put_req)
            assert st == 201
            assert upstream.files["big.bin"] == blob

            # 4. Chunked streaming PUT
            chunk_data = b"hello-chunked-webdav"
            chunked_body = (
                f"{len(chunk_data):x}\r\n".encode() + chunk_data + b"\r\n0\r\n\r\n"
            )
            st, _, _ = await _raw_http(
                proxy_port,
                (
                    f"PUT /dav/chunked.txt HTTP/1.1\r\n"
                    f"Host: 127.0.0.1:{proxy_port}\r\n"
                    f"Transfer-Encoding: chunked\r\n"
                    f"Connection: close\r\n\r\n"
                ).encode()
                + chunked_body,
            )
            assert st == 201
            assert upstream.files["chunked.txt"] == chunk_data

            # 5. GET with Range -> 206 Partial Content
            st, hdrs, body = await _raw_http(
                proxy_port,
                (
                    f"GET /dav/big.bin HTTP/1.1\r\n"
                    f"Host: 127.0.0.1:{proxy_port}\r\n"
                    f"Range: bytes=10-25\r\n"
                    f"Connection: close\r\n\r\n"
                ).encode(),
            )
            assert st == 206
            assert body == blob[10:26]
            assert hdrs["content-range"] == f"bytes 10-25/{len(blob)}"

            # 6. MOVE rewrites Destination header from localhost to upstream HTTPS
            st, _, _ = await _raw_http(
                proxy_port,
                (
                    f"MOVE /dav/chunked.txt HTTP/1.1\r\n"
                    f"Host: 127.0.0.1:{proxy_port}\r\n"
                    f"Destination: http://127.0.0.1:{proxy_port}/dav/renamed.txt\r\n"
                    f"Connection: close\r\n\r\n"
                ).encode(),
            )
            assert st == 201
            assert "renamed.txt" in upstream.files
            assert "chunked.txt" not in upstream.files
            last_method, _, last_hdrs = upstream.recorded_requests[-1]
            assert last_method == "MOVE"
            assert last_hdrs["destination"] == f"https://127.0.0.1:{up_port}/dav/renamed.txt"

            # 7. PROPFIND, LOCK, UNLOCK, DELETE
            st, _, body = await _raw_http(
                proxy_port,
                f"PROPFIND /dav/ HTTP/1.1\r\nHost: 127.0.0.1:{proxy_port}\r\nDepth: 1\r\nConnection: close\r\n\r\n".encode(),
            )
            assert st == 207
            assert b"renamed.txt" in body

            st, hdrs, _ = await _raw_http(
                proxy_port,
                f"LOCK /dav/renamed.txt HTTP/1.1\r\nHost: 127.0.0.1:{proxy_port}\r\nConnection: close\r\n\r\n".encode(),
            )
            assert st == 200
            assert "opaquelocktoken:" in hdrs["lock-token"]

            st, _, _ = await _raw_http(
                proxy_port,
                f"DELETE /dav/renamed.txt HTTP/1.1\r\nHost: 127.0.0.1:{proxy_port}\r\nConnection: close\r\n\r\n".encode(),
            )
            assert st == 204
        finally:
            await proxy.stop()
            await upstream.stop()

    asyncio.run(_run())


def test_webdav_proxy_transparent_failover_when_usb_drops(tmp_path: Path) -> None:
    async def _run() -> None:
        cert = generate_ecdsa_self_signed_cert(tmp_path)
        usb_srv = MockBridgeServer(cert=cert, token="tok", files={"note.txt": b"from-usb"})
        lan_srv = MockBridgeServer(cert=cert, token="tok", files={"note.txt": b"from-lan"})
        usb_port = await usb_srv.start()
        lan_port = await lan_srv.start()

        device = PairedDevice(
            config=PairedDeviceConfig(device_name="Galaxy S24", port=lan_port),
            secrets=PairedSecrets(token="tok", cert_sha256=cert.sha256_hex),
        )
        discoverer = StaticDiscoverer(
            usb=RouteCandidate(RouteKind.USB, "127.0.0.1", usb_port, "adb:S24"),
            local=[RouteCandidate(RouteKind.LOCAL_WIFI, "127.0.0.1", lan_port, "gateway")],
        )
        rm = RouteManager(device, discoverer=discoverer)
        proxy = WebDavLoopbackProxy(rm, host="127.0.0.1", port=0)
        proxy_port = await proxy.start()

        try:
            # First request goes through USB
            st, _, body = await _raw_http(
                proxy_port,
                f"GET /dav/note.txt HTTP/1.1\r\nHost: 127.0.0.1:{proxy_port}\r\nConnection: close\r\n\r\n".encode(),
            )
            assert st == 200
            assert body == b"from-usb"

            # Unplug USB cable (stop USB server and clear USB discovery)
            await usb_srv.stop()
            discoverer.usb = None

            # Next request transparently fails over to LAN without client error!
            st, _, body = await _raw_http(
                proxy_port,
                f"GET /dav/note.txt HTTP/1.1\r\nHost: 127.0.0.1:{proxy_port}\r\nConnection: close\r\n\r\n".encode(),
            )
            assert st == 200
            assert body == b"from-lan"
            assert rm.active_route is not None
            assert rm.active_route.candidate.kind == RouteKind.LOCAL_WIFI
        finally:
            await proxy.stop()
            await lan_srv.stop()

    asyncio.run(_run())


def test_webdav_proxy_http11_keep_alive_multiple_requests(tmp_path: Path) -> None:
    async def _run() -> None:
        cert = generate_ecdsa_self_signed_cert(tmp_path)
        upstream = MockBridgeServer(cert=cert, token="tok", files={"a.txt": b"alpha", "b.txt": b"beta"})
        up_port = await upstream.start()

        device = PairedDevice(
            config=PairedDeviceConfig(device_name="Galaxy S24", port=up_port),
            secrets=PairedSecrets(token="tok", cert_sha256=cert.sha256_hex),
        )
        discoverer = StaticDiscoverer(
            usb=RouteCandidate(RouteKind.USB, "127.0.0.1", up_port, "adb:S24")
        )
        rm = RouteManager(device, discoverer=discoverer)
        proxy = WebDavLoopbackProxy(rm, host="127.0.0.1", port=0)
        proxy_port = await proxy.start()

        try:
            reader, writer = await asyncio.open_connection("127.0.0.1", proxy_port)
            try:
                for name, expected in (("a.txt", b"alpha"), ("b.txt", b"beta")):
                    writer.write(
                        f"GET /dav/{name} HTTP/1.1\r\nHost: 127.0.0.1:{proxy_port}\r\n\r\n".encode()
                    )
                    await writer.drain()
                    status_line = await reader.readline()
                    assert b"200 OK" in status_line
                    hdrs: dict[str, str] = {}
                    while True:
                        line = await reader.readline()
                        if line in (b"\r\n", b"\n", b""):
                            break
                        k, v = line.decode("latin-1").strip().split(":", 1)
                        hdrs[k.strip().lower()] = v.strip()
                    assert hdrs.get("connection") == "keep-alive"
                    body = await reader.readexactly(int(hdrs["content-length"]))
                    assert body == expected
            finally:
                writer.close()
                await writer.wait_closed()
        finally:
            await proxy.stop()
            await upstream.stop()

    asyncio.run(_run())
