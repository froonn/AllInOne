"""Background user daemon (`allinone-daemon`) managing routes, WebDAV proxy, WSS, and IPC."""

from __future__ import annotations

import asyncio
import logging
import os
import signal
from pathlib import Path
from typing import Any

from .clipboard import ClipboardSyncService, SystemClipboardAdapter
from .desktop_notify import DesktopNotifier, GnomeDesktopNotifier
from .discovery import LinuxRouteDiscoverer, RouteDiscoverer
from .ipc import DaemonIpcServer, default_socket_path
from .media_mpris import MediaController
from .models import DEFAULT_PROXY_HOST, DEFAULT_PROXY_PORT, PairedDevice, PairingPayload
from .mount import (
    build_dav_uri,
    find_gvfs_mount_path,
    mount_gvfs,
    mount_rclone,
    umount_gvfs,
    umount_rclone,
)
from .notifications_dnd import DndAdapter, NotificationsDndService
from .remote import (
    GnomeRemoteController,
    RemoteCommandService,
    RemoteSystemController,
    WaylandPortalKeyboard,
    trigger_phone_ring,
)
from .router import RouteManager
from .share import ShareReceiverService, UrlOpenerFn, default_downloads_dir
from .storage import DeviceRepository
from .telemetry import StatusPowerService, TelemetryBackend
from .tls_client import BridgeApiClient
from .webdav_proxy import WebDavLoopbackProxy
from .ws_client import BridgeWsClient, SendEnvelopeFn

LOGGER = logging.getLogger(__name__)


