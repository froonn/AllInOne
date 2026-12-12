"""Tests for GVfs mount helpers, daemon IPC, and CLI commands."""

from __future__ import annotations

import asyncio
import json
from pathlib import Path

from click.testing import CliRunner

from allinone_gnome.cli import main as cli_main
from allinone_gnome.daemon import AllInOneDaemon
from allinone_gnome.ipc import DaemonIpcClient
from allinone_gnome.models import PairedSecrets, PairingPayload, RouteCandidate, RouteKind
from allinone_gnome.mount import (
    cleanup_gvfs_symlink,
    ensure_symlink,
    find_gvfs_mount_path,
)
from allinone_gnome.storage import DeviceRepository, FileSecretStore
from conftest import MockBridgeServer, generate_ecdsa_self_signed_cert


class StubDiscoverer:
    def __init__(self, usb: RouteCandidate | None = None) -> None:
        self.usb = usb

    async def ensure_usb_forward(self, remote_port: int, local_port: int) -> RouteCandidate | None:
        return self.usb

    async def discover_gateways(self, remote_port: int) -> list[RouteCandidate]:
        return []

    async def discover_avahi(self, expected_fp_prefix: str | None) -> list[RouteCandidate]:
        return []


def test_find_gvfs_mount_path_and_symlink_safety(tmp_path: Path) -> None:
    gvfs_root = tmp_path / "gvfs"
    mount_dir = gvfs_root / "dav:host=127.0.0.1,port=18080,ssl=false,prefix=%2Fdav"
    mount_dir.mkdir(parents=True)

    found = find_gvfs_mount_path("127.0.0.1", 18080, gvfs_root=gvfs_root)
    assert found == mount_dir

    # Symlink creation and cleanup
    link = tmp_path / "GalaxyS24"
    created = ensure_symlink(mount_dir, link)
    assert created == link
    assert link.is_symlink()
    assert link.resolve() == mount_dir

    assert cleanup_gvfs_symlink(link, gvfs_root=gvfs_root) is True
    assert not link.exists()

    # Never clobber a real user directory
    real_dir = tmp_path / "RealDir"
    real_dir.mkdir()
    assert ensure_symlink(mount_dir, real_dir) is None
    assert real_dir.is_dir() and not real_dir.is_symlink()


def test_daemon_ipc_status_and_routes(tmp_path: Path) -> None:
    async def _run() -> None:
        cert = generate_ecdsa_self_signed_cert(tmp_path)
        srv = MockBridgeServer(cert=cert, token="ipc-token", battery_percent=91, is_charging=True)
        port = await srv.start()

        repo = DeviceRepository(
            config_dir=tmp_path / "cfg",
            secret_store=FileSecretStore(tmp_path / "cfg" / "secrets.json"),
        )
        repo.save_pairing(
            PairingPayload.from_json(
                {
                    "v": 1,
                    "device": "Galaxy S24",
                    "port": port,
                    "wg_ip": None,
                    "local_ips": [],
                    "token": "ipc-token",
                    "cert_sha256": cert.sha256_hex,
                }
            ),
            proxy_port=0,
        )

        sock = tmp_path / "run" / "daemon.sock"
        daemon = AllInOneDaemon(
            repository=repo,
            discoverer=StubDiscoverer(
                usb=RouteCandidate(RouteKind.USB, "127.0.0.1", port, "adb:S24")
            ),
            socket_path=sock,
            refresh_interval_sec=60.0,
        )
        await daemon.start()
        try:
            client = DaemonIpcClient(socket_path=sock)
            assert await client.is_running() is True

            status = await client.call("status", {"refresh": True})
            assert status["paired"] is True
            assert status["proxy_running"] is True
            assert status["route"]["kind"] == "usb"
            assert status["device_status"]["battery_percent"] == 91
            assert status["device_status"]["is_charging"] is True

            routes = await client.call("routes")
            assert len(routes["routes"]) == 1
            assert routes["routes"][0]["ok"] is True

            # Dashboard & settings RPCs used by GTK4/Libadwaita GUI
            dash = await client.call("dashboard")
            assert dash["status"]["paired"] is True
            assert dash["settings"]["clipboard_auto_apply"] is True
            assert dash["has_remote_restore_token"] is False

            updated = await client.call(
                "update_settings",
                {"settings": {"share_auto_open_urls": False, "dnd_sync_enabled": False}},
            )
            assert updated["settings"]["share_auto_open_urls"] is False
            assert updated["settings"]["dnd_sync_enabled"] is False
            reloaded_cfg = repo.load_config()
            assert reloaded_cfg is not None
            assert reloaded_cfg.settings.share_auto_open_urls is False
            assert reloaded_cfg.settings.dnd_sync_enabled is False
        finally:
            await daemon.stop()
            await srv.stop()

    asyncio.run(_run())


