"""Core domain models for the AllInOne Fedora/GNOME companion."""

from __future__ import annotations

from dataclasses import asdict, dataclass, field
from enum import StrEnum
from typing import Any
import json
import re


BRIDGE_PROTOCOL_VERSION = 1
DEFAULT_REMOTE_PORT = 8443
DEFAULT_PROXY_HOST = "127.0.0.1"
DEFAULT_PROXY_PORT = 18080
DEFAULT_ADB_LOCAL_PORT = 18443

_SHA256_RE = re.compile(r"^[0-9a-f]{64}$")


class RouteKind(StrEnum):
    """Transport classification matching Android's BridgeTransport."""

    USB = "usb"
    LOCAL_WIFI = "local_wifi"
    WIREGUARD = "wireguard"
    NONE = "none"

    @property
    def label(self) -> str:
        return {
            RouteKind.USB: "USB (ADB)",
            RouteKind.LOCAL_WIFI: "Wi-Fi / Hotspot",
            RouteKind.WIREGUARD: "WireGuard",
            RouteKind.NONE: "Disconnected",
        }[self]


def normalize_fingerprint(value: str) -> str:
    """Normalize a SHA-256 hex fingerprint (strip colons/spaces, lowercase)."""
    cleaned = re.sub(r"[\s:-]+", "", value.strip()).lower()
    if not _SHA256_RE.match(cleaned):
        raise ValueError(
            f"Invalid cert_sha256 fingerprint: expected 64 hex chars, got {len(cleaned)} chars"
        )
    return cleaned


@dataclass(frozen=True, slots=True)
class PairingPayload:
    """Parsed QR/JSON pairing payload emitted by Android BridgeScreen."""

    device: str
    port: int
    wg_ip: str | None
    local_ips: tuple[str, ...]
    token: str
    cert_sha256: str
    v: int = BRIDGE_PROTOCOL_VERSION

    @classmethod
    def from_json(cls, raw: str | dict[str, Any]) -> PairingPayload:
        data = json.loads(raw) if isinstance(raw, str) else raw
        if not isinstance(data, dict):
            raise ValueError("Pairing payload must be a JSON object")

        version = int(data.get("v", BRIDGE_PROTOCOL_VERSION))
        if version != BRIDGE_PROTOCOL_VERSION:
            raise ValueError(f"Unsupported protocol version: {version}")

        device = str(data.get("device") or "Galaxy S24").strip()
        port = int(data.get("port", DEFAULT_REMOTE_PORT))
        if not (1 <= port <= 65535):
            raise ValueError(f"Invalid port: {port}")

        raw_wg = data.get("wg_ip")
        wg_ip = str(raw_wg).strip() if raw_wg else None
        if wg_ip == "":
            wg_ip = None

        raw_locals = data.get("local_ips") or []
        if not isinstance(raw_locals, list):
            raise ValueError("local_ips must be a list of strings")
        local_ips = tuple(
            ip.strip() for ip in (str(x) for x in raw_locals) if ip.strip()
        )

        token = str(data.get("token") or "").strip()
        if not token:
            raise ValueError("Pairing payload is missing a non-empty 'token'")

        cert_sha256 = normalize_fingerprint(str(data.get("cert_sha256") or ""))

        return cls(
            v=version,
            device=device,
            port=port,
            wg_ip=wg_ip,
            local_ips=local_ips,
            token=token,
            cert_sha256=cert_sha256,
        )


@dataclass(slots=True)
class CompanionSettings:
    """User-configurable toggles for GNOME companion modules."""

    language: str = "system"  # "system" | "ru" | "en" | "pl"
    clipboard_auto_apply: bool = True
    clipboard_auto_push: bool = True
    share_auto_open_urls: bool = True
    downloads_dir: str = "~/Downloads/AllInOne"
    call_pause_media: bool = True
    dnd_sync_enabled: bool = True
    telemetry_enabled: bool = True

    def to_dict(self) -> dict[str, Any]:
        return asdict(self)

    @classmethod
    def from_dict(cls, data: dict[str, Any] | None) -> CompanionSettings:
        if not isinstance(data, dict):
            return cls()
        raw_lang = str(data.get("language") or "system").strip().lower()
        language = raw_lang if raw_lang in ("system", "ru", "en", "pl") else "system"
        return cls(
            language=language,
            clipboard_auto_apply=bool(data.get("clipboard_auto_apply", True)),
            clipboard_auto_push=bool(data.get("clipboard_auto_push", True)),
            share_auto_open_urls=bool(data.get("share_auto_open_urls", True)),
            downloads_dir=str(data.get("downloads_dir") or "~/Downloads/AllInOne"),
            call_pause_media=bool(data.get("call_pause_media", True)),
            dnd_sync_enabled=bool(data.get("dnd_sync_enabled", True)),
            telemetry_enabled=bool(data.get("telemetry_enabled", True)),
        )


