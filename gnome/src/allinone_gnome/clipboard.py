"""Shared clipboard module (Module 4): Wayland wl-copy/wl-paste + loop guard + WSS sync."""

from __future__ import annotations

import asyncio
import base64
import hashlib
import logging
import os
import shutil
import time
from collections import deque
from dataclasses import asdict, dataclass
from pathlib import Path
from typing import Any, Awaitable, Callable, Protocol

from .desktop_notify import DesktopNotifier, GnomeDesktopNotifier
from .ws_client import SendEnvelopeFn, WsEnvelope

LOGGER = logging.getLogger(__name__)

TYPE_CLIPBOARD_PUSH = "clipboard.push"
TYPE_CLIPBOARD_ACK = "clipboard.ack"
TYPE_CLIPBOARD_REQUEST = "clipboard.request"
MAX_CLIPBOARD_CHARS = 256 * 1024
MAX_CLIPBOARD_IMAGE_BYTES = 10 * 1024 * 1024
MAX_HISTORY_ITEMS = 30
ALLOWED_IMAGE_MIMES = frozenset({"image/png", "image/jpeg", "image/webp", "image/gif"})


def _text_hash(text: str) -> str:
    return hashlib.sha256(text.encode("utf-8")).hexdigest()


@dataclass(frozen=True, slots=True)
class ClipboardItem:
    text: str
    direction: str  # "incoming" | "outgoing"
    timestamp_ms: int
    sensitive: bool = False
    peer: str = "Galaxy S24"

    def to_dict(self) -> dict[str, Any]:
        return asdict(self)


class ClipboardLoopGuard:
    """Prevents infinite echo loops between Wayland clipboard watcher and Android S24."""

    def __init__(
        self,
        *,
        suppression_window_sec: float = 3.0,
        clock: Callable[[], float] = time.monotonic,
    ) -> None:
        self._window = suppression_window_sec
        self._clock = clock
        self._last_incoming_hash: str | None = None
        self._last_incoming_at: float = 0.0
        self._last_outgoing_hash: str | None = None
        self._last_known_text: str | None = None

    def last_known_text(self) -> str | None:
        return self._last_known_text

    def mark_incoming_applied(self, text: str) -> None:
        self._last_incoming_hash = _text_hash(text)
        self._last_incoming_at = self._clock()
        self._last_known_text = text

    def should_send_outgoing(self, text: str) -> bool:
        if not text or len(text) > MAX_CLIPBOARD_CHARS:
            return False
        digest = _text_hash(text)
        now = self._clock()
        if (
            self._last_incoming_hash == digest
            and (now - self._last_incoming_at) <= self._window
        ):
            return False
        if self._last_outgoing_hash == digest:
            return False
        self._last_outgoing_hash = digest
        self._last_known_text = text
        return True

    def mark_manual_send(self, text: str) -> None:
        self._last_outgoing_hash = _text_hash(text)
        self._last_known_text = text


class SystemClipboardAdapter(Protocol):
    """Abstract system clipboard interface (mockable in tests)."""

    async def read_text(self) -> str | None: ...

    async def write_text(self, text: str, *, sensitive: bool = False) -> bool: ...

    async def write_image(self, data: bytes, mime: str = "image/png") -> bool: ...

    async def watch_changes(
        self,
        on_change: Callable[[str], Awaitable[None]],
        stop_event: asyncio.Event,
    ) -> None: ...


