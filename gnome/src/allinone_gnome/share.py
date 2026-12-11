"""Share / 'AirDrop' receiver (Module 3): share.url, share.text, share.file_ready -> ~/Downloads."""

from __future__ import annotations

import asyncio
import logging
import re
import shutil
import time
from collections import deque
from dataclasses import asdict, dataclass
from pathlib import Path
from typing import Any, Awaitable, Callable
from urllib.parse import urlsplit

from .clipboard import ClipboardSyncService
from .desktop_notify import DesktopNotifier, GnomeDesktopNotifier
from .router import RouteManager
from .tls_client import pinned_download_to_file
from .ws_client import SendEnvelopeFn, WsEnvelope

LOGGER = logging.getLogger(__name__)

TYPE_SHARE_URL = "share.url"
TYPE_SHARE_TEXT = "share.text"
TYPE_SHARE_FILE_READY = "share.file_ready"
TYPE_SHARE_ACK = "share.ack"

MAX_SHARE_HISTORY = 30
_SAFE_URL_SCHEMES = frozenset({"http", "https"})
_FORBIDDEN_NAME_CHARS = re.compile(r'[\x00-\x1f<>:"/\\|?*]+')


def default_downloads_dir() -> Path:
    return Path.home() / "Downloads" / "AllInOne"


def sanitize_filename(raw_name: str, fallback: str = "shared_file") -> str:
    """Strip path traversal, slashes, control chars, and leading dots."""
    base = raw_name.replace("\\", "/").split("/")[-1]
    cleaned = _FORBIDDEN_NAME_CHARS.sub("_", base).strip().lstrip(".")
    cleaned = cleaned.replace("..", "_")
    if not cleaned:
        return fallback
    return cleaned[:180]


def unique_destination_path(directory: Path, filename: str) -> Path:
    """Return a non-colliding file path inside `directory` (e.g. `photo (1).jpg`)."""
    safe = sanitize_filename(filename)
    candidate = directory / safe
    if not candidate.exists():
        return candidate
    stem = candidate.stem
    suffix = candidate.suffix
    for idx in range(1, 10000):
        numbered = directory / f"{stem} ({idx}){suffix}"
        if not numbered.exists():
            return numbered
    return directory / f"{stem}-{int(time.time())}{suffix}"


def is_safe_http_url(url: str) -> bool:
    try:
        parsed = urlsplit(url.strip())
    except Exception:
        return False
    return parsed.scheme.lower() in _SAFE_URL_SCHEMES and bool(parsed.netloc)


def format_bytes(size: int) -> str:
    if size < 1024:
        return f"{size} B"
    if size < 1024 * 1024:
        return f"{size / 1024:.1f} KB"
    if size < 1024 * 1024 * 1024:
        return f"{size / (1024 * 1024):.1f} MB"
    return f"{size / (1024 * 1024 * 1024):.2f} GB"


UrlOpenerFn = Callable[[str], Awaitable[bool]]


async def default_xdg_open(url: str) -> bool:
    opener = shutil.which("xdg-open") or shutil.which("gio")
    if not opener:
        return False
    cmd = [opener, "open", url] if opener.endswith("gio") else [opener, url]
    proc = await asyncio.create_subprocess_exec(
        *cmd,
        stdout=asyncio.subprocess.DEVNULL,
        stderr=asyncio.subprocess.DEVNULL,
    )
    # Don't block daemon waiting for browser to exit.
    asyncio.create_task(proc.wait())
    return True


@dataclass(frozen=True, slots=True)
class ReceivedShareItem:
    item_id: str
    kind: str  # "url" | "text" | "file"
    title: str
    detail: str
    timestamp_ms: int
    local_path: str | None = None
    size_bytes: int | None = None
    converted_from_heic: bool = False

    def to_dict(self) -> dict[str, Any]:
        return asdict(self)


