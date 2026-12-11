"""TOFU-pinned WSS `/ws` client and WsEnvelope message router."""

from __future__ import annotations

import asyncio
import json
import logging
import socket
import time
import uuid
from dataclasses import dataclass
from typing import Any, Awaitable, Callable, Protocol

from websockets.asyncio.client import ClientConnection, connect
from websockets.datastructures import HeadersLike

from .models import BRIDGE_PROTOCOL_VERSION, ActiveRoute
from .router import RouteManager
from .tls_client import (
    CertificatePinningError,
    create_tofu_ssl_context,
    verify_pinned_ssl_object,
)

LOGGER = logging.getLogger(__name__)

SendEnvelopeFn = Callable[[str, dict[str, Any]], Awaitable[bool]]


@dataclass(frozen=True, slots=True)
class WsEnvelope:
    """Protocol v1 WebSocket envelope shared between Android and desktop clients."""

    v: int
    id: str
    type: str
    source: str
    ts: int
    payload: dict[str, Any]

    @classmethod
    def create(
        cls,
        msg_type: str,
        payload: dict[str, Any] | None = None,
        *,
        source: str = "fedora",
    ) -> WsEnvelope:
        return cls(
            v=BRIDGE_PROTOCOL_VERSION,
            id=str(uuid.uuid4()),
            type=msg_type,
            source=source,
            ts=int(time.time() * 1000),
            payload=dict(payload or {}),
        )

    def to_json(self) -> str:
        return json.dumps(
            {
                "v": self.v,
                "id": self.id,
                "type": self.type,
                "source": self.source,
                "ts": self.ts,
                "payload": self.payload,
            },
            ensure_ascii=False,
        )

    @classmethod
    def from_json(cls, raw: str) -> WsEnvelope:
        data = json.loads(raw)
        if not isinstance(data, dict):
            raise ValueError("WsEnvelope must be a JSON object")
        payload = data.get("payload")
        if not isinstance(payload, dict):
            payload = {}
        return cls(
            v=int(data.get("v", BRIDGE_PROTOCOL_VERSION)),
            id=str(data.get("id") or ""),
            type=str(data.get("type") or ""),
            source=str(data.get("source") or "s24"),
            ts=int(data.get("ts", 0)),
            payload=payload,
        )


class WsMessageHandler(Protocol):
    """Feature handler registered on BridgeWsClient by envelope prefix."""

    @property
    def handled_prefixes(self) -> tuple[str, ...]: ...

    async def on_message(
        self,
        envelope: WsEnvelope,
        send: SendEnvelopeFn,
    ) -> None: ...


def _make_pinned_connection_factory(expected_sha256: str) -> type[ClientConnection]:
    """Return a ClientConnection subclass that verifies SHA-256 BEFORE sending Upgrade."""

    class _PinnedClientConnection(ClientConnection):
        async def handshake(
            self,
            additional_headers: HeadersLike | None = None,
            user_agent_header: str | None = None,
        ) -> None:
            ssl_obj = self.transport.get_extra_info("ssl_object")
            try:
                verify_pinned_ssl_object(ssl_obj, expected_sha256)
            except CertificatePinningError:
                self.transport.abort()
                raise
            await super().handshake(
                additional_headers=additional_headers,
                user_agent_header=user_agent_header,
            )

    return _PinnedClientConnection