def test_cli_pair_status_unpair(tmp_path: Path, monkeypatch) -> None:
    monkeypatch.setenv("XDG_CONFIG_HOME", str(tmp_path / "config"))
    monkeypatch.setenv("XDG_RUNTIME_DIR", str(tmp_path / "runtime"))
    monkeypatch.setenv("ALLINONE_SECRET_BACKEND", "file")

    runner = CliRunner()
    payload = json.dumps(
        {
            "v": 1,
            "device": "Galaxy S24",
            "port": 8443,
            "wg_ip": "10.8.0.2",
            "local_ips": ["192.168.1.42"],
            "token": "cli-secret",
            "cert_sha256": "f" * 64,
        }
    )

    res = runner.invoke(cli_main, ["pair", "--json", payload, "--no-verify"])
    assert res.exit_code == 0, res.output
    assert "Paired with Galaxy S24" in res.output

    st = runner.invoke(cli_main, ["status", "--json"])
    assert st.exit_code == 0, st.output
    data = json.loads(st.output)
    assert data["paired"] is True
    assert data["device_name"] == "Galaxy S24"

    unp = runner.invoke(cli_main, ["unpair"])
    assert unp.exit_code == 0, unp.output
    assert "cleared" in unp.output


def test_daemon_recovers_when_keyring_unlocks_after_boot(tmp_path: Path) -> None:
    """If Keyring is locked at daemon startup, daemon reloads automatically once unlocked."""

    class LockedThenUnlockedSecretStore:
        def __init__(self, secrets: PairedSecrets) -> None:
            self._secrets = secrets
            self.unlocked = False

        def save_secrets(self, secrets: PairedSecrets) -> None:
            self._secrets = secrets

        def load_secrets(self) -> PairedSecrets | None:
            return self._secrets if self.unlocked else None

        def clear_secrets(self) -> None:
            self.unlocked = False

    async def _run() -> None:
        cert = generate_ecdsa_self_signed_cert(tmp_path)
        srv = MockBridgeServer(cert=cert, token="boot-secret")
        port = await srv.start()
        try:
            store = LockedThenUnlockedSecretStore(
                PairedSecrets(token="boot-secret", cert_sha256=cert.sha256_hex)
            )
            repo = DeviceRepository(config_dir=tmp_path / "cfg", secret_store=store)
            repo.save_pairing(
                PairingPayload(
                    v=1,
                    device="Galaxy S24",
                    port=port,
                    wg_ip=None,
                    local_ips=[],
                    token="boot-secret",
                    cert_sha256=cert.sha256_hex,
                ),
                proxy_port=0,
            )

            # Simulate boot while keyring is still locked
            sock = tmp_path / "run" / "daemon.sock"
            daemon = AllInOneDaemon(
                repository=repo,
                discoverer=StubDiscoverer(
                    usb=RouteCandidate(RouteKind.USB, "127.0.0.1", port, "adb:TEST")
                ),
                socket_path=sock,
                refresh_interval_sec=0.1,
                enable_ws=False,
            )
            await daemon.start()
            try:
                client = DaemonIpcClient(socket_path=sock)
                st_locked = await client.call("status")
                assert st_locked["paired"] is False

                # Unlock keyring -> daemon recovers automatically via status or monitor loop
                store.unlocked = True
                st_unlocked = await client.call("status", {"refresh": True})
                assert st_unlocked["paired"] is True
                assert st_unlocked["proxy_running"] is True
                assert st_unlocked["route"]["kind"] == "usb"
            finally:
                await daemon.stop()
        finally:
            await srv.stop()

    asyncio.run(_run())
