"""Configuration and secret storage (XDG config + GNOME Keyring via libsecret)."""

from __future__ import annotations

from pathlib import Path
from typing import Protocol
import json
import logging
import os

from .models import (
    CompanionSettings,
    PairedDevice,
    PairedDeviceConfig,
    PairedSecrets,
    PairingPayload,
    normalize_fingerprint,
)

LOGGER = logging.getLogger(__name__)

KEYRING_APP_ID = "org.froonn.all_in_one.gnome"
KEYRING_SERVICE_KEY = "bridge_credentials"


def default_config_dir() -> Path:
    xdg = os.environ.get("XDG_CONFIG_HOME")
    base = Path(xdg) if xdg else Path.home() / ".config"
    return base / "allinone"


def default_runtime_dir() -> Path:
    xdg_runtime = os.environ.get("XDG_RUNTIME_DIR")
    if xdg_runtime:
        return Path(xdg_runtime) / "allinone"
    return Path(f"/tmp/allinone-{os.getuid()}")


class SecretStore(Protocol):
    """Abstract secret store for pairing credentials."""

    def save_secrets(self, secrets: PairedSecrets) -> None: ...

    def load_secrets(self) -> PairedSecrets | None: ...

    def clear_secrets(self) -> None: ...


class LibsecretStore:
    """Stores pairing secrets in GNOME Keyring via PyGObject `Secret-1`."""

    def __init__(self, app_id: str = KEYRING_APP_ID) -> None:
        self._app_id = app_id
        import gi

        gi.require_version("Secret", "1")
        from gi.repository import Secret

        self._secret = Secret
        self._schema = Secret.Schema.new(
            self._app_id,
            Secret.SchemaFlags.NONE,
            {
                "service": Secret.SchemaAttributeType.STRING,
            },
        )

    def save_secrets(self, secrets: PairedSecrets) -> None:
        payload = json.dumps(
            {
                "token": secrets.token,
                "cert_sha256": normalize_fingerprint(secrets.cert_sha256),
            }
        )
        ok = self._secret.password_store_sync(
            self._schema,
            {"service": KEYRING_SERVICE_KEY},
            self._secret.COLLECTION_DEFAULT,
            "AllInOne Bridge Credentials",
            payload,
            None,
        )
        if not ok:
            raise RuntimeError("Failed to store credentials in GNOME Keyring")

    def load_secrets(self) -> PairedSecrets | None:
        raw = self._secret.password_lookup_sync(
            self._schema,
            {"service": KEYRING_SERVICE_KEY},
            None,
        )
        if not raw:
            return None
        data = json.loads(raw)
        return PairedSecrets(
            token=str(data["token"]),
            cert_sha256=normalize_fingerprint(str(data["cert_sha256"])),
        )

    def clear_secrets(self) -> None:
        self._secret.password_clear_sync(
            self._schema,
            {"service": KEYRING_SERVICE_KEY},
            None,
        )


class FileSecretStore:
    """Fallback 0600 JSON secret store for headless sessions and unit tests."""

    def __init__(self, path: Path) -> None:
        self._path = path

    def save_secrets(self, secrets: PairedSecrets) -> None:
        self._path.parent.mkdir(parents=True, exist_ok=True)
        payload = json.dumps(
            {
                "token": secrets.token,
                "cert_sha256": normalize_fingerprint(secrets.cert_sha256),
            },
            indent=2,
        )
        tmp = self._path.with_suffix(".tmp")
        fd = os.open(tmp, os.O_WRONLY | os.O_CREAT | os.O_TRUNC, 0o600)
        try:
            with os.fdopen(fd, "w", encoding="utf-8") as handle:
                handle.write(payload)
        except Exception:
            tmp.unlink(missing_ok=True)
            raise
        os.chmod(tmp, 0o600)
        os.replace(tmp, self._path)

    def load_secrets(self) -> PairedSecrets | None:
        if not self._path.exists():
            return None
        data = json.loads(self._path.read_text(encoding="utf-8"))
        return PairedSecrets(
            token=str(data["token"]),
            cert_sha256=normalize_fingerprint(str(data["cert_sha256"])),
        )

    def clear_secrets(self) -> None:
        self._path.unlink(missing_ok=True)


def create_default_secret_store(config_dir: Path) -> SecretStore:
    """Prefer GNOME Keyring (libsecret), falling back to a 0600 file if unavailable."""
    if os.environ.get("ALLINONE_SECRET_BACKEND") == "file":
        return FileSecretStore(config_dir / "secrets.json")
    try:
        store = LibsecretStore()
        # Probe keyring availability with a lightweight lookup.
        store.load_secrets()
        return store
    except Exception as exc:
        LOGGER.warning(
            "GNOME Keyring unavailable (%s); falling back to 0600 file store", exc
        )
        return FileSecretStore(config_dir / "secrets.json")


