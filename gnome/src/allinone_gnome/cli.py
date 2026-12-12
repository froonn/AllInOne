"""CLI entry point (`allinone`) for managing AllInOne on Fedora Linux / GNOME."""

from __future__ import annotations

import asyncio
import json
import logging
import shutil
import subprocess
import sys
from pathlib import Path
from typing import Any

import click

from .daemon import AllInOneDaemon
from .ipc import DaemonIpcClient
from .models import PairingPayload
from .mount import (
    build_dav_uri,
    find_gvfs_mount_path,
    mount_gvfs,
    mount_rclone,
    umount_gvfs,
    umount_rclone,
)
from .remote import trigger_phone_ring
from .router import RouteManager
from .storage import DeviceRepository
from .telemetry import LinuxAsusTelemetryBackend
from .tls_client import BridgeApiClient


def _format_uptime(uptime_ms: int) -> str:
    sec = max(0, uptime_ms // 1000)
    hours, rem = divmod(sec, 3600)
    minutes, seconds = divmod(rem, 60)
    if hours:
        return f"{hours}h {minutes}m"
    if minutes:
        return f"{minutes}m {seconds}s"
    return f"{seconds}s"


def _render_status(data: dict[str, Any]) -> str:
    lines: list[str] = []
    daemon_label = (
        f"running (PID {data.get('pid')})"
        if data.get("daemon_running")
        else "stopped (direct probe)"
    )
    lines.append(f"Daemon:       {daemon_label}")

    if not data.get("paired"):
        lines.append("Device:       not paired (run `allinone pair`)")
        return "\n".join(lines)

    lines.append(
        f"Device:       {data.get('device_name')} "
        f"[fp:{data.get('cert_sha256_prefix', '')}...]"
    )

    route = data.get("route")
    if route:
        lines.append(
            f"Transport:    {route['label']} "
            f"({route['host']}:{route['port']}, {route['latency_ms']} ms, via {route['source']})"
        )
    else:
        lines.append("Transport:    Disconnected (unreachable on USB, Wi-Fi/Hotspot, WireGuard)")

    dev_st = data.get("device_status")
    if dev_st:
        chg = "charging" if dev_st.get("is_charging") else "discharging"
        dav_flag = "enabled" if dev_st.get("webdav_enabled") else "disabled"
        lines.append(
            f"Battery:      {dev_st.get('battery_percent')}% ({chg}) | "
            f"Uptime: {_format_uptime(int(dev_st.get('uptime_ms', 0)))}"
        )
        lines.append(
            f"Bridge:       WebDAV {dav_flag} | Policy: {dev_st.get('access_policy')} | "
            f"Peers: {dev_st.get('connected_peers')}"
        )

    if data.get("proxy_running"):
        lines.append(f"WebDAV Proxy: {data.get('dav_uri')}")
    else:
        lines.append("WebDAV Proxy: stopped (start `allinone-daemon` or systemd user service)")

    if data.get("daemon_running"):
        ws_label = "connected" if data.get("ws_connected") else "reconnecting"
        lines.append(f"WebSocket:    {ws_label}")

    if data.get("gvfs_mounted"):
        lines.append(f"GVfs Mount:   {data.get('gvfs_path')}")
    else:
        lines.append("GVfs Mount:   not mounted (run `allinone mount`)")

    return "\n".join(lines)


@click.group(help="AllInOne companion CLI for Fedora Linux / GNOME.")
def main() -> None:
    pass


@main.command("pair", help="Pair with Galaxy S24 using the QR/JSON payload from BridgeScreen.")
@click.option("--json", "json_text", type=str, default=None, help="Raw pairing JSON string.")
@click.option(
    "--file",
    "json_file",
    type=click.Path(exists=True, dir_okay=False, path_type=Path),
    default=None,
    help="Read pairing JSON from a file.",
)
@click.option("--wg-ip", type=str, default=None, help="Override WireGuard IP of the phone.")
@click.option(
    "--no-verify",
    is_flag=True,
    default=False,
    help="Skip immediate reachability probe after saving credentials.",
)
def pair_cmd(
    json_text: str | None,
    json_file: Path | None,
    wg_ip: str | None,
    no_verify: bool,
) -> None:
    if json_file is not None:
        raw = json_file.read_text(encoding="utf-8")
    elif json_text is not None:
        raw = json_text
    elif not sys.stdin.isatty():
        raw = sys.stdin.read()
    else:
        raw = click.prompt("Paste pairing JSON from AllInOne on Galaxy S24")

    try:
        payload = PairingPayload.from_json(raw)
    except Exception as exc:
        raise click.ClickException(f"Invalid pairing JSON: {exc}") from exc

    if wg_ip:
        payload = PairingPayload(
            v=payload.v,
            device=payload.device,
            port=payload.port,
            wg_ip=wg_ip.strip(),
            local_ips=payload.local_ips,
            token=payload.token,
            cert_sha256=payload.cert_sha256,
        )

    repo = DeviceRepository()
    device = repo.save_pairing(payload)
    click.echo(
        f"Paired with {device.device_name} "
        f"(port {device.config.port}, fp:{device.fingerprint_prefix}...)."
    )

    async def _post_pair() -> None:
        ipc = DaemonIpcClient()
        if await ipc.is_running():
            res = await ipc.call("reload", timeout=5.0)
            route = res.get("route")
            if route:
                click.echo(
                    f"Daemon reloaded. Active transport: {route['label']} "
                    f"({route['host']}:{route['port']}, {route['latency_ms']} ms)"
                )
            else:
                click.echo("Daemon reloaded (phone not currently reachable).")
            return

        if not no_verify:
            rm = RouteManager(device, repository=repo)
            route = await rm.select_best_route()
            if route:
                click.echo(
                    f"Verified TLS pin! Reachable via {route.candidate.kind.label} "
                    f"({route.candidate.authority}, {route.latency_ms:.1f} ms)."
                )
            else:
                click.echo(
                    "Saved credentials, but phone is not currently reachable "
                    "(check that Bridge is running on S24)."
                )

    asyncio.run(_post_pair())


@main.command("unpair", help="Remove stored pairing credentials from Keyring and config.")
def unpair_cmd() -> None:
    repo = DeviceRepository()
    repo.clear()

    async def _notify() -> None:
        ipc = DaemonIpcClient()
        if await ipc.is_running():
            await ipc.call("reload", timeout=3.0)

    asyncio.run(_notify())
    click.echo("Pairing credentials cleared.")


@main.command("status", help="Show active transport, S24 status, WebDAV proxy, and mount state.")
@click.option("--json", "as_json", is_flag=True, default=False, help="Output machine-readable JSON.")
@click.option("--refresh", is_flag=True, default=False, help="Force route cascade re-probe.")
def status_cmd(as_json: bool, refresh: bool) -> None:
    async def _gather() -> dict[str, Any]:
        ipc = DaemonIpcClient()
        if await ipc.is_running():
            return await ipc.call("status", {"refresh": refresh}, timeout=5.0)

        repo = DeviceRepository()
        device = repo.load_device()
        if device is None:
            return {"daemon_running": False, "paired": False, "proxy_running": False}

        rm = RouteManager(device, repository=repo)
        route = await rm.select_best_route()
        dev_st: dict[str, Any] | None = None
        if route is not None:
            try:
                api = BridgeApiClient(device)
                st = await api.status(route.candidate.host, route.candidate.port, timeout=1.5)
                dev_st = st.to_dict()
            except Exception:
                pass
        cfg = device.config
        gvfs_path = find_gvfs_mount_path(cfg.proxy_host, cfg.proxy_port)
        return {
            "daemon_running": False,
            "paired": True,
            "device_name": device.device_name,
            "cert_sha256_prefix": device.fingerprint_prefix,
            "wg_ip": cfg.wg_ip,
            "proxy_running": False,
            "proxy_host": cfg.proxy_host,
            "proxy_port": cfg.proxy_port,
            "dav_uri": build_dav_uri(cfg.proxy_host, cfg.proxy_port),
            "gvfs_mounted": gvfs_path is not None,
            "gvfs_path": str(gvfs_path) if gvfs_path else None,
            "route": route.to_dict() if route else None,
            "device_status": dev_st,
        }

    data = asyncio.run(_gather())
    if as_json:
        click.echo(json.dumps(data, indent=2))
    else:
        click.echo(_render_status(data))


@main.command("routes", help="Probe and display all candidate routes (USB, LAN, WireGuard).")
@click.option("--json", "as_json", is_flag=True, default=False, help="Output JSON.")
def routes_cmd(as_json: bool) -> None:
    async def _run() -> dict[str, Any]:
        ipc = DaemonIpcClient()
        if await ipc.is_running():
            return await ipc.call("routes", timeout=8.0)

        repo = DeviceRepository()
        device = repo.load_device()
        if device is None:
            raise click.ClickException("Not paired yet. Run `allinone pair` first.")
        rm = RouteManager(device, repository=repo)
        probes = await rm.diagnose_all()
        return {"paired": True, "active": None, "routes": [p.to_dict() for p in probes]}

    data = asyncio.run(_run())
    if as_json:
        click.echo(json.dumps(data, indent=2))
        return

    routes = data.get("routes") or []
    if not routes:
        click.echo("No route candidates discovered (connect USB, Wi-Fi/Hotspot, or set wg_ip).")
        return

    for item in routes:
        mark = "OK  " if item["ok"] else "FAIL"
        detail = (
            f"{item['latency_ms']} ms"
            if item["ok"]
            else str(item.get("error") or "unreachable")
        )
        click.echo(
            f"[{mark}] P{item['priority_rank']} {item['label']:<16} "
            f"{item['host']}:{item['port']:<6} ({item['source']}) -> {detail}"
        )


@main.command("mount", help="Mount the S24 WebDAV share in GNOME Files (GVfs) or via rclone.")
@click.option("--open", "open_files", is_flag=True, default=False, help="Open in GNOME Files.")
@click.option("--no-symlink", is_flag=True, default=False, help="Do not create ~/GalaxyS24 symlink.")
@click.option(
    "--rclone",
    "use_rclone",
    is_flag=True,
    default=False,
    help="Use `rclone mount` FUSE fallback instead of GVfs.",
)
def mount_cmd(open_files: bool, no_symlink: bool, use_rclone: bool) -> None:
    repo = DeviceRepository()
    device = repo.load_device()
    if device is None:
        raise click.ClickException("Not paired yet. Run `allinone pair` first.")

    async def _mount() -> None:
        ipc = DaemonIpcClient()
        if not await ipc.is_running():
            raise click.ClickException(
                "allinone-daemon is not running. Start it with `allinone daemon` "
                "or `systemctl --user start allinone-daemon.service`."
            )
        refreshed = await ipc.call("refresh_route", timeout=5.0)
        route = refreshed.get("route")
        if not route:
            raise click.ClickException(
                "Galaxy S24 is unreachable on USB, Wi-Fi/Hotspot, and WireGuard."
            )
        click.echo(
            f"Active route: {route['label']} "
            f"({route['host']}:{route['port']}, {route['latency_ms']} ms)"
        )

        cfg = device.config
        if use_rclone:
            res = await mount_rclone(cfg.proxy_host, cfg.proxy_port, Path(cfg.symlink_path))
        else:
            symlink = None if no_symlink else cfg.symlink_path
            res = await mount_gvfs(
                cfg.proxy_host,
                cfg.proxy_port,
                symlink_path=symlink,
                open_files=open_files,
            )

        if not res.ok:
            raise click.ClickException(res.message)
        click.echo(f"{res.message}: {res.dav_uri}")
        if res.mount_path:
            click.echo(f"Path:    {res.mount_path}")
        if res.symlink_path:
            click.echo(f"Symlink: {res.symlink_path}")

    asyncio.run(_mount())


@main.command("umount", help="Unmount the S24 WebDAV share.")
@click.option("--rclone", "use_rclone", is_flag=True, default=False, help="Unmount rclone FUSE mount.")
def umount_cmd(use_rclone: bool) -> None:
    repo = DeviceRepository()
    cfg = repo.load_config()
    host = cfg.proxy_host if cfg else "127.0.0.1"
    port = cfg.proxy_port if cfg else 18080
    symlink = cfg.symlink_path if cfg else "~/GalaxyS24"

    async def _umount() -> None:
        if use_rclone:
            res = await umount_rclone(Path(symlink))
        else:
            res = await umount_gvfs(host, port, symlink_path=symlink)
        if not res.ok:
            raise click.ClickException(res.message)
        click.echo(res.message)

    asyncio.run(_umount())


@main.command("poke", help="Tell running daemon to immediately re-evaluate routes (used by udev).")
def poke_cmd() -> None:
    async def _poke() -> None:
        ipc = DaemonIpcClient()
        if not await ipc.is_running():
            return
        res = await ipc.call("refresh_route", timeout=4.0)
        route = res.get("route")
        if route:
            click.echo(f"Active route: {route['label']} ({route['host']}:{route['port']})")
        else:
            click.echo("No route currently reachable.")

    asyncio.run(_poke())


@main.command("clip", help="Push/pull shared clipboard text with Galaxy S24 over WSS.")
@click.argument("text", required=False, default=None)
@click.option("--pull", is_flag=True, default=False, help="Request latest clipboard from S24.")
@click.option("--history", is_flag=True, default=False, help="Show recent synced clipboard items.")
@click.option(
    "--sensitive",
    is_flag=True,
    default=False,
    help="Mark payload as sensitive (Android 16 EXTRA_IS_SENSITIVE).",
)
def clip_cmd(text: str | None, pull: bool, history: bool, sensitive: bool) -> None:
    async def _run() -> None:
        ipc = DaemonIpcClient()
        if not await ipc.is_running():
            raise click.ClickException(
                "allinone-daemon is not running. Start it with `systemctl --user start allinone-daemon.service`."
            )

        if history:
            res = await ipc.call("clip_history", timeout=3.0)
            items = res.get("items") or []
            if not items:
                click.echo("Clipboard sync history is empty.")
                return
            for item in items:
                arrow = "<-" if item["direction"] == "incoming" else "->"
                preview = "••••••" if item.get("sensitive") else item["text"].replace("\n", " ")[:80]
                click.echo(f"[{arrow}] {preview}")
            return

        if pull:
            res = await ipc.call("clip_pull", timeout=3.0)
            if not res.get("requested"):
                raise click.ClickException("WSS /ws is not currently connected to S24.")
            click.echo("Requested latest clipboard from Galaxy S24.")
            return

        payload_text = text
        if payload_text is None:
            if not sys.stdin.isatty():
                payload_text = sys.stdin.read()
            else:
                from .clipboard import WaylandClipboardAdapter

                payload_text = await WaylandClipboardAdapter().read_text()

        if not payload_text:
            raise click.ClickException("No text provided and Wayland clipboard is empty.")

        res = await ipc.call(
            "clip_push",
            {"text": payload_text, "sensitive": sensitive},
            timeout=3.0,
        )
        if not res.get("sent"):
            raise click.ClickException("WSS /ws is not currently connected to S24.")
        click.echo(f"Sent {len(payload_text)} chars to Galaxy S24 clipboard.")

    asyncio.run(_run())


@main.command("shares", help="Show recent links, text, and files received from Galaxy S24.")
@click.option("--json", "as_json", is_flag=True, default=False, help="Output JSON.")
def shares_cmd(as_json: bool) -> None:
    async def _run() -> dict[str, Any]:
        ipc = DaemonIpcClient()
        if not await ipc.is_running():
            raise click.ClickException("allinone-daemon is not running.")
        return await ipc.call("share_history", timeout=3.0)

    data = asyncio.run(_run())
    if as_json:
        click.echo(json.dumps(data, indent=2))
        return
    click.echo(f"Downloads directory: {data.get('downloads_dir')}")
    items = data.get("items") or []
    if not items:
        click.echo("No shared items received yet.")
        return
    for item in items:
        loc = f" -> {item['local_path']}" if item.get("local_path") else ""
        click.echo(f"[{item['kind'].upper():<4}] {item['title']} ({item['detail']}){loc}")


@main.command("ring", help="Ring Galaxy S24 at full alarm volume (Find My Phone).")
@click.option("--stop", is_flag=True, default=False, help="Stop an active Find My Phone alarm.")
@click.option(
    "--duration",
    type=click.IntRange(5, 120),
    default=30,
    show_default=True,
    help="Alarm duration in seconds.",
)
def ring_cmd(stop: bool, duration: int) -> None:
    async def _run() -> dict[str, Any]:
        ipc = DaemonIpcClient()
        if await ipc.is_running():
            return await ipc.call(
                "ring", {"stop": stop, "duration_sec": duration}, timeout=5.0
            )
        repo = DeviceRepository()
        device = repo.load_device()
        if device is None:
            raise click.ClickException("Not paired yet. Run `allinone pair` first.")
        rm = RouteManager(device, repository=repo)
        return await trigger_phone_ring(rm, stop=stop, duration_sec=duration)

    try:
        res = asyncio.run(_run())
    except Exception as exc:
        raise click.ClickException(str(exc)) from exc

    if stop or not res.get("ringing", True):
        click.echo("Find My Phone alarm stopped on Galaxy S24.")
    else:
        click.echo(
            f"Ringing Galaxy S24 for {res.get('duration_sec', duration)}s "
            "(run `allinone ring --stop` to silence)."
        )


@main.command("telemetry", help="Show local Fedora/ASUS ROG telemetry (and optionally push to S24).")
@click.option("--json", "as_json", is_flag=True, default=False, help="Output JSON.")
@click.option("--push", is_flag=True, default=False, help="Push snapshot to S24 over running daemon.")
def telemetry_cmd(as_json: bool, push: bool) -> None:
    async def _run() -> dict[str, Any]:
        ipc = DaemonIpcClient()
        if await ipc.is_running():
            return await ipc.call("telemetry", {"push": push}, timeout=5.0)
        snap = await LinuxAsusTelemetryBackend().collect()
        return snap.to_dict()

    data = asyncio.run(_run())
    if as_json:
        click.echo(json.dumps(data, indent=2))
        return

    chg = "charging" if data.get("is_charging") else "discharging"
    click.echo(f"Host:         {data.get('host')} ({data.get('platform')})")
    click.echo(
        f"Battery:      {data.get('battery_percent')}% ({chg}) | "
        f"Limit: {data.get('charge_limit_percent') or 'n/a'}%"
    )
    click.echo(
        f"Thermals:     CPU {data.get('cpu_temp_c') or 'n/a'}°C | "
        f"Fan {data.get('fan_rpm') if data.get('fan_rpm') is not None else 'n/a'} RPM"
    )
    click.echo(
        f"ASUS / GPU:   Profile {data.get('power_profile') or 'n/a'} | "
        f"GNOME Mode {data.get('system_power_mode') or 'n/a'} | "
        f"GPU {data.get('gpu_mode') or 'n/a'}"
    )
    click.echo(f"Uptime:       {_format_uptime(int(data.get('uptime_sec', 0)) * 1000)}")


@main.command("daemon", help="Run `allinone-daemon` in the foreground.")
@click.option("-v", "--verbose", is_flag=True, default=False, help="Enable debug logging.")
def daemon_cmd(verbose: bool) -> None:
    logging.basicConfig(
        level=logging.DEBUG if verbose else logging.INFO,
        format="%(asctime)s [%(levelname)s] %(name)s: %(message)s",
    )
    daemon = AllInOneDaemon()
    asyncio.run(daemon.run_forever())


@main.command("install-service", help="Install and enable the systemd --user daemon service.")
@click.option("--no-start", is_flag=True, default=False, help="Only write unit file without starting.")
def install_service_cmd(no_start: bool) -> None:
    exec_bin = shutil.which("allinone-daemon")
    if exec_bin:
        exec_start = exec_bin
    else:
        exec_start = f"{sys.executable} -m allinone_gnome.daemon"

    unit_dir = Path.home() / ".config" / "systemd" / "user"
    unit_dir.mkdir(parents=True, exist_ok=True)
    unit_path = unit_dir / "allinone-daemon.service"

    src_dir = Path(__file__).resolve().parents[1]
    env_line = (
        f"Environment=PYTHONPATH={src_dir}\n" if not exec_bin else ""
    )

    unit_content = (
        "[Unit]\n"
        "Description=AllInOne Android Bridge Companion Daemon\n"
        "PartOf=graphical-session.target\n"
        "After=graphical-session.target network-online.target\n"
        "Wants=network-online.target\n"
        "\n"
        "[Service]\n"
        "Type=simple\n"
        f"{env_line}"
        f"ExecStart={exec_start}\n"
        "Restart=on-failure\n"
        "RestartSec=3\n"
        "\n"
        "[Install]\n"
        "WantedBy=graphical-session.target\n"
    )
    unit_path.write_text(unit_content, encoding="utf-8")
    click.echo(f"Wrote {unit_path}")

    if not no_start and shutil.which("systemctl"):
        # Disable first so legacy default.target.wants symlinks are cleanly migrated.
        subprocess.run(
            ["systemctl", "--user", "disable", "allinone-daemon.service"],
            check=False,
            stdout=subprocess.DEVNULL,
            stderr=subprocess.DEVNULL,
        )
        subprocess.run(["systemctl", "--user", "daemon-reload"], check=False)
        subprocess.run(
            ["systemctl", "--user", "enable", "allinone-daemon.service"],
            check=False,
        )
        subprocess.run(
            ["systemctl", "--user", "restart", "allinone-daemon.service"],
            check=False,
        )
        click.echo("Enabled and started allinone-daemon.service")

    repo_rules = Path(__file__).resolve().parents[2] / "packaging" / "99-allinone-samsung.rules"
    if repo_rules.exists():
        click.echo("\nOptional USB auto-switch udev rule (Samsung S24):")
        click.echo(f"  sudo cp {repo_rules} /etc/udev/rules.d/")
        click.echo("  sudo udevadm control --reload-rules")


@main.command("gui", help="Launch the native GTK4 + Libadwaita desktop application.")
def gui_cmd() -> None:
    from .gui.app import main as gui_main

    raise SystemExit(gui_main(["allinone-gui"]))


@main.command(
    "install-desktop",
    help="Install the GNOME application launcher (.desktop) and icon into ~/.local/share.",
)
def install_desktop_cmd() -> None:
    packaging_dir = Path(__file__).resolve().parents[2] / "packaging"
    src_svg = packaging_dir / "org.froonn.AllInOne.svg"

    exec_bin = shutil.which("allinone-gui")
    if not exec_bin:
        candidate = Path.home() / ".local" / "bin" / "allinone-gui"
        exec_bin = str(candidate) if candidate.exists() else f"{sys.executable} -m allinone_gnome.gui.app"

    apps_dir = Path.home() / ".local" / "share" / "applications"
    icons_dir = Path.home() / ".local" / "share" / "icons" / "hicolor" / "scalable" / "apps"
    apps_dir.mkdir(parents=True, exist_ok=True)
    icons_dir.mkdir(parents=True, exist_ok=True)

    desktop_path = apps_dir / "org.froonn.AllInOne.desktop"
    desktop_content = (
        "[Desktop Entry]\n"
        "Type=Application\n"
        "Name=AllInOne\n"
        "GenericName=Galaxy S24 Companion\n"
        "Comment=Сетевой диск, буфер обмена, Share, звонки/DND, пульт и телеметрия для Galaxy S24\n"
        "Icon=org.froonn.AllInOne\n"
        f"Exec={exec_bin}\n"
        "Terminal=false\n"
        "Categories=Utility;Network;GTK;GNOME;\n"
        "Keywords=Android;Galaxy;S24;WebDAV;Clipboard;Share;Bridge;\n"
        "StartupNotify=true\n"
        "StartupWMClass=org.froonn.AllInOne\n"
    )
    desktop_path.write_text(desktop_content, encoding="utf-8")
    click.echo(f"Wrote {desktop_path}")

    if src_svg.exists():
        icon_dest = icons_dir / "org.froonn.AllInOne.svg"
        shutil.copy2(src_svg, icon_dest)
        click.echo(f"Installed icon {icon_dest}")

    if shutil.which("update-desktop-database"):
        subprocess.run(["update-desktop-database", str(apps_dir)], check=False)
    if shutil.which("gtk-update-icon-cache"):
        subprocess.run(
            ["gtk-update-icon-cache", "-q", "-t", "-f", str(Path.home() / ".local" / "share" / "icons" / "hicolor")],
            check=False,
        )
    click.echo("AllInOne is now available in the GNOME application menu.")
