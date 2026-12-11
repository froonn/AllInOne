"""PC presentation/media remote and Find My Phone alarm (Module 6)."""

from __future__ import annotations

import asyncio
import json
import logging
import shutil
import time
import uuid
from typing import Any, Callable, Protocol, Sequence

from .media_mpris import DbusMprisController, MediaController
from .router import RouteManager
from .tls_client import BridgeHttpError, pinned_http_request
from .ws_client import SendEnvelopeFn, WsEnvelope

LOGGER = logging.getLogger(__name__)

TYPE_REMOTE_COMMAND = "remote.command"
TYPE_REMOTE_RING = "remote.ring"
TYPE_REMOTE_RING_ACK = "remote.ring_ack"

# X11 keysyms accepted by xdg-desktop-portal RemoteDesktop.NotifyKeyboardKeysym
KEYSYM_RIGHT = 0xFF53
KEYSYM_LEFT = 0xFF51
KEYSYM_F5 = 0xFFC2
KEYSYM_ESCAPE = 0xFF1B
KEYSYM_CONTROL_L = 0xFFE3

ALLOWED_REMOTE_ACTIONS = frozenset(
    {
        "slide_next",
        "slide_prev",
        "slide_start",
        "slide_start_ctrl_f5",
        "slide_escape",
        "media_play_pause",
        "media_next",
        "media_prev",
        "volume_up",
        "volume_down",
        "volume_mute",
        "lock_screen",
    }
)

SLIDE_ACTION_TO_KEYSYMS: dict[str, tuple[int, ...]] = {
    "slide_next": (KEYSYM_RIGHT,),
    "slide_prev": (KEYSYM_LEFT,),
    "slide_start": (KEYSYM_F5,),
    "slide_start_ctrl_f5": (KEYSYM_CONTROL_L, KEYSYM_F5),
    "slide_escape": (KEYSYM_ESCAPE,),
}


class RemoteSystemController(Protocol):
    """Abstract local PC action executor (mockable in tests)."""

    async def execute_action(self, action: str) -> bool: ...


