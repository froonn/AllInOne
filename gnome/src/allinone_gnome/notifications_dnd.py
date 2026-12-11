"""Calls, 2FA OTP forwarding, and two-way GNOME DND sync (Module 7)."""

from __future__ import annotations

import asyncio
import logging
import shutil
import time
from collections import deque
from dataclasses import asdict, dataclass
from typing import Any, Awaitable, Callable, Protocol

from .clipboard import ClipboardSyncService
from .desktop_notify import DesktopNotifier, GnomeDesktopNotifier
from .media_mpris import DbusMprisController, MediaController
from .ws_client import SendEnvelopeFn, WsEnvelope

LOGGER = logging.getLogger(__name__)

TYPE_NOTIFY_CALL = "notify.call"
TYPE_NOTIFY_OTP = "notify.otp"
TYPE_DND_STATE = "dnd.state"
TYPE_DND_ACK = "dnd.ack"

LOCAL_DEVICE_ID = "fedora"
GSETTINGS_DND_SCHEMA = "org.gnome.desktop.notifications"
GSETTINGS_DND_KEY = "show-banners"
MAX_EVENT_LOG = 30


@dataclass(frozen=True, slots=True)
class NotificationEvent:
    kind: str  # "call" | "otp" | "dnd_in" | "dnd_out"
    title: str
    detail: str
    timestamp_ms: int

    def to_dict(self) -> dict[str, Any]:
        return asdict(self)


class DndSyncCoordinator:
    """Anti-loop coordinator mirroring Android's 2s debounce + source_device guard."""

    def __init__(
        self,
        *,
        local_device_id: str = LOCAL_DEVICE_ID,
        debounce_sec: float = 2.0,
        clock: Callable[[], float] = time.monotonic,
    ) -> None:
        self._local_device_id = local_device_id
        self._debounce = debounce_sec
        self._clock = clock
        self._last_remote_enabled: bool | None = None
        self._last_remote_applied_at: float = 0.0
        self._last_remote_ts_ms: int = 0
        self._last_sent_enabled: bool | None = None

    def should_apply_remote(
        self,
        enabled: bool,
        source_device: str,
        remote_ts_ms: int,
    ) -> bool:
        if source_device == self._local_device_id:
            return False
        if remote_ts_ms > 0 and remote_ts_ms < self._last_remote_ts_ms:
            return False
        self._last_remote_enabled = enabled
        self._last_remote_applied_at = self._clock()
        if remote_ts_ms > 0:
            self._last_remote_ts_ms = remote_ts_ms
        self._last_sent_enabled = enabled
        return True

    def should_emit_local(self, enabled: bool) -> bool:
        now = self._clock()
        if (
            self._last_remote_enabled == enabled
            and (now - self._last_remote_applied_at) <= self._debounce
        ):
            return False
        if self._last_sent_enabled == enabled:
            return False
        self._last_sent_enabled = enabled
        return True


class DndAdapter(Protocol):
    """Abstract GNOME Do Not Disturb interface (mockable in tests)."""

    async def get_dnd_enabled(self) -> bool | None: ...

    async def set_dnd_enabled(self, enabled: bool) -> bool: ...

    async def watch_dnd(
        self,
        on_change: Callable[[bool], Awaitable[None]],
        stop_event: asyncio.Event,
    ) -> None: ...


