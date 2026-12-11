"""Unit and live TLS 1.3 WSS integration tests for Stage 3 (WSS, Clipboard, Share)."""

from __future__ import annotations

import asyncio
import json
import ssl
from pathlib import Path
from typing import Any, Awaitable, Callable

from websockets.asyncio.server import ServerConnection, serve

from allinone_gnome.clipboard import (
    MAX_CLIPBOARD_CHARS,
    ClipboardLoopGuard,
    ClipboardSyncService,
)
from allinone_gnome.models import (
    ActiveRoute,
    PairedDevice,
    PairedDeviceConfig,
    PairedSecrets,
    RouteCandidate,
    RouteKind,
)
from allinone_gnome.router import RouteManager
from allinone_gnome.share import (
    ShareReceiverService,
    is_safe_http_url,
    sanitize_filename,
    unique_destination_path,
)
from allinone_gnome.ws_client import BridgeWsClient, WsEnvelope
from conftest import MockBridgeServer, generate_ecdsa_self_signed_cert


class FakeClipboard:
    def __init__(self, initial: str | None = None) -> None:
        self.text: str | None = initial
        self.writes: list[tuple[str, bool]] = []
        self.image_writes: list[tuple[bytes, str]] = []
        self._queue: asyncio.Queue[str] = asyncio.Queue()

    async def read_text(self) -> str | None:
        return self.text

    async def write_text(self, text: str, *, sensitive: bool = False) -> bool:
        self.text = text
        self.writes.append((text, sensitive))
        return True

    async def write_image(self, data: bytes, mime: str = "image/png") -> bool:
        self.image_writes.append((data, mime))
        return True

    async def watch_changes(
        self,
        on_change: Callable[[str], Awaitable[None]],
        stop_event: asyncio.Event,
    ) -> None:
        while not stop_event.is_set():
            get_task = asyncio.create_task(self._queue.get())
            stop_task = asyncio.create_task(stop_event.wait())
            done, pending = await asyncio.wait(
                [get_task, stop_task], return_when=asyncio.FIRST_COMPLETED
            )
            for p in pending:
                p.cancel()
            if stop_task in done:
                return
            await on_change(get_task.result())

    def simulate_user_copy(self, text: str) -> None:
        self.text = text
        self._queue.put_nowait(text)


class FakeNotifier:
    def __init__(self) -> None:
        self.events: list[tuple[str, str, str]] = []

    async def notify(
        self,
        summary: str,
        body: str = "",
        *,
        urgency: str = "normal",
        replace_id: int = 0,
        icon: str = "phone-symbolic",
    ) -> int:
        self.events.append((summary, body, urgency))
        return len(self.events)

    async def close(self, notification_id: int) -> None:
        pass


class StaticRouteManager(RouteManager):
    def __init__(self, device: PairedDevice, route: ActiveRoute) -> None:
        super().__init__(device)
        self._active = route

    async def select_best_route(self) -> ActiveRoute | None:
        return self._active


def test_clipboard_loop_guard_suppresses_echo_and_duplicates() -> None:
    now = 100.0
    guard = ClipboardLoopGuard(suppression_window_sec=3.0, clock=lambda: now)

    guard.mark_incoming_applied("hello from s24")
    assert guard.should_send_outgoing("hello from s24") is False

    # After suppression window expires, same text can be sent again
    now = 104.0
    assert guard.should_send_outgoing("hello from s24") is True
    # Duplicate consecutive outgoing push is suppressed
    assert guard.should_send_outgoing("hello from s24") is False
    # Different text is allowed
    assert guard.should_send_outgoing("new text") is True