class WaylandClipboardAdapter:
    """Wayland clipboard integration using `wl-copy` and `wl-paste --watch`."""

    def __init__(self) -> None:
        self._wl_copy = shutil.which("wl-copy")
        self._wl_paste = shutil.which("wl-paste")

    def _detect_wayland_display(self) -> str | None:
        explicit = os.environ.get("WAYLAND_DISPLAY")
        if explicit:
            return explicit
        runtime_dir = os.environ.get("XDG_RUNTIME_DIR") or f"/run/user/{os.getuid()}"
        base = Path(runtime_dir)
        if not base.is_dir():
            return None
        preferred = base / "wayland-0"
        if preferred.exists():
            return "wayland-0"
        for candidate in sorted(base.glob("wayland-*")):
            if not candidate.name.endswith(".lock"):
                return candidate.name
        return None

    def _subprocess_env(self) -> dict[str, str] | None:
        if os.environ.get("WAYLAND_DISPLAY"):
            return None
        detected = self._detect_wayland_display()
        if not detected:
            return None
        env = dict(os.environ)
        env["WAYLAND_DISPLAY"] = detected
        return env

    @property
    def is_available(self) -> bool:
        return bool(self._wl_copy and self._wl_paste and self._detect_wayland_display())

    async def read_text(self) -> str | None:
        if not self._wl_paste:
            return None
        proc = await asyncio.create_subprocess_exec(
            self._wl_paste,
            "--no-newline",
            "--type",
            "text/plain",
            stdout=asyncio.subprocess.PIPE,
            stderr=asyncio.subprocess.DEVNULL,
            env=self._subprocess_env(),
        )
        try:
            stdout_b, _ = await asyncio.wait_for(proc.communicate(), timeout=2.0)
        except asyncio.TimeoutError:
            proc.kill()
            await proc.wait()
            return None
        if proc.returncode != 0:
            return None
        return stdout_b.decode("utf-8", errors="replace")

    async def write_text(self, text: str, *, sensitive: bool = False) -> bool:
        if not self._wl_copy:
            return False
        # IMPORTANT: stdout/stderr MUST be DEVNULL because wl-copy forks a background
        # child to serve Wayland selections and inherits open pipes if PIPE is used.
        cmd = [self._wl_copy, "--type", "text/plain"]
        if sensitive:
            # Hint for clipboard managers that support x-kde-passwordManagerHint; harmless otherwise.
            pass
        proc = await asyncio.create_subprocess_exec(
            *cmd,
            stdin=asyncio.subprocess.PIPE,
            stdout=asyncio.subprocess.DEVNULL,
            stderr=asyncio.subprocess.DEVNULL,
            env=self._subprocess_env(),
        )
        assert proc.stdin is not None
        proc.stdin.write(text.encode("utf-8"))
        proc.stdin.close()
        try:
            await asyncio.wait_for(proc.wait(), timeout=2.0)
            return proc.returncode == 0
        except asyncio.TimeoutError:
            return True

    async def write_image(self, data: bytes, mime: str = "image/png") -> bool:
        if not self._wl_copy or not data:
            return False
        safe_mime = mime if mime in ALLOWED_IMAGE_MIMES else "image/png"
        proc = await asyncio.create_subprocess_exec(
            self._wl_copy,
            "--type",
            safe_mime,
            stdin=asyncio.subprocess.PIPE,
            stdout=asyncio.subprocess.DEVNULL,
            stderr=asyncio.subprocess.DEVNULL,
            env=self._subprocess_env(),
        )
        assert proc.stdin is not None
        proc.stdin.write(data)
        proc.stdin.close()
        try:
            await asyncio.wait_for(proc.wait(), timeout=5.0)
            return proc.returncode == 0
        except asyncio.TimeoutError:
            return True

    async def watch_changes(
        self,
        on_change: Callable[[str], Awaitable[None]],
        stop_event: asyncio.Event,
    ) -> None:
        if not self._wl_paste or not self._detect_wayland_display():
            LOGGER.info("Wayland display or wl-paste unavailable; clipboard auto-watch idle")
            await stop_event.wait()
            return

        while not stop_event.is_set():
            proc = await asyncio.create_subprocess_exec(
                self._wl_paste,
                "--type",
                "text/plain",
                "--watch",
                "sh",
                "-c",
                "printf '\\0'",
                stdout=asyncio.subprocess.PIPE,
                stderr=asyncio.subprocess.DEVNULL,
                env=self._subprocess_env(),
            )
            assert proc.stdout is not None
            try:
                while not stop_event.is_set():
                    read_task = asyncio.create_task(proc.stdout.read(1))
                    stop_task = asyncio.create_task(stop_event.wait())
                    done, pending = await asyncio.wait(
                        [read_task, stop_task],
                        return_when=asyncio.FIRST_COMPLETED,
                    )
                    for task in pending:
                        task.cancel()
                    if stop_task in done:
                        break
                    marker = read_task.result()
                    if not marker:
                        break
                    text = await self.read_text()
                    if text:
                        await on_change(text)
            except asyncio.CancelledError:
                raise
            except Exception as exc:
                LOGGER.debug("wl-paste watcher error: %s", exc)
            finally:
                if proc.returncode is None:
                    proc.terminate()
                    try:
                        await asyncio.wait_for(proc.wait(), timeout=1.0)
                    except asyncio.TimeoutError:
                        proc.kill()
                        await proc.wait()
            if not stop_event.is_set():
                await asyncio.sleep(2.0)