class GnomeGsettingsDndAdapter:
    """Reads, sets, and monitors GNOME DND via `gsettings ... show-banners`."""

    def __init__(self) -> None:
        self._gsettings = shutil.which("gsettings")

    async def get_dnd_enabled(self) -> bool | None:
        if not self._gsettings:
            return None
        proc = await asyncio.create_subprocess_exec(
            self._gsettings,
            "get",
            GSETTINGS_DND_SCHEMA,
            GSETTINGS_DND_KEY,
            stdout=asyncio.subprocess.PIPE,
            stderr=asyncio.subprocess.DEVNULL,
        )
        out_b, _ = await asyncio.wait_for(proc.communicate(), timeout=2.0)
        if proc.returncode != 0:
            return None
        val = out_b.decode("utf-8", errors="replace").strip().lower()
        if val == "true":
            return False  # banners shown -> DND OFF
        if val == "false":
            return True  # banners hidden -> DND ON
        return None

    async def set_dnd_enabled(self, enabled: bool) -> bool:
        if not self._gsettings:
            return False
        show_banners = "false" if enabled else "true"
        proc = await asyncio.create_subprocess_exec(
            self._gsettings,
            "set",
            GSETTINGS_DND_SCHEMA,
            GSETTINGS_DND_KEY,
            show_banners,
            stdout=asyncio.subprocess.DEVNULL,
            stderr=asyncio.subprocess.DEVNULL,
        )
        await asyncio.wait_for(proc.wait(), timeout=2.0)
        return proc.returncode == 0

    async def watch_dnd(
        self,
        on_change: Callable[[bool], Awaitable[None]],
        stop_event: asyncio.Event,
    ) -> None:
        if not self._gsettings:
            await stop_event.wait()
            return

        while not stop_event.is_set():
            proc = await asyncio.create_subprocess_exec(
                self._gsettings,
                "monitor",
                GSETTINGS_DND_SCHEMA,
                GSETTINGS_DND_KEY,
                stdout=asyncio.subprocess.PIPE,
                stderr=asyncio.subprocess.DEVNULL,
            )
            assert proc.stdout is not None
            try:
                while not stop_event.is_set():
                    line_task = asyncio.create_task(proc.stdout.readline())
                    stop_task = asyncio.create_task(stop_event.wait())
                    done, pending = await asyncio.wait(
                        [line_task, stop_task],
                        return_when=asyncio.FIRST_COMPLETED,
                    )
                    for task in pending:
                        task.cancel()
                    if stop_task in done:
                        break
                    raw_line = line_task.result()
                    if not raw_line:
                        break
                    line = raw_line.decode("utf-8", errors="replace").strip().lower()
                    # Format: "show-banners: false"
                    if "false" in line:
                        await on_change(True)
                    elif "true" in line:
                        await on_change(False)
            except asyncio.CancelledError:
                raise
            except Exception as exc:
                LOGGER.debug("gsettings DND monitor error: %s", exc)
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