def test_share_sanitization_and_url_safety(tmp_path: Path) -> None:
    assert sanitize_filename("../../etc/passwd") == "passwd"
    assert sanitize_filename("..hidden.jpg") == "hidden.jpg"
    assert sanitize_filename("a/b\\c:d*e?.png") == "c_d_e_.png"
    assert sanitize_filename("   ") == "shared_file"

    assert is_safe_http_url("https://example.com/a?b=1") is True
    assert is_safe_http_url("http://192.168.1.1:8080") is True
    assert is_safe_http_url("file:///etc/passwd") is False
    assert is_safe_http_url("javascript:alert(1)") is False

    (tmp_path / "photo.jpg").write_bytes(b"1")
    assert unique_destination_path(tmp_path, "photo.jpg").name == "photo (1).jpg"


def test_clipboard_sync_service_bidirectional_and_validation() -> None:
    async def _run() -> None:
        clip = FakeClipboard()
        svc = ClipboardSyncService(clipboard=clip)
        sent: list[tuple[str, dict[str, Any]]] = []

        async def _send(msg_type: str, payload: dict[str, Any]) -> bool:
            sent.append((msg_type, payload))
            return True

        # 1. Incoming push applies to Wayland clipboard and sends ack
        env = WsEnvelope.create(
            "clipboard.push",
            {"text": "2FA-998811", "mime": "text/plain", "sensitive": True},
            source="s24",
        )
        await svc.on_message(env, _send)
        assert clip.text == "2FA-998811"
        assert clip.writes[-1] == ("2FA-998811", True)
        assert sent[-1] == ("clipboard.ack", {"reply_to": env.id, "applied": True})

        # 2. Incoming image push (Android screenshot) applies via write_image + ack + notification
        import base64

        png_stub = b"\x89PNG\r\n\x1a\nfake-screenshot-bytes"
        notifier = FakeNotifier()
        img_svc = ClipboardSyncService(clipboard=clip, notifier=notifier)
        img_env = WsEnvelope.create(
            "clipboard.push",
            {
                "mime": "image/png",
                "image_base64": base64.b64encode(png_stub).decode("ascii"),
                "size": len(png_stub),
                "sensitive": False,
            },
            source="s24",
        )
        await img_svc.on_message(img_env, _send)
        assert clip.image_writes[-1] == (png_stub, "image/png")
        assert sent[-1] == ("clipboard.ack", {"reply_to": img_env.id, "applied": True})
        assert len(notifier.events) == 1
        assert "Screenshot copied" in notifier.events[0][0]

        # 3. Oversized payload rejected cleanly
        huge = WsEnvelope.create(
            "clipboard.push",
            {"text": "x" * (MAX_CLIPBOARD_CHARS + 1)},
            source="s24",
        )
        await svc.on_message(huge, _send)
        assert sent[-1] == ("clipboard.ack", {"reply_to": huge.id, "applied": False})

        # 3. Incoming request replies with current clipboard text
        req = WsEnvelope.create("clipboard.request", {}, source="s24")
        await svc.on_message(req, _send)
        assert sent[-1][0] == "clipboard.push"
        assert sent[-1][1]["text"] == "2FA-998811"
        assert sent[-1][1]["reply_to"] == req.id

        # 4. Outgoing watcher sends local Wayland copy once and ignores echoed incoming text
        await svc.start_watcher(_send)
        try:
            sent.clear()
            clip.simulate_user_copy("2FA-998811")  # echo of recent incoming -> ignored!
            await asyncio.sleep(0.05)
            assert sent == []

            clip.simulate_user_copy("copied on fedora")
            await asyncio.sleep(0.05)
            assert len(sent) == 1
            assert sent[0][0] == "clipboard.push"
            assert sent[0][1]["text"] == "copied on fedora"
        finally:
            await svc.stop_watcher()

    asyncio.run(_run())


