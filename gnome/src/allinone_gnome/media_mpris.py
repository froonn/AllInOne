"""Native Session D-Bus MPRIS2 media controller (no external `playerctl` required)."""

from __future__ import annotations

import asyncio
import logging
from typing import Protocol

LOGGER = logging.getLogger(__name__)

MPRIS_PREFIX = "org.mpris.MediaPlayer2."
MPRIS_PATH = "/org/mpris/MediaPlayer2"
MPRIS_PLAYER_IFACE = "org.mpris.MediaPlayer2.Player"


class MediaController(Protocol):
    """Abstract media playback controller (mockable in tests)."""

    async def pause_all_playing(self) -> list[str]: ...

    async def play_pause(self) -> bool: ...

    async def next_track(self) -> bool: ...

    async def previous_track(self) -> bool: ...


class DbusMprisController:
    """Controls active media players directly over Session D-Bus (org.mpris.MediaPlayer2.*)."""

    def _get_bus(self):
        import gi

        gi.require_version("Gio", "2.0")
        from gi.repository import Gio

        return Gio.bus_get_sync(Gio.BusType.SESSION, None)

    def _list_players_sync(self, bus) -> list[str]:
        from gi.repository import Gio

        res = bus.call_sync(
            "org.freedesktop.DBus",
            "/org/freedesktop/DBus",
            "org.freedesktop.DBus",
            "ListNames",
            None,
            None,
            Gio.DBusCallFlags.NONE,
            1500,
            None,
        )
        names = res.unpack()[0]
        return sorted(n for n in names if str(n).startswith(MPRIS_PREFIX))

    def _get_playback_status_sync(self, bus, bus_name: str) -> str | None:
        from gi.repository import Gio, GLib

        try:
            res = bus.call_sync(
                bus_name,
                MPRIS_PATH,
                "org.freedesktop.DBus.Properties",
                "Get",
                GLib.Variant("(ss)", (MPRIS_PLAYER_IFACE, "PlaybackStatus")),
                None,
                Gio.DBusCallFlags.NONE,
                1000,
                None,
            )
            return str(res.unpack()[0])
        except Exception:
            return None

    def _call_player_method_sync(self, bus, bus_name: str, method: str) -> bool:
        from gi.repository import Gio

        try:
            bus.call_sync(
                bus_name,
                MPRIS_PATH,
                MPRIS_PLAYER_IFACE,
                method,
                None,
                None,
                Gio.DBusCallFlags.NONE,
                1500,
                None,
            )
            return True
        except Exception as exc:
            LOGGER.debug("MPRIS %s.%s failed: %s", bus_name, method, exc)
            return False

    def _select_primary_player_sync(self, bus) -> str | None:
        players = self._list_players_sync(bus)
        if not players:
            return None
        for name in players:
            if self._get_playback_status_sync(bus, name) == "Playing":
                return name
        for name in players:
            if self._get_playback_status_sync(bus, name) == "Paused":
                return name
        return players[0]

    async def pause_all_playing(self) -> list[str]:
        def _work() -> list[str]:
            try:
                bus = self._get_bus()
            except Exception as exc:
                LOGGER.debug("Session D-Bus unavailable for MPRIS pause: %s", exc)
                return []
            paused: list[str] = []
            for name in self._list_players_sync(bus):
                if self._get_playback_status_sync(bus, name) == "Playing":
                    if self._call_player_method_sync(bus, name, "Pause"):
                        paused.append(name)
            return paused

        return await asyncio.to_thread(_work)

    async def _dispatch_primary(self, method: str) -> bool:
        def _work() -> bool:
            try:
                bus = self._get_bus()
            except Exception as exc:
                LOGGER.debug("Session D-Bus unavailable for MPRIS %s: %s", method, exc)
                return False
            target = self._select_primary_player_sync(bus)
            if not target:
                return False
            return self._call_player_method_sync(bus, target, method)

        return await asyncio.to_thread(_work)

    async def play_pause(self) -> bool:
        return await self._dispatch_primary("PlayPause")

    async def next_track(self) -> bool:
        return await self._dispatch_primary("Next")

    async def previous_track(self) -> bool:
        return await self._dispatch_primary("Previous")