class NotificationsDndService:
    """Handles `notify.call`, `notify.otp`, and bidirectional `dnd.state`."""

    def __init__(
        self,
        clipboard_service: ClipboardSyncService,
        *,
        notifier: DesktopNotifier | None = None,
        media_controller: MediaController | None = None,
        dnd_adapter: DndAdapter | None = None,
        coordinator: DndSyncCoordinator | None = None,
        sync_dnd: bool = True,
        pause_media_on_call: bool = True,
    ) -> None:
        self._clipboard = clipboard_service
        self._notifier = notifier or GnomeDesktopNotifier()
        self._media = media_controller or DbusMprisController()
        self._dnd = dnd_adapter or GnomeGsettingsDndAdapter()
        self._coordinator = coordinator or DndSyncCoordinator()
        self._sync_dnd = sync_dnd
        self._pause_media_on_call = pause_media_on_call

        self._active_call_notif_id: int = 0
        self._paused_players: list[str] = []
        self._events: deque[NotificationEvent] = deque(maxlen=MAX_EVENT_LOG)
        self._watch_task: asyncio.Task[None] | None = None
        self._stop_event = asyncio.Event()

    @property
    def handled_prefixes(self) -> tuple[str, ...]:
        return ("notify.", "dnd.")

    @property
    def events(self) -> list[NotificationEvent]:
        return list(self._events)

    async def start_watcher(self, send: SendEnvelopeFn) -> None:
        if not self._sync_dnd or self._watch_task is not None:
            return
        self._stop_event.clear()

        # Prime coordinator with current GNOME DND state so startup doesn't emit a spurious event.
        current = await self._dnd.get_dnd_enabled()
        if current is not None:
            self._coordinator.should_emit_local(current)

        async def _on_local_dnd(enabled: bool) -> None:
            if not self._coordinator.should_emit_local(enabled):
                return
            now_ms = int(time.time() * 1000)
            sent = await send(
                TYPE_DND_STATE,
                {
                    "enabled": enabled,
                    "source_device": LOCAL_DEVICE_ID,
                    "timestamp": now_ms,
                },
            )
            if sent:
                self._record(
                    "dnd_out",
                    "GNOME DND",
                    "DND ON" if enabled else "DND OFF",
                )

        self._watch_task = asyncio.create_task(
            self._dnd.watch_dnd(_on_local_dnd, self._stop_event)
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

    async def on_message(
        self,
        envelope: WsEnvelope,
        send: SendEnvelopeFn,
    ) -> None:
        if envelope.type == TYPE_NOTIFY_CALL:
            await self._handle_call(envelope)
        elif envelope.type == TYPE_NOTIFY_OTP:
            await self._handle_otp(envelope)
        elif envelope.type == TYPE_DND_STATE:
            await self._handle_remote_dnd(envelope, send)
        elif envelope.type == TYPE_DND_ACK:
            LOGGER.debug("Received dnd.ack: %s", envelope.payload)

    async def _handle_call(self, envelope: WsEnvelope) -> None:
        payload = envelope.payload
        state = str(payload.get("state") or "").strip().lower()
        caller = str(payload.get("caller") or "Unknown caller").strip()
        app = str(payload.get("app") or "Phone").strip()
        pause_media = bool(payload.get("pause_media", True))

        if state == "ringing":
            if pause_media and self._pause_media_on_call:
                self._paused_players = await self._media.pause_all_playing()
            self._active_call_notif_id = await self._notifier.notify(
                f"Incoming call: {caller}",
                f"via {app} on Galaxy S24",
                urgency="critical",
                replace_id=self._active_call_notif_id,
                icon="call-start-symbolic",
            )
            self._record("call", caller, f"ringing ({app})")
        elif state == "answered":
            self._active_call_notif_id = await self._notifier.notify(
                f"Call in progress: {caller}",
                f"via {app} on Galaxy S24",
                urgency="normal",
                replace_id=self._active_call_notif_id,
                icon="call-start-symbolic",
            )
            self._record("call", caller, f"answered ({app})")
        elif state == "ended":
            if self._active_call_notif_id:
                await self._notifier.close(self._active_call_notif_id)
                self._active_call_notif_id = 0
            self._paused_players = []
            self._record("call", caller, f"ended ({app})")

    async def _handle_otp(self, envelope: WsEnvelope) -> None:
        payload = envelope.payload
        code = str(payload.get("code") or "").strip()
        if not code:
            return
        sender = str(payload.get("sender") or "2FA").strip()
        snippet = str(payload.get("snippet") or "").strip()

        await self._clipboard.apply_external_text(
            code,
            sensitive=True,
            peer=envelope.source,
        )
        body = f"From {sender} — copied to clipboard"
        if snippet:
            body = f"{body}\n{snippet[:100]}"
        await self._notifier.notify(
            f"2FA Code: {code}",
            body,
            urgency="normal",
            icon="dialog-password-symbolic",
        )
        self._record("otp", f"2FA from {sender}", "copied to clipboard")

    async def _handle_remote_dnd(
        self,
        envelope: WsEnvelope,
        send: SendEnvelopeFn,
    ) -> None:
        payload = envelope.payload
        if "enabled" not in payload or not isinstance(payload["enabled"], bool):
            return
        enabled = bool(payload["enabled"])
        source_device = str(payload.get("source_device") or envelope.source)
        remote_ts = int(payload.get("timestamp") or envelope.ts or 0)

        applied = False
        if self._sync_dnd and self._coordinator.should_apply_remote(
            enabled, source_device, remote_ts
        ):
            applied = await self._dnd.set_dnd_enabled(enabled)
            if applied:
                self._record(
                    "dnd_in",
                    source_device,
                    "DND ON" if enabled else "DND OFF",
                )

        await send(
            TYPE_DND_ACK,
            {
                "reply_to": envelope.id,
                "applied": applied,
                "enabled": enabled,
            },
        )

    def _record(self, kind: str, title: str, detail: str) -> None:
        self._events.appendleft(
            NotificationEvent(
                kind=kind,
                title=title,
                detail=detail,
                timestamp_ms=int(time.time() * 1000),
            )
        )