def test_share_receiver_urls_text_and_streaming_file_download(tmp_path: Path) -> None:
    async def _run() -> None:
        cert = generate_ecdsa_self_signed_cert(tmp_path)
        file_bytes = bytes(range(256)) * 1024  # 256 KiB
        srv = MockBridgeServer(
            cert=cert,
            token="share-tok",
            share_files={"file-42": file_bytes},
        )
        port = await srv.start()
        try:
            device = PairedDevice(
                config=PairedDeviceConfig(device_name="Galaxy S24", port=port),
                secrets=PairedSecrets(token="share-tok", cert_sha256=cert.sha256_hex),
            )
            route = ActiveRoute(
                candidate=RouteCandidate(RouteKind.USB, "127.0.0.1", port, "adb:S24"),
                latency_ms=1.0,
                checked_at=0.0,
                device="Galaxy S24",
            )
            rm = StaticRouteManager(device, route)
            clip = FakeClipboard()
            clip_svc = ClipboardSyncService(clipboard=clip)
            notifier = FakeNotifier()
            opened_urls: list[str] = []

            async def _fake_open(url: str) -> bool:
                opened_urls.append(url)
                return True

            downloads = tmp_path / "Downloads"
            share_svc = ShareReceiverService(
                rm,
                clip_svc,
                downloads_dir=downloads,
                notifier=notifier,
                url_opener=_fake_open,
            )

            sent: list[tuple[str, dict[str, Any]]] = []

            async def _send(t: str, p: dict[str, Any]) -> bool:
                sent.append((t, p))
                return True

            # 1. share.url (open)
            await share_svc.on_message(
                WsEnvelope.create(
                    "share.url",
                    {
                        "item_id": "u1",
                        "url": "https://fedoraproject.org",
                        "title": "Fedora",
                        "action": "open",
                    },
                    source="s24",
                ),
                _send,
            )
            assert opened_urls == ["https://fedoraproject.org"]
            assert sent[-1] == ("share.ack", {"item_id": "u1"})

            # 2. share.url (copy)
            await share_svc.on_message(
                WsEnvelope.create(
                    "share.url",
                    {
                        "item_id": "u2",
                        "url": "https://gnome.org",
                        "action": "copy",
                    },
                    source="s24",
                ),
                _send,
            )
            assert clip.text == "https://gnome.org"
            assert sent[-1] == ("share.ack", {"item_id": "u2"})

            # 3. Unsafe URL scheme ignored (no open, no ack)
            sent_before = len(sent)
            await share_svc.on_message(
                WsEnvelope.create(
                    "share.url",
                    {"item_id": "u3", "url": "file:///etc/shadow", "action": "open"},
                    source="s24",
                ),
                _send,
            )
            assert len(sent) == sent_before
            assert len(opened_urls) == 1

            # 4. share.text -> clipboard + ack
            await share_svc.on_message(
                WsEnvelope.create(
                    "share.text",
                    {"item_id": "t1", "text": "Meet at 19:00", "title": "Note"},
                    source="s24",
                ),
                _send,
            )
            assert clip.text == "Meet at 19:00"
            assert sent[-1] == ("share.ack", {"item_id": "t1"})

            # 5. share.file_ready -> streams over TLS 1.3 + sanitizes filename + acks file_id
            await share_svc.on_message(
                WsEnvelope.create(
                    "share.file_ready",
                    {
                        "file_id": "file-42",
                        "name": "../../IMG_2026.jpg",
                        "mime": "image/jpeg",
                        "size": len(file_bytes),
                        "download_path": "/api/share/files/file-42",
                        "converted_from_heic": True,
                    },
                    source="s24",
                ),
                _send,
            )
            saved = downloads / "IMG_2026.jpg"
            assert saved.exists()
            assert saved.read_bytes() == file_bytes
            assert sent[-1] == ("share.ack", {"file_id": "file-42"})
            assert "HEIC -> JPG" in notifier.events[-1][1]
            assert len(share_svc.history) == 4
        finally:
            await srv.stop()

    asyncio.run(_run())