@dataclass(slots=True)
class PairedDeviceConfig:
    """Non-secret device metadata stored in XDG config (secrets live in Keyring)."""

    device_name: str
    port: int = DEFAULT_REMOTE_PORT
    wg_ip: str | None = None
    known_local_ips: list[str] = field(default_factory=list)
    cert_sha256_prefix: str = ""
    proxy_host: str = DEFAULT_PROXY_HOST
    proxy_port: int = DEFAULT_PROXY_PORT
    adb_local_port: int = DEFAULT_ADB_LOCAL_PORT
    symlink_path: str = "~/GalaxyS24"
    remote_restore_token: str | None = None
    settings: CompanionSettings = field(default_factory=CompanionSettings)

    def to_dict(self) -> dict[str, Any]:
        data = asdict(self)
        data["settings"] = self.settings.to_dict()
        return data

    @classmethod
    def from_dict(cls, data: dict[str, Any]) -> PairedDeviceConfig:
        raw_restore = data.get("remote_restore_token")
        return cls(
            device_name=str(data.get("device_name") or "Galaxy S24"),
            port=int(data.get("port", DEFAULT_REMOTE_PORT)),
            wg_ip=(str(data["wg_ip"]).strip() if data.get("wg_ip") else None),
            known_local_ips=[
                str(ip).strip()
                for ip in (data.get("known_local_ips") or [])
                if str(ip).strip()
            ],
            cert_sha256_prefix=str(data.get("cert_sha256_prefix") or ""),
            proxy_host=str(data.get("proxy_host") or DEFAULT_PROXY_HOST),
            proxy_port=int(data.get("proxy_port", DEFAULT_PROXY_PORT)),
            adb_local_port=int(data.get("adb_local_port", DEFAULT_ADB_LOCAL_PORT)),
            symlink_path=str(data.get("symlink_path") or "~/GalaxyS24"),
            remote_restore_token=str(raw_restore).strip() if raw_restore else None,
            settings=CompanionSettings.from_dict(data.get("settings")),
        )


@dataclass(frozen=True, slots=True)
class PairedSecrets:
    """Sensitive credentials stored in GNOME Keyring (libsecret)."""

    token: str
    cert_sha256: str


@dataclass(frozen=True, slots=True)
class PairedDevice:
    """Combined config + secrets used at runtime."""

    config: PairedDeviceConfig
    secrets: PairedSecrets

    @property
    def device_name(self) -> str:
        return self.config.device_name

    @property
    def token(self) -> str:
        return self.secrets.token

    @property
    def cert_sha256(self) -> str:
        return self.secrets.cert_sha256

    @property
    def fingerprint_prefix(self) -> str:
        return self.secrets.cert_sha256[:16]


@dataclass(frozen=True, slots=True)
class RouteCandidate:
    """A candidate TCP endpoint to reach the Android bridge."""

    kind: RouteKind
    host: str
    port: int
    source: str  # e.g. "adb", "gateway", "avahi", "endpoints", "cached", "wireguard"

    @property
    def authority(self) -> str:
        if ":" in self.host and not self.host.startswith("["):
            return f"[{self.host}]:{self.port}"
        return f"{self.host}:{self.port}"

    def to_dict(self) -> dict[str, Any]:
        return {
            "kind": self.kind.value,
            "label": self.kind.label,
            "host": self.host,
            "port": self.port,
            "source": self.source,
        }


@dataclass(frozen=True, slots=True)
class PingInfo:
    """Response from GET /api/ping."""

    ok: bool
    v: int
    device: str
    server_time_ms: int


@dataclass(frozen=True, slots=True)
class NetworkEndpointInfo:
    """Single item inside GET /api/endpoints -> local_ips."""

    interface: str
    address: str
    kind: str


@dataclass(frozen=True, slots=True)
class EndpointsInfo:
    """Response from GET /api/endpoints."""

    port: int
    wg_ip: str | None
    local_ips: tuple[NetworkEndpointInfo, ...]
    webdav_enabled: bool
    access_policy: str


@dataclass(frozen=True, slots=True)
class DeviceStatusInfo:
    """Response from GET /api/status."""

    device: str
    battery_percent: int
    is_charging: bool
    webdav_enabled: bool
    access_policy: str
    connected_peers: int
    uptime_ms: int

    def to_dict(self) -> dict[str, Any]:
        return asdict(self)


@dataclass(frozen=True, slots=True)
class RouteProbeResult:
    """Diagnostic outcome for probing a single route candidate."""

    candidate: RouteCandidate
    ok: bool
    latency_ms: float | None = None
    error: str | None = None
    device: str | None = None

    def to_dict(self) -> dict[str, Any]:
        return {
            **self.candidate.to_dict(),
            "ok": self.ok,
            "latency_ms": round(self.latency_ms, 1) if self.latency_ms is not None else None,
            "error": self.error,
            "device": self.device,
            "priority_rank": route_priority(self.candidate.kind),
        }


@dataclass(frozen=True, slots=True)
class ActiveRoute:
    """Currently selected best route to the phone."""

    candidate: RouteCandidate
    latency_ms: float
    checked_at: float
    device: str

    def to_dict(self) -> dict[str, Any]:
        return {
            **self.candidate.to_dict(),
            "latency_ms": round(self.latency_ms, 1),
            "checked_at": self.checked_at,
            "device": self.device,
        }


def route_priority(kind: RouteKind) -> int:
    """Lower number = higher priority (USB > Local Wi-Fi/Hotspot > WireGuard)."""
    return {
        RouteKind.USB: 1,
        RouteKind.LOCAL_WIFI: 2,
        RouteKind.WIREGUARD: 3,
        RouteKind.NONE: 99,
    }[kind]
