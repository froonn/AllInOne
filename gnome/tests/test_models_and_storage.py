"""Tests for models, pairing JSON validation, and XDG/Secret storage."""

from __future__ import annotations

import json
import os
import stat
from pathlib import Path

import pytest

from allinone_gnome.models import PairingPayload, normalize_fingerprint
from allinone_gnome.storage import DeviceRepository, FileSecretStore


SAMPLE_FP = "a1b2c3d4" * 8


def test_normalize_fingerprint_accepts_colons_and_uppercase() -> None:
    colon_fp = ":".join(SAMPLE_FP[i : i + 2].upper() for i in range(0, 64, 2))
    assert normalize_fingerprint(colon_fp) == SAMPLE_FP


def test_normalize_fingerprint_rejects_short_value() -> None:
    with pytest.raises(ValueError, match="expected 64 hex chars"):
        normalize_fingerprint("deadbeef")


def test_pairing_payload_from_json() -> None:
    raw = json.dumps(
        {
            "v": 1,
            "device": "Galaxy S24",
            "port": 8443,
            "wg_ip": "10.8.0.2",
            "local_ips": ["192.168.1.42", "10.42.0.1"],
            "token": "secret-token-123",
            "cert_sha256": SAMPLE_FP.upper(),
        }
    )
    payload = PairingPayload.from_json(raw)
    assert payload.device == "Galaxy S24"
    assert payload.port == 8443
    assert payload.wg_ip == "10.8.0.2"
    assert payload.local_ips == ("192.168.1.42", "10.42.0.1")
    assert payload.token == "secret-token-123"
    assert payload.cert_sha256 == SAMPLE_FP


def test_pairing_payload_rejects_unsupported_version() -> None:
    raw = json.dumps(
        {
            "v": 99,
            "device": "Galaxy S24",
            "port": 8443,
            "token": "abc",
            "cert_sha256": SAMPLE_FP,
        }
    )
    with pytest.raises(ValueError, match="Unsupported protocol version"):
        PairingPayload.from_json(raw)


def test_device_repository_persists_config_and_0600_secrets(tmp_path: Path) -> None:
    secrets_file = tmp_path / "secrets.json"
    repo = DeviceRepository(
        config_dir=tmp_path,
        secret_store=FileSecretStore(secrets_file),
    )
    payload = PairingPayload.from_json(
        {
            "v": 1,
            "device": "Galaxy S24",
            "port": 8443,
            "wg_ip": "10.8.0.2",
            "local_ips": ["192.168.1.42"],
            "token": "top-secret-bearer",
            "cert_sha256": SAMPLE_FP,
        }
    )
    saved = repo.save_pairing(payload)
    assert saved.token == "top-secret-bearer"
    assert saved.fingerprint_prefix == SAMPLE_FP[:16]

    # Secrets must NOT be written into config.json
    config_text = (tmp_path / "config.json").read_text(encoding="utf-8")
    assert "top-secret-bearer" not in config_text

    # Fallback secret file must be 0600
    mode = stat.S_IMODE(os.stat(secrets_file).st_mode)
    assert mode == 0o600

    loaded = repo.load_device()
    assert loaded is not None
    assert loaded.device_name == "Galaxy S24"
    assert loaded.token == "top-secret-bearer"
    assert loaded.cert_sha256 == SAMPLE_FP

    repo.update_discovered_endpoints(local_ips=["10.42.0.15", "192.168.1.42"], wg_ip="10.8.0.9")
    repo.update_remote_restore_token("portal-token-abc")
    reloaded = repo.load_device()
    assert reloaded is not None
    assert reloaded.config.known_local_ips == ["10.42.0.15", "192.168.1.42"]
    assert reloaded.config.wg_ip == "10.8.0.9"
    assert reloaded.config.remote_restore_token == "portal-token-abc"

    # Re-pairing preserves saved remote_restore_token
    repo.save_pairing(payload)
    after_repair = repo.load_device()
    assert after_repair is not None
    assert after_repair.config.remote_restore_token == "portal-token-abc"

    repo.clear()
    assert repo.load_device() is None
