"""Local Unix-socket JSON-RPC IPC between `allinone-daemon` and CLI/GUI/udev."""

from __future__ import annotations

import asyncio
import json
import logging
import os
from pathlib import Path
from typing import Any, Awaitable, Callable

from .storage import default_runtime_dir

LOGGER = logging.getLogger(__name__)

RpcHandler = Callable[[str, dict[str, Any]], Awaitable[dict[str, Any]]]


def default_socket_path() -> Path:
    return default_runtime_dir() / "daemon.sock"


class DaemonIpcServer:
    """Newline-delimited JSON-RPC server over a user-private Unix domain socket."""

    def __init__(self, handler: RpcHandler, socket_path: Path | None = None) -> None:
        self._handler = handler
        self._socket_path = socket_path or default_socket_path()
        self._server: asyncio.AbstractServer | None = None

    @property
    def socket_path(self) -> Path:
        return self._socket_path

    async def start(self) -> None:
        self._socket_path.parent.mkdir(parents=True, exist_ok=True)
        os.chmod(self._socket_path.parent, 0o700)
        if self._socket_path.exists():
            self._socket_path.unlink()
        self._server = await asyncio.start_unix_server(
            self._handle_client,
            path=str(self._socket_path),
        )
        os.chmod(self._socket_path, 0o600)
        LOGGER.info("Daemon IPC listening on %s", self._socket_path)

    async def stop(self) -> None:
        if self._server is not None:
            self._server.close()
            await self._server.wait_closed()
            self._server = None
        self._socket_path.unlink(missing_ok=True)

    async def _handle_client(
        self,
        reader: asyncio.StreamReader,
        writer: asyncio.StreamWriter,
    ) -> None:
        try:
            raw = await asyncio.wait_for(reader.readline(), timeout=15.0)
            if not raw:
                return
            req = json.loads(raw.decode("utf-8"))
            method = str(req.get("method") or "")
            params = req.get("params") or {}
            if not isinstance(params, dict):
                params = {}
            try:
                result = await self._handler(method, params)
                response: dict[str, Any] = {"ok": True, "result": result}
            except Exception as exc:
                LOGGER.debug("IPC handler error for %s: %s", method, exc)
                response = {"ok": False, "error": f"{type(exc).__name__}: {exc}"}
            writer.write((json.dumps(response) + "\n").encode("utf-8"))
            await writer.drain()
        except Exception as exc:
            LOGGER.debug("IPC client error: %s", exc)
        finally:
            writer.close()
            try:
                await writer.wait_closed()
            except Exception:
                pass


class DaemonIpcClient:
    """Async client to query or trigger the running `allinone-daemon`."""

    def __init__(self, socket_path: Path | None = None) -> None:
        self._socket_path = socket_path or default_socket_path()

    @property
    def socket_path(self) -> Path:
        return self._socket_path

    async def call(
        self,
        method: str,
        params: dict[str, Any] | None = None,
        *,
        timeout: float = 5.0,
    ) -> dict[str, Any]:
        reader, writer = await asyncio.wait_for(
            asyncio.open_unix_connection(str(self._socket_path)),
            timeout=timeout,
        )
        try:
            payload = {"method": method, "params": params or {}}
            writer.write((json.dumps(payload) + "\n").encode("utf-8"))
            await asyncio.wait_for(writer.drain(), timeout=timeout)
            raw = await asyncio.wait_for(reader.readline(), timeout=timeout)
            if not raw:
                raise EOFError("Daemon closed IPC connection without response")
            resp = json.loads(raw.decode("utf-8"))
            if not resp.get("ok"):
                raise RuntimeError(str(resp.get("error") or "Unknown daemon error"))
            return dict(resp.get("result") or {})
        finally:
            writer.close()
            try:
                await writer.wait_closed()
            except Exception:
                pass

    async def is_running(self) -> bool:
        if not self._socket_path.exists():
            return False
        try:
            res = await self.call("ping", timeout=1.0)
            return bool(res.get("ok"))
        except Exception:
            return False
