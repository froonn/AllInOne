"""Background user daemon (`allinone-daemon`) managing routes, WebDAV proxy, and IPC."""

from __future__ import annotations

import asyncio
import logging
import os
import signal
from pathlib import Path
from typing import Any

from .discovery import LinuxRouteDiscoverer, RouteDiscoverer
from .ipc import DaemonIpcServer, default_socket_path
from .models import DEFAULT_PROXY_HOST, DEFAULT_PROXY_PORT, PairedDevice
from .mount import build_dav_uri, find_gvfs_mount_path
from .router import RouteManager
from .storage import DeviceRepository
from .tls_client import BridgeApiClient
from .webdav_proxy import WebDavLoopbackProxy

LOGGER = logging.getLogger(__name__)


class AllInOneDaemon:
    """Long-running companion daemon for Fedora / GNOME."""

    def __init__(
        self,
        *,
        repository: DeviceRepository | None = None,
        discoverer: RouteDiscoverer | None = None,
        socket_path: Path | None = None,
        refresh_interval_sec: float = 15.0,
    ) -> None:
        self._repository = repository or DeviceRepository()
        self._discoverer = discoverer or LinuxRouteDiscoverer()
        self._socket_path = socket_path or default_socket_path()
        self._refresh_interval = refresh_interval_sec

        self._device: PairedDevice | None = None
        self._route_manager: RouteManager | None = None
        self._proxy: WebDavLoopbackProxy | None = None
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
        await self._stop_proxy()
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

    async def _stop_proxy(self) -> None:
        if self._proxy is not None:
            await self._proxy.stop()
            self._proxy = None

    async def _reload_device_state(self) -> None:
        await self._stop_proxy()
        self._device = self._repository.load_device()
        if self._device is None:
            self._route_manager = None
            LOGGER.info("No paired device configured yet; waiting for `allinone pair`")
            return

        self._route_manager = RouteManager(
            self._device,
            repository=self._repository,
            discoverer=self._discoverer,
        )
        cfg = self._device.config
        self._proxy = WebDavLoopbackProxy(
            self._route_manager,
            host=cfg.proxy_host,
            port=cfg.proxy_port,
        )
        await self._proxy.start()
        # Trigger initial route selection asynchronously.
        self._wake_event.set()

    async def _monitor_loop(self) -> None:
        while not self._stop_event.is_set():
            if self._route_manager is not None:
                try:
                    await self._route_manager.select_best_route()
                except Exception as exc:
                    LOGGER.debug("Periodic route check failed: %s", exc)
            self._wake_event.clear()
            try:
                await asyncio.wait_for(
                    self._wake_event.wait(),
                    timeout=self._refresh_interval,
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

        raise ValueError(f"Unknown RPC method: {method}")

    async def _build_status_response(self, *, refresh: bool = False) -> dict[str, Any]:
        if self._device is None or self._route_manager is None:
            return {
                "daemon_running": True,
                "pid": os.getpid(),
                "paired": False,
                "proxy_running": False,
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
            "gvfs_mounted": gvfs_path is not None,
            "gvfs_path": str(gvfs_path) if gvfs_path else None,
            "route": route.to_dict() if route else None,
            "device_status": device_status,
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