class WaylandPortalKeyboard:
    """Lazy xdg-desktop-portal RemoteDesktop keyboard session for Wayland slide keys."""

    PORTAL_BUS = "org.freedesktop.portal.Desktop"
    PORTAL_PATH = "/org/freedesktop/portal/desktop"
    RD_IFACE = "org.freedesktop.portal.RemoteDesktop"
    REQ_IFACE = "org.freedesktop.portal.Request"
    PERSIST_UNTIL_REVOKED = 2

    def __init__(
        self,
        *,
        restore_token: str | None = None,
        on_restore_token: Callable[[str | None], None] | None = None,
    ) -> None:
        self._session_handle: str | None = None
        self._restore_token = restore_token.strip() if restore_token else None
        self._on_restore_token = on_restore_token
        self._lock = asyncio.Lock()

    @property
    def restore_token(self) -> str | None:
        return self._restore_token

    async def send_keysym(self, keysym: int) -> bool:
        return await self.send_combo((keysym,))

    async def send_combo(self, keysyms: Sequence[int]) -> bool:
        if not keysyms:
            return False
        async with self._lock:
            return await asyncio.to_thread(self._send_combo_sync, tuple(keysyms))

    def _send_combo_sync(self, keysyms: tuple[int, ...]) -> bool:
        try:
            import gi

            gi.require_version("Gio", "2.0")
            from gi.repository import Gio, GLib

            bus = Gio.bus_get_sync(Gio.BusType.SESSION, None)
            for attempt in range(2):
                if self._session_handle is None:
                    self._session_handle = self._open_session_sync(bus, Gio, GLib)
                if self._session_handle is None:
                    return False

                try:
                    self._emit_keysyms_sync(bus, Gio, GLib, self._session_handle, keysyms)
                    return True
                except Exception as exc:
                    LOGGER.info(
                        "RemoteDesktop session %s rejected key injection (%s); recreating",
                        self._session_handle,
                        exc,
                    )
                    self._session_handle = None
                    if attempt == 1:
                        return False
            return False
        except Exception as exc:
            LOGGER.warning("Wayland RemoteDesktop portal key injection failed: %s", exc)
            self._session_handle = None
            return False

    def _emit_keysyms_sync(
        self, bus, Gio, GLib, session_handle: str, keysyms: tuple[int, ...]
    ) -> None:
        # Press modifiers + key in forward order, then release in reverse order
        for keysym in keysyms:
            bus.call_sync(
                self.PORTAL_BUS,
                self.PORTAL_PATH,
                self.RD_IFACE,
                "NotifyKeyboardKeysym",
                GLib.Variant("(oa{sv}iu)", (session_handle, {}, int(keysym), 1)),
                None,
                Gio.DBusCallFlags.NONE,
                2000,
                None,
            )
        if len(keysyms) > 1:
            time.sleep(0.025)
        for keysym in reversed(keysyms):
            bus.call_sync(
                self.PORTAL_BUS,
                self.PORTAL_PATH,
                self.RD_IFACE,
                "NotifyKeyboardKeysym",
                GLib.Variant("(oa{sv}iu)", (session_handle, {}, int(keysym), 0)),
                None,
                Gio.DBusCallFlags.NONE,
                2000,
                None,
            )

    def _call_portal_request_sync(
        self,
        bus,
        Gio,
        GLib,
        method: str,
        handle_token: str,
        args,
        *,
        timeout_sec: int = 30,
    ) -> dict[str, Any] | None:
        """Subscribe to the predictable portal Request path BEFORE invoking the D-Bus method.

        Subscribing beforehand eliminates the xdg-desktop-portal race where fast methods
        (CreateSession / SelectDevices, ~0.6 ms) emit Response before signal_subscribe runs.
        """
        sender = bus.get_unique_name().lstrip(":").replace(".", "_")
        req_path = f"/org/freedesktop/portal/desktop/request/{sender}/{handle_token}"

        ctx = GLib.MainContext.new()
        ctx.push_thread_default()
        loop = GLib.MainLoop.new(ctx, False)
        outcome: dict[str, Any] = {}

        def _on_response(_conn, _sender, _path, _iface, _signal, params):
            code, results = params.unpack()
            outcome["code"] = int(code)
            outcome["results"] = dict(results)
            loop.quit()

        sub_id = bus.signal_subscribe(
            self.PORTAL_BUS,
            self.REQ_IFACE,
            "Response",
            req_path,
            None,
            Gio.DBusSignalFlags.NONE,
            _on_response,
        )

        def _on_timeout() -> bool:
            loop.quit()
            return False

        timeout_src = GLib.timeout_source_new_seconds(timeout_sec)
        timeout_src.set_callback(_on_timeout)
        timeout_src.attach(ctx)
        try:
            bus.call_sync(
                self.PORTAL_BUS,
                self.PORTAL_PATH,
                self.RD_IFACE,
                method,
                args,
                None,
                Gio.DBusCallFlags.NONE,
                5000,
                None,
            )
            loop.run()
        finally:
            timeout_src.destroy()
            bus.signal_unsubscribe(sub_id)
            ctx.pop_thread_default()

        if outcome.get("code") != 0:
            return None
        return outcome.get("results") or {}

    def _open_session_sync(self, bus, Gio, GLib) -> str | None:
        create_tok = f"allinone_{uuid.uuid4().hex[:10]}"
        session_token = f"allinone_sess_{uuid.uuid4().hex[:10]}"
        created = self._call_portal_request_sync(
            bus,
            Gio,
            GLib,
            "CreateSession",
            create_tok,
            GLib.Variant(
                "(a{sv})",
                (
                    {
                        "handle_token": GLib.Variant("s", create_tok),
                        "session_handle_token": GLib.Variant("s", session_token),
                    },
                ),
            ),
            timeout_sec=5,
        )
        if not created or "session_handle" not in created:
            return None
        session_handle = str(created["session_handle"])

        sel_tok = f"sel_{uuid.uuid4().hex[:10]}"
        select_options: dict[str, Any] = {
            "handle_token": GLib.Variant("s", sel_tok),
            "types": GLib.Variant("u", 1),  # 1 = KEYBOARD
            "persist_mode": GLib.Variant("u", self.PERSIST_UNTIL_REVOKED),
        }
        if self._restore_token:
            select_options["restore_token"] = GLib.Variant("s", self._restore_token)

        sel = self._call_portal_request_sync(
            bus,
            Gio,
            GLib,
            "SelectDevices",
            sel_tok,
            GLib.Variant("(oa{sv})", (session_handle, select_options)),
            timeout_sec=5,
        )
        if sel is None:
            return None

        start_tok = f"start_{uuid.uuid4().hex[:10]}"
        started = self._call_portal_request_sync(
            bus,
            Gio,
            GLib,
            "Start",
            start_tok,
            GLib.Variant(
                "(osa{sv})",
                (
                    session_handle,
                    "",
                    {"handle_token": GLib.Variant("s", start_tok)},
                ),
            ),
            timeout_sec=60,
        )
        if started is None:
            # If a previously saved restore_token was revoked/expired, clear it for next try
            if self._restore_token:
                self._restore_token = None
                if self._on_restore_token:
                    self._on_restore_token(None)
            return None

        new_token = started.get("restore_token")
        if isinstance(new_token, str) and new_token.strip():
            cleaned = new_token.strip()
            if cleaned != self._restore_token:
                self._restore_token = cleaned
                if self._on_restore_token:
                    self._on_restore_token(cleaned)
                LOGGER.info("Persisted Wayland RemoteDesktop restore_token")
        return session_handle