class BridgeWsClient:
    """Maintains a resilient, TOFU-pinned WSS `/ws` session with the Android bridge."""

    def __init__(
        self,
        route_manager: RouteManager,
        handlers: list[WsMessageHandler] | None = None,
        *,
        peer_id: str | None = None,
        peer_name: str | None = None,
        keepalive_interval_sec: float = 30.0,
        reconnect_delays: tuple[float, ...] = (1.0, 2.0, 5.0, 10.0),
        on_connected: Callable[[SendEnvelopeFn], Awaitable[None]] | None = None,
    ) -> None:
        hostname = socket.gethostname() or "fedora"
        self._route_manager = route_manager
        self._handlers: list[WsMessageHandler] = list(handlers or [])
        self._peer_id = peer_id or f"{hostname}-fedora"
        self._peer_name = peer_name or f"{hostname} (GNOME)"
        self._keepalive_interval = keepalive_interval_sec
        self._reconnect_delays = reconnect_delays
        self._on_connected = on_connected

        self._ws: ClientConnection | None = None
        self._connected_route_key: tuple[str, str, int] | None = None
        self._server_device: str | None = None
        self._last_pong_ts: float | None = None

        self._stop_event = asyncio.Event()
        self._reconnect_event = asyncio.Event()
        self._task: asyncio.Task[None] | None = None
        self._send_lock = asyncio.Lock()

    @property
    def is_connected(self) -> bool:
        return self._ws is not None

    @property
    def peer_id(self) -> str:
        return self._peer_id

    @property
    def peer_name(self) -> str:
        return self._peer_name

    @property
    def server_device(self) -> str | None:
        return self._server_device

    def add_handler(self, handler: WsMessageHandler) -> None:
        self._handlers.append(handler)

    async def start(self) -> None:
        if self._task is not None:
            return
        self._stop_event.clear()
        self._task = asyncio.create_task(self._run_loop())

    async def stop(self) -> None:
        self._stop_event.set()
        self._reconnect_event.set()
        ws = self._ws
        if ws is not None:
            try:
                await ws.close()
            except Exception:
                pass
        if self._task is not None:
            self._task.cancel()
            try:
                await self._task
            except asyncio.CancelledError:
                pass
            self._task = None
        self._ws = None
        self._connected_route_key = None

    def notify_route_changed(self, route: ActiveRoute | None) -> None:
        """Called by RouteManager when active transport switches (e.g., Wi-Fi -> USB)."""
        new_key = (
            (route.candidate.kind.value, route.candidate.host, route.candidate.port)
            if route
            else None
        )
        if new_key != self._connected_route_key:
            self._reconnect_event.set()
            ws = self._ws
            if ws is not None:
                asyncio.create_task(self._close_quietly(ws))

    async def _close_quietly(self, ws: ClientConnection) -> None:
        try:
            await ws.close()
        except Exception:
            pass

    async def send(
        self,
        msg_type: str,
        payload: dict[str, Any] | None = None,
        *,
        source: str = "fedora",
    ) -> bool:
        ws = self._ws
        if ws is None:
            return False
        envelope = WsEnvelope.create(msg_type, payload, source=source)
        async with self._send_lock:
            if self._ws is not ws:
                return False
            try:
                await ws.send(envelope.to_json())
                return True
            except Exception as exc:
                LOGGER.debug("WSS send(%s) failed: %s", msg_type, exc)
                return False

    async def _run_loop(self) -> None:
        attempt = 0
        while not self._stop_event.is_set():
            self._reconnect_event.clear()
            route = self._route_manager.active_route
            if route is None:
                route = await self._route_manager.select_best_route()
            if route is None:
                await self._sleep_or_wake(
                    self._reconnect_delays[min(attempt, len(self._reconnect_delays) - 1)]
                )
                attempt += 1
                continue

            try:
                await self._connect_and_serve(route)
                attempt = 0
            except CertificatePinningError as exc:
                LOGGER.error("WSS rejected due to TLS certificate pinning error: %s", exc)
                await self._sleep_or_wake(self._reconnect_delays[-1])
            except asyncio.CancelledError:
                raise
            except Exception as exc:
                LOGGER.debug(
                    "WSS session on %s ended (%s); will reconnect",
                    route.candidate.authority,
                    exc,
                )
                delay = self._reconnect_delays[min(attempt, len(self._reconnect_delays) - 1)]
                attempt += 1
                await self._sleep_or_wake(delay)

    async def _sleep_or_wake(self, seconds: float) -> None:
        if self._stop_event.is_set() or self._reconnect_event.is_set():
            return
        done, pending = await asyncio.wait(
            [
                asyncio.create_task(self._stop_event.wait()),
                asyncio.create_task(self._reconnect_event.wait()),
            ],
            timeout=seconds,
            return_when=asyncio.FIRST_COMPLETED,
        )
        for task in pending:
            task.cancel()
        for task in done:
            try:
                task.result()
            except Exception:
                pass

    async def _connect_and_serve(self, route: ActiveRoute) -> None:
        device = self._route_manager.device
        host = route.candidate.host
        port = route.candidate.port
        host_fmt = f"[{host}]" if ":" in host and not host.startswith("[") else host
        uri = f"wss://{host_fmt}:{port}/ws"

        headers = {
            "Authorization": f"Bearer {device.token}",
            "X-AllInOne-Peer-Id": self._peer_id,
            "X-AllInOne-Peer-Name": self._peer_name,
            "X-AllInOne-Platform": "linux",
        }

        conn_factory = _make_pinned_connection_factory(device.cert_sha256)
        ssl_ctx = create_tofu_ssl_context()

        async with connect(
            uri,
            ssl=ssl_ctx,
            server_hostname="allinone.local",
            additional_headers=headers,
            create_connection=conn_factory,
            open_timeout=5.0,
            ping_interval=None,  # App-level system.ping/pong handles keepalive
            max_size=16 * 1024 * 1024,
        ) as ws:
            self._ws = ws
            self._connected_route_key = (route.candidate.kind.value, host, port)
            LOGGER.info(
                "WSS /ws connected via %s (%s)",
                route.candidate.kind.label,
                route.candidate.authority,
            )

            if self._on_connected is not None:
                try:
                    await self._on_connected(self.send)
                except Exception as exc:
                    LOGGER.debug("on_connected hook failed: %s", exc)

            keepalive_task = asyncio.create_task(self._keepalive_loop(ws))
            try:
                async for raw_msg in ws:
                    if not isinstance(raw_msg, str):
                        continue
                    try:
                        envelope = WsEnvelope.from_json(raw_msg)
                    except Exception as exc:
                        LOGGER.debug("Ignoring malformed WS message: %s", exc)
                        continue
                    await self._dispatch(envelope)
            finally:
                keepalive_task.cancel()
                try:
                    await keepalive_task
                except asyncio.CancelledError:
                    pass
                self._ws = None
                self._connected_route_key = None

    async def _keepalive_loop(self, ws: ClientConnection) -> None:
        while not self._stop_event.is_set() and self._ws is ws:
            await asyncio.sleep(self._keepalive_interval)
            if self._ws is not ws:
                return
            ok = await self.send("system.ping", {})
            if not ok:
                return

    async def _dispatch(self, envelope: WsEnvelope) -> None:
        if envelope.type == "system.hello":
            self._server_device = str(
                envelope.payload.get("device") or self._route_manager.device.device_name
            )
            LOGGER.info("WSS hello from %s", self._server_device)
            return
        if envelope.type == "system.pong":
            self._last_pong_ts = time.monotonic()
            return
        if envelope.type == "system.ping":
            await self.send("system.pong", {"reply_to": envelope.id})
            return

        for handler in self._handlers:
            if any(envelope.type.startswith(prefix) for prefix in handler.handled_prefixes):
                try:
                    await handler.on_message(envelope, self.send)
                except Exception as exc:
                    LOGGER.warning(
                        "WS handler %s failed on %s: %s",
                        type(handler).__name__,
                        envelope.type,
                        exc,
                    )
