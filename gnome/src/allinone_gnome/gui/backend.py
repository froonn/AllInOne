"""Async-to-thread worker helper connecting GTK4 UI cleanly to `allinone-daemon`."""

from __future__ import annotations

import asyncio
import json
import os
import shutil
import subprocess
import threading
from pathlib import Path
from typing import Any, Callable

from ..ipc import DaemonIpcClient
from ..models import PairingPayload
from ..storage import DeviceRepository, default_config_dir
from ..telemetry import LinuxAsusTelemetryBackend
from .i18n import LANGUAGE_CHOICES


def load_saved_language(config_dir: Path | None = None) -> str:
    """Read preferred UI language ('system' | 'ru' | 'en' | 'pl') from config or ui.json."""
    base = config_dir or default_config_dir()
    cfg = DeviceRepository(config_dir=base).load_config()
    if cfg is not None and cfg.settings.language in LANGUAGE_CHOICES:
        return cfg.settings.language
    ui_file = base / "ui.json"
    if ui_file.exists():
        try:
            data = json.loads(ui_file.read_text(encoding="utf-8"))
            lang = str(data.get("language") or "system").strip().lower()
            if lang in LANGUAGE_CHOICES:
                return lang
        except Exception:
            pass
    return "system"


def save_ui_language_pref(language: str, config_dir: Path | None = None) -> None:
    cleaned = language if language in LANGUAGE_CHOICES else "system"
    base = config_dir or default_config_dir()
    base.mkdir(parents=True, exist_ok=True)
    ui_file = base / "ui.json"
    tmp = ui_file.with_suffix(".tmp")
    tmp.write_text(json.dumps({"language": cleaned}, indent=2), encoding="utf-8")
    os.replace(tmp, ui_file)


def run_async_in_thread(
    coro_fn: Callable[[], Any],
    on_success: Callable[[Any], None] | None = None,
    on_error: Callable[[Exception], None] | None = None,
) -> None:
    """Execute a coroutine in a daemon thread and deliver results on GLib main loop."""
    from gi.repository import GLib

    def _worker() -> None:
        try:
            result = asyncio.run(coro_fn())
        except Exception as exc:
            if on_error is not None:
                GLib.idle_add(on_error, exc)
            return
        if on_success is not None:
            GLib.idle_add(on_success, result)

    threading.Thread(target=_worker, daemon=True).start()