class ClipboardSyncService:
    """Handles bidirectional `clipboard.*` sync over WSS and Wayland auto-watch."""

    def __init__(
        self,
        clipboard: SystemClipboardAdapter | None = None,
        *,
        notifier: DesktopNotifier | None = None,
        auto_apply_incoming: bool = True,
        auto_push_outgoing: bool = True,
        loop_guard: ClipboardLoopGuard | None = None,
    ) -> None:
        self._clipboard = clipboard or WaylandClipboardAdapter()
        self._notifier = notifier
        self._auto_apply_incoming = auto_apply_incoming
        self._auto_push_outgoing = auto_push_outgoing
        self._loop_guard = loop_guard or ClipboardLoopGuard()
        self._history: deque[ClipboardItem] = deque(maxlen=MAX_HISTORY_ITEMS)
        self._watch_task: asyncio.Task[None] | None = None
        self._stop_event = asyncio.Event()

    @property
    def handled_prefixes(self) -> tuple[str, ...]:
        return ("clipboard.",)

    @property
    def loop_guard(self) -> ClipboardLoopGuard:
        return self._loop_guard

    @property
    def history(self) -> list[ClipboardItem]:
        return list(self._history)

    async def start_watcher(self, send: SendEnvelopeFn) -> None:
        if not self._auto_push_outgoing or self._watch_task is not None:
            return
        self._stop_event.clear()

        async def _on_local_change(text: str) -> None:
            if not self._loop_guard.should_send_outgoing(text):
                return
            sent = await send(
                TYPE_CLIPBOARD_PUSH,
                {"text": text, "mime": "text/plain", "sensitive": False},
            )
            if sent:
                self._record(text, direction="outgoing", sensitive=False)

        self._watch_task = asyncio.create_task(
            self._clipboard.watch_changes(_on_local_change, self._stop_event)
        )

    async def stop_watcher(self) -> None:
        self._stop_event.set()
        if self._watch_task is not None:
            self._watch_task.cancel()
            try:
                await self._watch_task
            except asyncio.CancelledError:
                pass
            self._watch_task = None

    async def push_text(
        self,
        text: str,
        send: SendEnvelopeFn,
        *,
        sensitive: bool = False,
    ) -> bool:
        """Manually push text to Android S24 (e.g. from `allinone clip`)."""
        if not text or len(text) > MAX_CLIPBOARD_CHARS:
            raise ValueError(
                f"Clipboard text must be between 1 and {MAX_CLIPBOARD_CHARS} characters"
            )
        self._loop_guard.mark_manual_send(text)
        sent = await send(
            TYPE_CLIPBOARD_PUSH,
            {"text": text, "mime": "text/plain", "sensitive": sensitive},
        )
        if sent:
            self._record(text, direction="outgoing", sensitive=sensitive)
        return sent

    async def request_remote_clipboard(self, send: SendEnvelopeFn) -> bool:
        """Send `clipboard.request` to pull the latest clipboard text from S24."""
        return await send(TYPE_CLIPBOARD_REQUEST, {})

    async def apply_external_text(
        self,
        text: str,
        *,
        sensitive: bool = False,
        peer: str = "Galaxy S24",
    ) -> bool:
        """Write text from another feature (e.g. share.text / notify.otp) without bouncing back."""
        self._loop_guard.mark_incoming_applied(text)
        applied = await self._clipboard.write_text(text, sensitive=sensitive)
        self._record(text, direction="incoming", sensitive=sensitive, peer=peer)
        return applied

    async def on_message(
        self,
        envelope: WsEnvelope,
        send: SendEnvelopeFn,
    ) -> None:
        if envelope.type == TYPE_CLIPBOARD_PUSH:
            await self._handle_incoming_push(envelope, send)
        elif envelope.type == TYPE_CLIPBOARD_REQUEST:
            await self._handle_incoming_request(envelope, send)
        elif envelope.type == TYPE_CLIPBOARD_ACK:
            LOGGER.debug(
                "Received clipboard.ack for %s (applied=%s)",
                envelope.payload.get("reply_to"),
                envelope.payload.get("applied"),
            )

    async def _handle_incoming_push(
        self,
        envelope: WsEnvelope,
        send: SendEnvelopeFn,
    ) -> None:
        image_b64 = envelope.payload.get("image_base64")
        mime = str(envelope.payload.get("mime") or "text/plain").strip().lower()
        if isinstance(image_b64, str) and image_b64 and mime in ALLOWED_IMAGE_MIMES:
            await self._handle_incoming_image_push(envelope, image_b64, mime, send)
            return

        text = envelope.payload.get("text")
        if not isinstance(text, str) or not text or len(text) > MAX_CLIPBOARD_CHARS:
            await send(
                TYPE_CLIPBOARD_ACK,
                {"reply_to": envelope.id, "applied": False},
            )
            return

        sensitive = bool(envelope.payload.get("sensitive", False))
        self._loop_guard.mark_incoming_applied(text)
        applied = False
        if self._auto_apply_incoming:
            applied = await self._clipboard.write_text(text, sensitive=sensitive)
        self._record(text, direction="incoming", sensitive=sensitive, peer=envelope.source)

        await send(
            TYPE_CLIPBOARD_ACK,
            {"reply_to": envelope.id, "applied": applied},
        )

    async def _handle_incoming_image_push(
        self,
        envelope: WsEnvelope,
        image_b64: str,
        mime: str,
        send: SendEnvelopeFn,
    ) -> None:
        try:
            raw = base64.b64decode(image_b64, validate=True)
        except Exception:
            await send(TYPE_CLIPBOARD_ACK, {"reply_to": envelope.id, "applied": False})
            return

        if not raw or len(raw) > MAX_CLIPBOARD_IMAGE_BYTES:
            await send(TYPE_CLIPBOARD_ACK, {"reply_to": envelope.id, "applied": False})
            return

        applied = False
        if self._auto_apply_incoming:
            applied = await self._clipboard.write_image(raw, mime=mime)

        kb = max(1, round(len(raw) / 1024))
        label = f"[Image {mime.split('/')[-1].upper()} · {kb} KB]"
        self._record(label, direction="incoming", sensitive=False, peer=envelope.source)
        if applied and self._notifier is not None:
            await self._notifier.notify(
                "Screenshot copied from Galaxy S24",
                f"{mime.split('/')[-1].upper()} · {kb} KB — ready to paste (Ctrl+V)",
                icon="image-x-generic-symbolic",
            )

        await send(
            TYPE_CLIPBOARD_ACK,
            {"reply_to": envelope.id, "applied": applied},
        )

    async def _handle_incoming_request(
        self,
        envelope: WsEnvelope,
        send: SendEnvelopeFn,
    ) -> None:
        latest = await self._clipboard.read_text()
        if not latest:
            latest = self._loop_guard.last_known_text()
        if not latest or len(latest) > MAX_CLIPBOARD_CHARS:
            return
        self._loop_guard.mark_manual_send(latest)
        await send(
            TYPE_CLIPBOARD_PUSH,
            {
                "text": latest,
                "mime": "text/plain",
                "sensitive": False,
                "reply_to": envelope.id,
            },
        )

    def _record(
        self,
        text: str,
        *,
        direction: str,
        sensitive: bool,
        peer: str = "Galaxy S24",
    ) -> None:
        self._history.appendleft(
            ClipboardItem(
                text=text,
                direction=direction,
                timestamp_ms=int(time.time() * 1000),
                sensitive=sensitive,
                peer=peer,
            )
        )