class AllInOneDaemon:
    """Long-running companion daemon for Fedora / GNOME."""

    def __init__(
        self,
        *,
        repository: DeviceRepository | None = None,
        discoverer: RouteDiscoverer | None = None,
        clipboard_adapter: SystemClipboardAdapter | None = None,
        notifier: DesktopNotifier | None = None,
        media_controller: MediaController | None = None,
        dnd_adapter: DndAdapter | None = None,
        remote_controller: RemoteSystemController | None = None,
        telemetry_backend: TelemetryBackend | None = None,
        url_opener: UrlOpenerFn | None = None,
        downloads_dir: Path | None = None,
        socket_path: Path | None = None,
        refresh_interval_sec: float = 15.0,
        telemetry_interval_sec: float = 30.0,
        enable_ws: bool = True,
    ) -> None:
        self._repository = repository or DeviceRepository()
        self._discoverer = discoverer or LinuxRouteDiscoverer()
        self._clipboard_adapter = clipboard_adapter
        self._notifier = notifier or GnomeDesktopNotifier()
        self._media_controller = media_controller
        self._dnd_adapter = dnd_adapter
        self._remote_controller = remote_controller
        self._telemetry_backend = telemetry_backend
        self._url_opener = url_opener
        self._downloads_dir_override = downloads_dir
        self._downloads_dir = downloads_dir or default_downloads_dir()
        self._socket_path = socket_path or default_socket_path()
        self._refresh_interval = refresh_interval_sec
        self._telemetry_interval = telemetry_interval_sec
        self._enable_ws = enable_ws

        self._device: PairedDevice | None = None
        self._route_manager: RouteManager | None = None
        self._proxy: WebDavLoopbackProxy | None = None
        self._ws_client: BridgeWsClient | None = None
        self._clipboard_service: ClipboardSyncService | None = None
        self._share_service: ShareReceiverService | None = None
        self._notifications_service: NotificationsDndService | None = None
        self._remote_service: RemoteCommandService | None = None
        self._status_power_service: StatusPowerService | None = None
        self._ipc = DaemonIpcServer(self._handle_rpc, socket_path=self._socket_path)

        self._wake_event = asyncio.Event()
        self._stop_event = asyncio.Event()
        self._monitor_task: asyncio.Task[None] | None = None

    @property
    def proxy(self) -> WebDavLoopbackProxy | None:
        return self._proxy

    @property
    def route_manager(self) -> RouteManager | None:
        return self._route_manager

    @property
    def ws_client(self) -> BridgeWsClient | None:
        return self._ws_client

    @property
    def clipboard_service(self) -> ClipboardSyncService | None:
        return self._clipboard_service

    @property
    def share_service(self) -> ShareReceiverService | None:
        return self._share_service

    @property
    def notifications_service(self) -> NotificationsDndService | None:
        return self._notifications_service

    @property
    def remote_service(self) -> RemoteCommandService | None:
        return self._remote_service

    @property
    def status_power_service(self) -> StatusPowerService | None:
        return self._status_power_service

    async def start(self) -> None:
        await self._ipc.start()
        await self._reload_device_state()
        self._monitor_task = asyncio.create_task(self._monitor_loop())

    async def stop(self) -> None:
        self._stop_event.set()
        self._wake_event.set()
        if self._monitor_task is not None:
            self._monitor_task.cancel()
            try:
                await self._monitor_task
            except asyncio.CancelledError:
                pass
            self._monitor_task = None
        await self._stop_device_services()
        await self._ipc.stop()

    async def run_forever(self) -> None:
        loop = asyncio.get_running_loop()
        for sig in (signal.SIGINT, signal.SIGTERM):
            try:
                loop.add_signal_handler(sig, self._stop_event.set)
            except NotImplementedError:
                pass
        try:
            loop.add_signal_handler(signal.SIGUSR1, self._wake_event.set)
        except (NotImplementedError, AttributeError):
            pass

        await self.start()
        try:
            await self._stop_event.wait()
        finally:
            await self.stop()

    async def _stop_device_services(self) -> None:
        if self._status_power_service is not None:
            await self._status_power_service.stop_publisher()
            self._status_power_service = None
        if self._notifications_service is not None:
            await self._notifications_service.stop_watcher()
            self._notifications_service = None
        if self._clipboard_service is not None:
            await self._clipboard_service.stop_watcher()
            self._clipboard_service = None
        if self._ws_client is not None:
            await self._ws_client.stop()
            self._ws_client = None
        self._share_service = None
        self._remote_service = None
        if self._proxy is not None:
            await self._proxy.stop()
            self._proxy = None

    async def _reload_device_state(self) -> None:
        await self._stop_device_services()
        self._device = self._repository.load_device()
        if self._device is None:
            self._route_manager = None
            if self._repository.load_config() is not None:
                LOGGER.warning(
                    "Paired config found, but credentials are not yet readable from Keyring "
                    "(likely locked at boot); will retry automatically"
                )
            else:
                LOGGER.info("No paired device configured yet; waiting for `allinone pair`")
            return

        ws_holder: list[BridgeWsClient] = []

        def _on_route_changed(new_route):
            if ws_holder:
                ws_holder[0].notify_route_changed(new_route)

        self._route_manager = RouteManager(
            self._device,
            repository=self._repository,
            discoverer=self._discoverer,
            on_route_changed=_on_route_changed,
        )
        cfg = self._device.config
        settings = cfg.settings
        self._downloads_dir = (
            self._downloads_dir_override
            if self._downloads_dir_override is not None
            else Path(settings.downloads_dir).expanduser()
        )
        self._proxy = WebDavLoopbackProxy(
            self._route_manager,
            host=cfg.proxy_host,
            port=cfg.proxy_port,
        )
        await self._proxy.start()

        self._clipboard_service = ClipboardSyncService(
            clipboard=self._clipboard_adapter,
            notifier=self._notifier,
            auto_apply_incoming=settings.clipboard_auto_apply,
            auto_push_outgoing=settings.clipboard_auto_push,
        )
        self._share_service = ShareReceiverService(
            self._route_manager,
            self._clipboard_service,
            downloads_dir=self._downloads_dir,
            notifier=self._notifier,
            url_opener=self._url_opener,
            auto_open_urls=settings.share_auto_open_urls,
        )
        self._notifications_service = NotificationsDndService(
            self._clipboard_service,
            notifier=self._notifier,
            media_controller=self._media_controller,
            dnd_adapter=self._dnd_adapter,
            sync_dnd=settings.dnd_sync_enabled,
            pause_media_on_call=settings.call_pause_media,
        )
        remote_ctrl = self._remote_controller
        if remote_ctrl is None:
            def _save_restore_token(token: str | None) -> None:
                self._repository.update_remote_restore_token(token)
                if self._device is not None:
                    self._device.config.remote_restore_token = token

            portal_kb = WaylandPortalKeyboard(
                restore_token=cfg.remote_restore_token,
                on_restore_token=_save_restore_token,
            )
            remote_ctrl = GnomeRemoteController(
                media=self._media_controller,
                portal_keyboard=portal_kb,
            )
        self._remote_service = RemoteCommandService(controller=remote_ctrl)
        self._status_power_service = StatusPowerService(
            backend=self._telemetry_backend,
            interval_sec=self._telemetry_interval,
            background_commands=True,
        )

        if self._enable_ws:
            status_svc = self._status_power_service
            telemetry_enabled = settings.telemetry_enabled

            async def _on_ws_connected(send: SendEnvelopeFn) -> None:
                if telemetry_enabled:
                    await status_svc.push_telemetry(send)

            self._ws_client = BridgeWsClient(
                self._route_manager,
                handlers=[
                    self._clipboard_service,
                    self._share_service,
                    self._notifications_service,
                    self._remote_service,
                    self._status_power_service,
                ],
                on_connected=_on_ws_connected,
            )
            ws_holder.append(self._ws_client)
            await self._ws_client.start()
            await self._clipboard_service.start_watcher(self._ws_client.send)
            await self._notifications_service.start_watcher(self._ws_client.send)
            if telemetry_enabled:
                await self._status_power_service.start_publisher(self._ws_client.send)

        # Trigger initial route selection asynchronously.
        self._wake_event.set()

    async def _monitor_loop(self) -> None:
        while not self._stop_event.is_set():
            wait_timeout = self._refresh_interval
            if self._route_manager is not None:
                try:
                    await self._route_manager.select_best_route()
                except Exception as exc:
                    LOGGER.debug("Periodic route check failed: %s", exc)
            elif self._device is None and self._repository.load_config() is not None:
                # Config exists but Keyring was locked during early startup — retry loading secrets.
                if self._repository.load_device() is not None:
                    LOGGER.info("Keyring unlocked; loading paired device automatically")
                    await self._reload_device_state()
                else:
                    wait_timeout = min(self._refresh_interval, 3.0)
            self._wake_event.clear()
            try:
                await asyncio.wait_for(
                    self._wake_event.wait(),
                    timeout=wait_timeout,
                )
            except asyncio.TimeoutError:
                pass

    async def _handle_rpc(self, method: str, params: dict[str, Any]) -> dict[str, Any]:
        if method == "ping":
            return {"ok": True, "pid": os.getpid()}

        if method == "reload":
            await self._reload_device_state()
            route = (
                await self._route_manager.select_best_route()
                if self._route_manager is not None
                else None
            )
            return {
                "paired": self._device is not None,
                "route": route.to_dict() if route else None,
            }

        if method == "refresh_route":
            if self._route_manager is None:
                return {"paired": False, "route": None}
            route = await self._route_manager.select_best_route()
            return {"paired": True, "route": route.to_dict() if route else None}

        if method == "routes":
            if self._route_manager is None:
                return {"paired": False, "routes": [], "active": None}
            probes = await self._route_manager.diagnose_all()
            active = self._route_manager.active_route
            return {
                "paired": True,
                "active": active.to_dict() if active else None,
                "routes": [p.to_dict() for p in probes],
            }

        if method == "status":
            return await self._build_status_response(refresh=bool(params.get("refresh")))

        if method == "clip_push":
            if self._clipboard_service is None or self._ws_client is None:
                raise RuntimeError("Bridge WebSocket is not active")
            text = str(params.get("text") or "")
            sensitive = bool(params.get("sensitive", False))
            sent = await self._clipboard_service.push_text(
                text, self._ws_client.send, sensitive=sensitive
            )
            return {"sent": sent}

        if method == "clip_pull":
            if self._clipboard_service is None or self._ws_client is None:
                raise RuntimeError("Bridge WebSocket is not active")
            sent = await self._clipboard_service.request_remote_clipboard(
                self._ws_client.send
            )
            return {"requested": sent}

        if method == "clip_history":
            items = (
                [item.to_dict() for item in self._clipboard_service.history]
                if self._clipboard_service is not None
                else []
            )
            return {"items": items}

        if method == "share_history":
            items = (
                [item.to_dict() for item in self._share_service.history]
                if self._share_service is not None
                else []
            )
            return {
                "downloads_dir": str(self._downloads_dir),
                "items": items,
            }

        if method == "ring":
            if self._route_manager is None:
                raise RuntimeError("No paired device configured")
            stop = bool(params.get("stop", False))
            duration = int(params.get("duration_sec", 30))
            send_fn = self._ws_client.send if self._ws_client is not None else None
            return await trigger_phone_ring(
                self._route_manager,
                stop=stop,
                duration_sec=duration,
                send_ws=send_fn,
            )

        if method == "telemetry":
            if self._status_power_service is None:
                svc = StatusPowerService(backend=self._telemetry_backend)
                snap = await svc.collect_snapshot()
                return snap.to_dict()
            snap = await self._status_power_service.collect_snapshot()
            if params.get("push") and self._ws_client is not None:
                await self._ws_client.send("status.telemetry", snap.to_payload())
            return snap.to_dict()

        if method == "events":
            items = (
                [ev.to_dict() for ev in self._notifications_service.events]
                if self._notifications_service is not None
                else []
            )
            return {"items": items}

        if method == "dashboard":
            status = await self._build_status_response(refresh=bool(params.get("refresh")))
            clip_items = (
                [item.to_dict() for item in self._clipboard_service.history]
                if self._clipboard_service is not None
                else []
            )
            share_items = (
                [item.to_dict() for item in self._share_service.history]
                if self._share_service is not None
                else []
            )
            event_items = (
                [ev.to_dict() for ev in self._notifications_service.events]
                if self._notifications_service is not None
                else []
            )
            settings = (
                self._device.config.settings.to_dict()
                if self._device is not None
                else None
            )
            has_restore_token = bool(
                self._device is not None and self._device.config.remote_restore_token
            )
            return {
                "status": status,
                "clipboard_history": clip_items,
                "share_history": share_items,
                "events": event_items,
                "settings": settings,
                "has_remote_restore_token": has_restore_token,
            }

        if method == "update_settings":
            updates = params.get("settings")
            if not isinstance(updates, dict):
                raise ValueError("settings must be a JSON object")
            updated = self._repository.update_settings(updates)
            if updated is None:
                raise RuntimeError("No paired device configured")
            await self._reload_device_state()
            return {"settings": updated.to_dict()}

        if method == "clear_remote_token":
            self._repository.update_remote_restore_token(None)
            await self._reload_device_state()
            return {"cleared": True}

        if method == "pair":
            raw_json = str(params.get("json") or "")
            payload = PairingPayload.from_json(raw_json)
            saved = self._repository.save_pairing(payload)
            await self._reload_device_state()
            route = (
                await self._route_manager.select_best_route()
                if self._route_manager is not None
                else None
            )
            return {
                "paired": True,
                "device_name": saved.device_name,
                "route": route.to_dict() if route else None,
            }

        if method == "unpair":
            self._repository.clear()
            await self._reload_device_state()
            return {"paired": False}

        if method == "mount":
            if self._device is None or self._route_manager is None:
                raise RuntimeError("No paired device configured")
            route = await self._route_manager.select_best_route()
            if route is None:
                raise RuntimeError("Phone is unreachable on USB, Wi-Fi/Hotspot, and WireGuard")
            cfg = self._device.config
            proxy_host = self._proxy.host if self._proxy else cfg.proxy_host
            proxy_port = self._proxy.port if self._proxy else cfg.proxy_port
            if params.get("rclone"):
                res = await mount_rclone(proxy_host, proxy_port, Path(cfg.symlink_path))
            else:
                symlink = None if params.get("no_symlink") else cfg.symlink_path
                res = await mount_gvfs(
                    proxy_host,
                    proxy_port,
                    symlink_path=symlink,
                    open_files=bool(params.get("open", False)),
                )
            return {
                "ok": res.ok,
                "dav_uri": res.dav_uri,
                "mount_path": str(res.mount_path) if res.mount_path else None,
                "symlink_path": str(res.symlink_path) if res.symlink_path else None,
                "message": res.message,
            }

        if method == "umount":
            cfg = self._device.config if self._device is not None else self._repository.load_config()
            host = cfg.proxy_host if cfg else DEFAULT_PROXY_HOST
            port = cfg.proxy_port if cfg else DEFAULT_PROXY_PORT
            symlink = cfg.symlink_path if cfg else "~/GalaxyS24"
            if params.get("rclone"):
                res = await umount_rclone(Path(symlink))
            else:
                res = await umount_gvfs(host, port, symlink_path=symlink)
            return {"ok": res.ok, "message": res.message}

        raise ValueError(f"Unknown RPC method: {method}")

    async def _build_status_response(self, *, refresh: bool = False) -> dict[str, Any]:
        if self._device is None and self._repository.load_config() is not None:
            await self._reload_device_state()
        if self._device is None or self._route_manager is None:
            return {
                "daemon_running": True,
                "pid": os.getpid(),
                "paired": False,
                "proxy_running": False,
                "ws_connected": False,
            }

        route = self._route_manager.active_route
        if refresh or route is None:
            route = await self._route_manager.select_best_route()

        device_status: dict[str, Any] | None = None
        if route is not None:
            try:
                api = BridgeApiClient(self._device)
                st = await api.status(route.candidate.host, route.candidate.port, timeout=1.5)
                device_status = st.to_dict()
            except Exception as exc:
                LOGGER.debug("Failed to fetch /api/status from active route: %s", exc)

        proxy_host = self._proxy.host if self._proxy else DEFAULT_PROXY_HOST
        proxy_port = self._proxy.port if self._proxy else DEFAULT_PROXY_PORT
        gvfs_path = find_gvfs_mount_path(proxy_host, proxy_port)

        laptop_telemetry = (
            self._status_power_service.last_snapshot.to_dict()
            if (self._status_power_service and self._status_power_service.last_snapshot)
            else None
        )

        return {
            "daemon_running": True,
            "pid": os.getpid(),
            "paired": True,
            "device_name": self._device.device_name,
            "cert_sha256_prefix": self._device.fingerprint_prefix,
            "wg_ip": self._device.config.wg_ip,
            "proxy_running": bool(self._proxy and self._proxy.is_running),
            "proxy_host": proxy_host,
            "proxy_port": proxy_port,
            "dav_uri": build_dav_uri(proxy_host, proxy_port),
            "ws_connected": bool(self._ws_client and self._ws_client.is_connected),
            "downloads_dir": str(self._downloads_dir),
            "gvfs_mounted": gvfs_path is not None,
            "gvfs_path": str(gvfs_path) if gvfs_path else None,
            "route": route.to_dict() if route else None,
            "device_status": device_status,
            "laptop_telemetry": laptop_telemetry,
        }


def main() -> None:
    logging.basicConfig(
        level=logging.INFO,
        format="%(asctime)s [%(levelname)s] %(name)s: %(message)s",
    )
    daemon = AllInOneDaemon()
    asyncio.run(daemon.run_forever())


if __name__ == "__main__":
    main()