class DeviceRepository:
    """Persists paired device config (XDG JSON) and secrets (Keyring)."""

    def __init__(
        self,
        config_dir: Path | None = None,
        secret_store: SecretStore | None = None,
    ) -> None:
        self.config_dir = config_dir or default_config_dir()
        self.config_path = self.config_dir / "config.json"
        self._explicit_secret_store = secret_store is not None
        self._secret_store = secret_store or create_default_secret_store(self.config_dir)

    def save_pairing(
        self,
        payload: PairingPayload,
        *,
        proxy_host: str | None = None,
        proxy_port: int | None = None,
        adb_local_port: int | None = None,
        symlink_path: str | None = None,
    ) -> PairedDevice:
        existing = self.load_config()
        config = PairedDeviceConfig(
            device_name=payload.device,
            port=payload.port,
            wg_ip=payload.wg_ip or (existing.wg_ip if existing else None),
            known_local_ips=list(dict.fromkeys(payload.local_ips)),
            cert_sha256_prefix=payload.cert_sha256[:16],
            proxy_host=proxy_host if proxy_host is not None else (existing.proxy_host if existing else "127.0.0.1"),
            proxy_port=proxy_port if proxy_port is not None else (existing.proxy_port if existing else 18080),
            adb_local_port=adb_local_port if adb_local_port is not None else (existing.adb_local_port if existing else 18443),
            symlink_path=symlink_path if symlink_path is not None else (existing.symlink_path if existing else "~/GalaxyS24"),
            remote_restore_token=existing.remote_restore_token if existing else None,
            settings=existing.settings if existing else CompanionSettings(),
        )
        secrets = PairedSecrets(token=payload.token, cert_sha256=payload.cert_sha256)
        self._secret_store.save_secrets(secrets)
        self.save_config(config)
        return PairedDevice(config=config, secrets=secrets)

    def save_config(self, config: PairedDeviceConfig) -> None:
        self.config_dir.mkdir(parents=True, exist_ok=True)
        tmp = self.config_path.with_suffix(".tmp")
        tmp.write_text(json.dumps(config.to_dict(), indent=2), encoding="utf-8")
        os.replace(tmp, self.config_path)

    def load_config(self) -> PairedDeviceConfig | None:
        if not self.config_path.exists():
            return None
        raw = json.loads(self.config_path.read_text(encoding="utf-8"))
        return PairedDeviceConfig.from_dict(raw)

    def load_device(self) -> PairedDevice | None:
        config = self.load_config()
        if config is None:
            return None
        try:
            secrets = self._secret_store.load_secrets()
        except Exception as exc:
            LOGGER.warning("Secret store lookup failed (keyring may still be locked): %s", exc)
            secrets = None

        # If daemon booted before GNOME Keyring was ready and fell back to FileSecretStore,
        # re-probe LibsecretStore once config.json is present without a local secrets.json.
        if (
            secrets is None
            and not self._explicit_secret_store
            and isinstance(self._secret_store, FileSecretStore)
            and os.environ.get("ALLINONE_SECRET_BACKEND") != "file"
        ):
            try:
                candidate = LibsecretStore()
                secrets = candidate.load_secrets()
                if secrets is not None:
                    self._secret_store = candidate
                    LOGGER.info("Recovered pairing credentials from GNOME Keyring")
            except Exception as exc:
                LOGGER.debug("GNOME Keyring still unavailable on retry: %s", exc)

        if secrets is None:
            return None
        return PairedDevice(config=config, secrets=secrets)

    def update_discovered_endpoints(
        self,
        *,
        local_ips: list[str] | None = None,
        wg_ip: str | None = None,
    ) -> PairedDeviceConfig | None:
        config = self.load_config()
        if config is None:
            return None
        changed = False
        if local_ips is not None:
            deduped = list(dict.fromkeys(ip for ip in local_ips if ip))
            if deduped and deduped != config.known_local_ips:
                config.known_local_ips = deduped
                changed = True
        if wg_ip and wg_ip != config.wg_ip:
            config.wg_ip = wg_ip
            changed = True
        if changed:
            self.save_config(config)
        return config

    def update_remote_restore_token(self, token: str | None) -> PairedDeviceConfig | None:
        config = self.load_config()
        if config is None:
            return None
        cleaned = token.strip() if token else None
        if cleaned != config.remote_restore_token:
            config.remote_restore_token = cleaned
            self.save_config(config)
        return config

    def update_settings(self, updates: dict[str, object]) -> CompanionSettings | None:
        config = self.load_config()
        if config is None:
            return None
        merged = config.settings.to_dict()
        for key in merged:
            if key in updates:
                merged[key] = updates[key]
        config.settings = CompanionSettings.from_dict(merged)
        self.save_config(config)
        return config.settings

    def clear(self) -> None:
        self._secret_store.clear_secrets()
        self.config_path.unlink(missing_ok=True)