def test_live_wss_client_tofu_pinning_and_clipboard_roundtrip(tmp_path: Path) -> None:
    async def _run() -> None:
        cert = generate_ecdsa_self_signed_cert(tmp_path, "ws_ok")
        wrong_cert = generate_ecdsa_self_signed_cert(tmp_path, "ws_wrong")

        server_ssl = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
        server_ssl.minimum_version = ssl.TLSVersion.TLSv1_2
        server_ssl.load_cert_chain(str(cert.cert_path), str(cert.key_path))

        received_by_server: list[WsEnvelope] = []
        server_headers: list[dict[str, str]] = []
        ack_received = asyncio.Event()

        async def _ws_handler(ws: ServerConnection) -> None:
            hdrs = {k.lower(): v for k, v in ws.request.headers.items()}
            server_headers.append(hdrs)
            await ws.send(
                WsEnvelope.create(
                    "system.hello", {"device": "Galaxy S24", "v": 1}, source="s24"
                ).to_json()
            )
            await ws.send(
                WsEnvelope.create(
                    "clipboard.push",
                    {"text": "from-live-wss", "mime": "text/plain", "sensitive": False},
                    source="s24",
                ).to_json()
            )
            async for raw in ws:
                env = WsEnvelope.from_json(str(raw))
                received_by_server.append(env)
                if env.type == "clipboard.ack":
                    ack_received.set()

        async with serve(_ws_handler, "127.0.0.1", 0, ssl=server_ssl) as ws_server:
            ws_port = int(ws_server.sockets[0].getsockname()[1])

            # 1. Wrong cert must be aborted BEFORE sending HTTP Upgrade or Bearer token!
            bad_device = PairedDevice(
                config=PairedDeviceConfig(device_name="Galaxy S24", port=ws_port),
                secrets=PairedSecrets(token="do-not-leak", cert_sha256=wrong_cert.sha256_hex),
            )
            bad_route = ActiveRoute(
                candidate=RouteCandidate(RouteKind.USB, "127.0.0.1", ws_port, "adb:S24"),
                latency_ms=1.0,
                checked_at=0.0,
                device="Galaxy S24",
            )
            bad_client = BridgeWsClient(
                StaticRouteManager(bad_device, bad_route),
                reconnect_delays=(0.5,),
            )
            await bad_client.start()
            await asyncio.sleep(0.2)
            await bad_client.stop()
            assert server_headers == []  # Never even reached HTTP Upgrade!

            # 2. Valid cert connects, authenticates, receives clipboard.push, replies clipboard.ack
            good_device = PairedDevice(
                config=PairedDeviceConfig(device_name="Galaxy S24", port=ws_port),
                secrets=PairedSecrets(token="real-ws-token", cert_sha256=cert.sha256_hex),
            )
            good_route = ActiveRoute(
                candidate=RouteCandidate(RouteKind.USB, "127.0.0.1", ws_port, "adb:S24"),
                latency_ms=1.0,
                checked_at=0.0,
                device="Galaxy S24",
            )
            clip = FakeClipboard()
            clip_svc = ClipboardSyncService(clipboard=clip)
            ws_client = BridgeWsClient(
                StaticRouteManager(good_device, good_route),
                handlers=[clip_svc],
                peer_id="fedora-test",
                peer_name="Fedora ROG",
                keepalive_interval_sec=60.0,
            )
            await ws_client.start()
            try:
                await asyncio.wait_for(ack_received.wait(), timeout=3.0)
                assert clip.text == "from-live-wss"
                assert ws_client.is_connected is True
                assert ws_client.server_device == "Galaxy S24"
                assert server_headers[0]["authorization"] == "Bearer real-ws-token"
                assert server_headers[0]["x-allinone-peer-id"] == "fedora-test"
                assert server_headers[0]["x-allinone-platform"] == "linux"
                assert any(
                    e.type == "clipboard.ack" and e.payload.get("applied") is True
                    for e in received_by_server
                )
            finally:
                await ws_client.stop()

    asyncio.run(_run())