class ShareReceiverService:
    """Processes incoming `share.url`, `share.text`, and `share.file_ready` envelopes."""

    def __init__(
        self,
        route_manager: RouteManager,
        clipboard_service: ClipboardSyncService,
        *,
        downloads_dir: Path | None = None,
        notifier: DesktopNotifier | None = None,
        url_opener: UrlOpenerFn | None = None,
        auto_open_urls: bool = True,
    ) -> None:
        self._route_manager = route_manager
        self._clipboard = clipboard_service
        self._downloads_dir = downloads_dir or default_downloads_dir()
        self._notifier = notifier or GnomeDesktopNotifier()
        self._url_opener = url_opener or default_xdg_open
        self._auto_open_urls = auto_open_urls
        self._history: deque[ReceivedShareItem] = deque(maxlen=MAX_SHARE_HISTORY)

    @property
    def handled_prefixes(self) -> tuple[str, ...]:
        return ("share.",)

    @property
    def downloads_dir(self) -> Path:
        return self._downloads_dir

    @property
    def history(self) -> list[ReceivedShareItem]:
        return list(self._history)

    async def on_message(
        self,
        envelope: WsEnvelope,
        send: SendEnvelopeFn,
    ) -> None:
        if envelope.type == TYPE_SHARE_URL:
            await self._handle_url(envelope, send)
        elif envelope.type == TYPE_SHARE_TEXT:
            await self._handle_text(envelope, send)
        elif envelope.type == TYPE_SHARE_FILE_READY:
            await self._handle_file_ready(envelope, send)

    async def _handle_url(self, envelope: WsEnvelope, send: SendEnvelopeFn) -> None:
        payload = envelope.payload
        item_id = str(payload.get("item_id") or envelope.id)
        url = str(payload.get("url") or "").strip()
        title = str(payload.get("title") or url).strip()
        action = str(payload.get("action") or "open").strip().lower()

        if not is_safe_http_url(url):
            LOGGER.warning("Ignoring unsafe or malformed share.url: %r", url)
            return

        if action == "copy" or not self._auto_open_urls:
            await self._clipboard.apply_external_text(url, peer=envelope.source)
            await self._notifier.notify(
                "Link copied from Galaxy S24",
                title if title != url else url,
                icon="insert-link-symbolic",
            )
            detail = "Copied to clipboard"
        else:
            opened = await self._url_opener(url)
            if not opened:
                await self._clipboard.apply_external_text(url, peer=envelope.source)
            await self._notifier.notify(
                "Opened link from Galaxy S24",
                title if title != url else url,
                icon="web-browser-symbolic",
            )
            detail = "Opened in browser" if opened else "Copied to clipboard"

        self._history.appendleft(
            ReceivedShareItem(
                item_id=item_id,
                kind="url",
                title=title,
                detail=f"{detail}: {url}",
                timestamp_ms=int(time.time() * 1000),
            )
        )
        await send(TYPE_SHARE_ACK, {"item_id": item_id})

    async def _handle_text(self, envelope: WsEnvelope, send: SendEnvelopeFn) -> None:
        payload = envelope.payload
        item_id = str(payload.get("item_id") or envelope.id)
        text = str(payload.get("text") or "")
        if not text:
            return
        title = str(payload.get("title") or "Shared text").strip()

        await self._clipboard.apply_external_text(text, peer=envelope.source)
        preview = text if len(text) <= 120 else text[:117] + "..."
        await self._notifier.notify(
            f"{title} (Galaxy S24)",
            preview,
            icon="edit-copy-symbolic",
        )
        self._history.appendleft(
            ReceivedShareItem(
                item_id=item_id,
                kind="text",
                title=title,
                detail=preview,
                timestamp_ms=int(time.time() * 1000),
            )
        )
        await send(TYPE_SHARE_ACK, {"item_id": item_id})

    async def _handle_file_ready(self, envelope: WsEnvelope, send: SendEnvelopeFn) -> None:
        payload = envelope.payload
        file_id = str(payload.get("file_id") or "").strip()
        if not file_id:
            return
        raw_name = str(payload.get("name") or f"file_{file_id}")
        download_path = str(payload.get("download_path") or f"/api/share/files/{file_id}")
        converted_from_heic = bool(payload.get("converted_from_heic", False))

        if not download_path.startswith("/api/share/files/"):
            LOGGER.warning("Ignoring unexpected share download_path: %r", download_path)
            return

        route = self._route_manager.active_route
        if route is None:
            route = await self._route_manager.select_best_route()
        if route is None:
            LOGGER.warning("Cannot download shared file %s: no active route", raw_name)
            return

        self._downloads_dir.mkdir(parents=True, exist_ok=True)
        dest_path = unique_destination_path(self._downloads_dir, raw_name)
        device = self._route_manager.device

        try:
            written = await pinned_download_to_file(
                route.candidate.host,
                route.candidate.port,
                download_path,
                dest_path,
                token=device.token,
                expected_sha256=device.cert_sha256,
                timeout=120.0,
            )
        except Exception as exc:
            LOGGER.error("Failed to download shared file %s: %s", raw_name, exc)
            await self._notifier.notify(
                "Share download failed",
                f"{dest_path.name}: {exc}",
                urgency="normal",
                icon="dialog-error-symbolic",
            )
            return

        heic_note = " (HEIC -> JPG)" if converted_from_heic else ""
        await self._notifier.notify(
            "File received from Galaxy S24",
            f"{dest_path.name} ({format_bytes(written)}){heic_note}\nSaved to {dest_path.parent}",
            icon="folder-download-symbolic",
        )
        self._history.appendleft(
            ReceivedShareItem(
                item_id=file_id,
                kind="file",
                title=dest_path.name,
                detail=f"{format_bytes(written)}{heic_note}",
                timestamp_ms=int(time.time() * 1000),
                local_path=str(dest_path),
                size_bytes=written,
                converted_from_heic=converted_from_heic,
            )
        )
        await send(TYPE_SHARE_ACK, {"file_id": file_id})