class GnomeRemoteController:
    """Executes whitelisted remote actions on Fedora GNOME (Wayland)."""

    def __init__(
        self,
        *,
        media: MediaController | None = None,
        portal_keyboard: WaylandPortalKeyboard | None = None,
    ) -> None:
        self._media = media or DbusMprisController()
        self._portal_kb = portal_keyboard or WaylandPortalKeyboard()
        self._wpctl = shutil.which("wpctl")
        self._loginctl = shutil.which("loginctl")

    async def execute_action(self, action: str) -> bool:
        if action not in ALLOWED_REMOTE_ACTIONS:
            return False

        if action == "media_play_pause":
            return await self._media.play_pause()
        if action == "media_next":
            return await self._media.next_track()
        if action == "media_prev":
            return await self._media.previous_track()

        if action == "volume_up":
            return await self._run_wpctl(["set-volume", "-l", "1.0", "@DEFAULT_AUDIO_SINK@", "5%+"])
        if action == "volume_down":
            return await self._run_wpctl(["set-volume", "@DEFAULT_AUDIO_SINK@", "5%-"])
        if action == "volume_mute":
            return await self._run_wpctl(["set-mute", "@DEFAULT_AUDIO_SINK@", "toggle"])

        if action == "lock_screen":
            return await self._lock_screen()

        if action in SLIDE_ACTION_TO_KEYSYMS:
            return await self._portal_kb.send_combo(SLIDE_ACTION_TO_KEYSYMS[action])

        return False

    async def _run_wpctl(self, args: list[str]) -> bool:
        if not self._wpctl:
            return False
        proc = await asyncio.create_subprocess_exec(
            self._wpctl,
            *args,
            stdout=asyncio.subprocess.DEVNULL,
            stderr=asyncio.subprocess.DEVNULL,
        )
        await asyncio.wait_for(proc.wait(), timeout=2.0)
        return proc.returncode == 0

    async def _lock_screen(self) -> bool:
        if self._loginctl:
            proc = await asyncio.create_subprocess_exec(
                self._loginctl,
                "lock-session",
                stdout=asyncio.subprocess.DEVNULL,
                stderr=asyncio.subprocess.DEVNULL,
            )
            await asyncio.wait_for(proc.wait(), timeout=2.0)
            if proc.returncode == 0:
                return True
        return False


class RemoteCommandService:
    """Processes incoming `remote.*` envelopes from Galaxy S24."""

    def __init__(self, controller: RemoteSystemController | None = None) -> None:
        self._controller = controller or GnomeRemoteController()
        self.last_action: str | None = None
        self.last_ringing_ack: bool | None = None

    @property
    def handled_prefixes(self) -> tuple[str, ...]:
        return ("remote.",)

    async def on_message(
        self,
        envelope: WsEnvelope,
        send: SendEnvelopeFn,
    ) -> None:
        if envelope.type == TYPE_REMOTE_COMMAND:
            action = str(envelope.payload.get("action") or "").strip()
            if action not in ALLOWED_REMOTE_ACTIONS:
                LOGGER.warning("Ignoring non-whitelisted remote.command action: %r", action)
                return
            ok = await self._controller.execute_action(action)
            self.last_action = action
            LOGGER.info("Executed remote.command(%s) -> %s", action, ok)
        elif envelope.type == TYPE_REMOTE_RING_ACK:
            self.last_ringing_ack = bool(envelope.payload.get("ringing", False))


async def trigger_phone_ring(
    route_manager: RouteManager,
    *,
    stop: bool = False,
    duration_sec: int = 30,
    send_ws: SendEnvelopeFn | None = None,
) -> dict[str, Any]:
    """Trigger or stop Find My Phone alarm on S24 (prefers REST /api/ring, falls back to WS)."""
    clamped = max(5, min(120, int(duration_sec)))
    route = route_manager.active_route
    if route is None:
        route = await route_manager.select_best_route()
    if route is not None:
        device = route_manager.device
        method = "DELETE" if stop else "POST"
        path = "/api/ring" if stop else f"/api/ring?duration={clamped}"
        resp = await pinned_http_request(
            route.candidate.host,
            route.candidate.port,
            method,
            path,
            token=device.token,
            expected_sha256=device.cert_sha256,
            timeout=3.0,
        )
        if resp.status not in (200, 204):
            raise BridgeHttpError(resp.status, resp.reason, resp.body)
        if resp.body:
            return dict(json.loads(resp.body.decode("utf-8")))
        return {"ok": True, "ringing": not stop, "duration_sec": 0 if stop else clamped}

    if send_ws is not None:
        sent = await send_ws(
            TYPE_REMOTE_RING,
            {"action": "stop" if stop else "start", "duration_sec": clamped},
        )
        if sent:
            return {"ok": True, "ringing": not stop, "duration_sec": clamped, "via": "ws"}

    raise RuntimeError("Galaxy S24 is unreachable on USB, Wi-Fi/Hotspot, and WireGuard")
