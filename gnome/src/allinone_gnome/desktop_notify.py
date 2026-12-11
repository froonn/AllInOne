"""GNOME desktop notification helper (D-Bus org.freedesktop.Notifications + notify-send fallback)."""

from __future__ import annotations

import asyncio
import logging
import shutil
from typing import Protocol

LOGGER = logging.getLogger(__name__)


class DesktopNotifier(Protocol):
    """Pluggable desktop notification interface (mockable in tests)."""

    async def notify(
        self,
        summary: str,
        body: str = "",
        *,
        urgency: str = "normal",
        replace_id: int = 0,
        icon: str = "phone-symbolic",
    ) -> int: ...

    async def close(self, notification_id: int) -> None: ...


class GnomeDesktopNotifier:
    """Sends GNOME notifications via Session D-Bus (with notify-send fallback)."""

    def __init__(self, app_name: str = "AllInOne") -> None:
        self._app_name = app_name
        self._proxy = None
        self._dbus_failed = False

    def _get_proxy(self):
        if self._proxy is not None or self._dbus_failed:
            return self._proxy
        try:
            import gi

            gi.require_version("Gio", "2.0")
            from gi.repository import Gio

            self._proxy = Gio.DBusProxy.new_for_bus_sync(
                Gio.BusType.SESSION,
                Gio.DBusProxyFlags.NONE,
                None,
                "org.freedesktop.Notifications",
                "/org/freedesktop/Notifications",
                "org.freedesktop.Notifications",
                None,
            )
            return self._proxy
        except Exception as exc:
            LOGGER.debug("D-Bus Notifications unavailable (%s); falling back to notify-send", exc)
            self._dbus_failed = True
            return None

    async def notify(
        self,
        summary: str,
        body: str = "",
        *,
        urgency: str = "normal",
        replace_id: int = 0,
        icon: str = "phone-symbolic",
    ) -> int:
        proxy = self._get_proxy()
        if proxy is not None:
            try:
                from gi.repository import GLib

                urgency_byte = {"low": 0, "normal": 1, "critical": 2}.get(urgency, 1)
                hints = {"urgency": GLib.Variant("y", urgency_byte)}
                params = GLib.Variant(
                    "(susssasa{sv}i)",
                    (
                        self._app_name,
                        int(replace_id),
                        icon,
                        summary,
                        body,
                        [],
                        hints,
                        -1,
                    ),
                )
                result = await asyncio.to_thread(
                    proxy.call_sync,
                    "Notify",
                    params,
                    0,
                    2000,
                    None,
                )
                return int(result.unpack()[0])
            except Exception as exc:
                LOGGER.debug("D-Bus Notify failed (%s); falling back to notify-send", exc)

        if shutil.which("notify-send"):
            cmd = [
                "notify-send",
                "-a",
                self._app_name,
                "-u",
                urgency,
                "-i",
                icon,
                summary,
            ]
            if body:
                cmd.append(body)
            proc = await asyncio.create_subprocess_exec(
                *cmd,
                stdout=asyncio.subprocess.DEVNULL,
                stderr=asyncio.subprocess.DEVNULL,
            )
            await proc.wait()
        return 0

    async def close(self, notification_id: int) -> None:
        if notification_id <= 0:
            return
        proxy = self._get_proxy()
        if proxy is None:
            return
        try:
            from gi.repository import GLib

            params = GLib.Variant("(u)", (int(notification_id),))
            await asyncio.to_thread(
                proxy.call_sync,
                "CloseNotification",
                params,
                0,
                1500,
                None,
            )
        except Exception as exc:
            LOGGER.debug("D-Bus CloseNotification(%s) failed: %s", notification_id, exc)