class GuiBackend:
    """High-level async facade over DaemonIpcClient with graceful stopped-daemon fallback."""

    def __init__(self, ipc: DaemonIpcClient | None = None) -> None:
        self._ipc = ipc or DaemonIpcClient()

    async def fetch_dashboard(self, *, refresh: bool = False) -> dict[str, Any]:
        if await self._ipc.is_running():
            return await self._ipc.call("dashboard", {"refresh": refresh}, timeout=6.0)

        # Fallback snapshot when daemon is stopped so the window still renders cleanly.
        repo = DeviceRepository()
        cfg = repo.load_config()
        snap = await LinuxAsusTelemetryBackend().collect()
        return {
            "status": {
                "daemon_running": False,
                "paired": cfg is not None,
                "device_name": cfg.device_name if cfg else None,
                "cert_sha256_prefix": cfg.cert_sha256_prefix if cfg else "",
                "wg_ip": cfg.wg_ip if cfg else None,
                "proxy_running": False,
                "ws_connected": False,
                "gvfs_mounted": False,
                "gvfs_path": None,
                "downloads_dir": str(
                    Path(cfg.settings.downloads_dir).expanduser()
                    if cfg
                    else Path.home() / "Downloads" / "AllInOne"
                ),
                "route": None,
                "device_status": None,
                "laptop_telemetry": snap.to_dict(),
            },
            "clipboard_history": [],
            "share_history": [],
            "events": [],
            "settings": cfg.settings.to_dict() if cfg else None,
            "has_remote_restore_token": bool(cfg and cfg.remote_restore_token),
        }

    async def fetch_routes(self) -> dict[str, Any]:
        if not await self._ipc.is_running():
            raise RuntimeError("Фоновый демон allinone-daemon не запущен")
        return await self._ipc.call("routes", timeout=8.0)

    async def refresh_route(self) -> dict[str, Any]:
        return await self._ipc.call("refresh_route", timeout=6.0)

    async def mount(self, *, open_files: bool = True) -> dict[str, Any]:
        return await self._ipc.call("mount", {"open": open_files}, timeout=20.0)

    async def umount(self) -> dict[str, Any]:
        return await self._ipc.call("umount", {}, timeout=12.0)

    async def ring(self, *, stop: bool = False, duration_sec: int = 30) -> dict[str, Any]:
        return await self._ipc.call(
            "ring", {"stop": stop, "duration_sec": duration_sec}, timeout=6.0
        )

    async def push_clipboard(self, text: str | None = None, *, sensitive: bool = False) -> dict[str, Any]:
        payload_text = text
        if payload_text is None:
            from ..clipboard import WaylandClipboardAdapter

            payload_text = await WaylandClipboardAdapter().read_text()
        if not payload_text:
            raise RuntimeError("Буфер обмена Wayland пуст")
        return await self._ipc.call(
            "clip_push",
            {"text": payload_text, "sensitive": sensitive},
            timeout=4.0,
        )

    async def pull_clipboard(self) -> dict[str, Any]:
        return await self._ipc.call("clip_pull", {}, timeout=4.0)

    async def copy_local_text(self, text: str) -> bool:
        from ..clipboard import WaylandClipboardAdapter

        return await WaylandClipboardAdapter().write_text(text)

    async def push_telemetry(self) -> dict[str, Any]:
        return await self._ipc.call("telemetry", {"push": True}, timeout=5.0)

    async def update_settings(self, updates: dict[str, Any]) -> dict[str, Any]:
        if "language" in updates:
            save_ui_language_pref(str(updates["language"]))
        if await self._ipc.is_running():
            try:
                return await self._ipc.call("update_settings", {"settings": updates}, timeout=5.0)
            except Exception:
                # Allow language change even when no device is paired yet
                if set(updates.keys()) == {"language"}:
                    return {"settings": {"language": updates["language"]}}
                raise
        repo = DeviceRepository()
        updated = repo.update_settings(updates)
        if updated is None:
            if set(updates.keys()) == {"language"}:
                return {"settings": {"language": updates["language"]}}
            raise RuntimeError("No paired device configured")
        return {"settings": updated.to_dict()}

    async def pair(self, raw_json: str) -> dict[str, Any]:
        if await self._ipc.is_running():
            return await self._ipc.call("pair", {"json": raw_json}, timeout=6.0)
        payload = PairingPayload.from_json(raw_json)
        repo = DeviceRepository()
        saved = repo.save_pairing(payload)
        return {"paired": True, "device_name": saved.device_name, "route": None}

    async def unpair(self) -> dict[str, Any]:
        if await self._ipc.is_running():
            return await self._ipc.call("unpair", {}, timeout=4.0)
        DeviceRepository().clear()
        return {"paired": False}

    async def clear_remote_token(self) -> dict[str, Any]:
        if await self._ipc.is_running():
            return await self._ipc.call("clear_remote_token", {}, timeout=4.0)
        DeviceRepository().update_remote_restore_token(None)
        return {"cleared": True}

    async def control_systemd_daemon(self, action: str = "restart") -> bool:
        if action not in ("start", "restart", "stop"):
            raise ValueError(f"Unsupported action: {action}")
        if not shutil.which("systemctl"):
            raise RuntimeError("systemctl не найден")
        proc = await asyncio.create_subprocess_exec(
            "systemctl",
            "--user",
            action,
            "allinone-daemon.service",
            stdout=asyncio.subprocess.PIPE,
            stderr=asyncio.subprocess.PIPE,
        )
        _, err_b = await asyncio.wait_for(proc.communicate(), timeout=8.0)
        if proc.returncode != 0:
            raise RuntimeError(
                err_b.decode("utf-8", errors="replace").strip()
                or f"systemctl --user {action} завершился с кодом {proc.returncode}"
            )
        await asyncio.sleep(0.5)
        return True

    def open_path_or_uri(self, target: str) -> None:
        tool = shutil.which("gio") or shutil.which("xdg-open")
        if not tool:
            return
        cmd = [tool, "open", target] if tool.endswith("gio") else [tool, target]
        subprocess.Popen(
            cmd,
            stdout=subprocess.DEVNULL,
            stderr=subprocess.DEVNULL,
        )
