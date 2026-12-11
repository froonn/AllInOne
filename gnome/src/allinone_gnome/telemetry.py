"""Laptop hardware telemetry and whitelisted ASUS ROG power control (Module 8)."""

from __future__ import annotations

import asyncio
import logging
import re
import shutil
import socket
from dataclasses import asdict, dataclass
from pathlib import Path
from typing import Any, Protocol

from .ws_client import SendEnvelopeFn, WsEnvelope

LOGGER = logging.getLogger(__name__)

TYPE_STATUS_TELEMETRY = "status.telemetry"
TYPE_STATUS_REQUEST = "status.request"
TYPE_POWER_COMMAND = "power.command"
TYPE_POWER_ACK = "power.ack"

ALLOWED_PROFILES = frozenset({"Quiet", "Balanced", "Performance"})
ALLOWED_SYSTEM_POWER_MODES = frozenset({"power-saver", "balanced", "performance"})
ALLOWED_CHARGE_LIMITS = frozenset({60, 80, 100})
ALLOWED_GPU_MODES = frozenset({"Integrated", "Hybrid"})

PROFILE_TO_SYSTEM_MODE: dict[str, str] = {
    "Quiet": "power-saver",
    "Balanced": "balanced",
    "Performance": "performance",
}
SYSTEM_MODE_TO_PROFILE: dict[str, str] = {
    "power-saver": "Quiet",
    "balanced": "Balanced",
    "performance": "Performance",
}

_POWER_PROFILES_BUS_TARGETS = (
    (
        "org.freedesktop.UPower.PowerProfiles",
        "/org/freedesktop/UPower/PowerProfiles",
        "org.freedesktop.UPower.PowerProfiles",
    ),
    (
        "net.hadess.PowerProfiles",
        "/net/hadess/PowerProfiles",
        "net.hadess.PowerProfiles",
    ),
)

_ACTIVE_PROFILE_RE = re.compile(r"Active profile(?:\s+is)?\s*:?\s*(\w+)", re.IGNORECASE)
_CHARGE_LIMIT_RE = re.compile(r"(\d{2,3})\s*%")


@dataclass(frozen=True, slots=True)
class LaptopTelemetrySnapshot:
    host: str
    platform: str
    battery_percent: int
    is_charging: bool
    cpu_temp_c: int | None
    fan_rpm: int | None
    power_profile: str | None
    gpu_mode: str | None
    charge_limit_percent: int | None
    uptime_sec: int
    system_power_mode: str | None = None

    def to_payload(self) -> dict[str, Any]:
        payload: dict[str, Any] = {
            "host": self.host,
            "platform": self.platform,
            "battery_percent": self.battery_percent,
            "is_charging": self.is_charging,
            "uptime_sec": self.uptime_sec,
        }
        if self.cpu_temp_c is not None:
            payload["cpu_temp_c"] = self.cpu_temp_c
        if self.fan_rpm is not None:
            payload["fan_rpm"] = self.fan_rpm
        if self.power_profile is not None:
            payload["power_profile"] = self.power_profile
        if self.system_power_mode is not None:
            payload["system_power_mode"] = self.system_power_mode
        if self.gpu_mode is not None:
            payload["gpu_mode"] = self.gpu_mode
        if self.charge_limit_percent is not None:
            payload["charge_limit_percent"] = self.charge_limit_percent
        return payload

    def to_dict(self) -> dict[str, Any]:
        return asdict(self)


def parse_asusctl_profile(output: str) -> str | None:
    match = _ACTIVE_PROFILE_RE.search(output)
    if not match:
        return None
    raw = match.group(1).strip().lower()
    for allowed in ALLOWED_PROFILES:
        if allowed.lower() == raw:
            return allowed
    return None


def parse_asusctl_battery_limit(output: str) -> int | None:
    match = _CHARGE_LIMIT_RE.search(output)
    if not match:
        return None
    val = int(match.group(1))
    return val if 20 <= val <= 100 else None


def parse_supergfxctl_mode(output: str) -> str | None:
    for line in output.splitlines():
        token = line.strip()
        for allowed in ALLOWED_GPU_MODES:
            if token.lower() == allowed.lower():
                return allowed
    return None


def _read_text(path: Path) -> str | None:
    try:
        return path.read_text(encoding="utf-8", errors="replace").strip()
    except OSError:
        return None


def _read_int(path: Path) -> int | None:
    raw = _read_text(path)
    if raw is None:
        return None
    try:
        return int(raw)
    except ValueError:
        return None


def read_sysfs_battery(
    power_supply_dir: Path = Path("/sys/class/power_supply"),
) -> tuple[int, bool, int | None]:
    """Return (battery_percent, is_charging, charge_limit_percent) from sysfs."""
    if not power_supply_dir.is_dir():
        return 0, False, None

    ac_online = False
    battery_dir: Path | None = None
    for entry in sorted(power_supply_dir.iterdir()):
        kind = _read_text(entry / "type")
        if kind == "Mains":
            if _read_int(entry / "online") == 1:
                ac_online = True
        elif kind == "Battery" and battery_dir is None:
            battery_dir = entry

    if battery_dir is None:
        return 100 if ac_online else 0, ac_online, None

    capacity = _read_int(battery_dir / "capacity")
    status = (_read_text(battery_dir / "status") or "").lower()
    limit = _read_int(battery_dir / "charge_control_end_threshold")

    is_charging = status == "charging" or (status == "full" and ac_online)
    pct = max(0, min(100, capacity if capacity is not None else 0))
    return pct, is_charging, limit


def read_sysfs_cpu_temp(hwmon_dir: Path = Path("/sys/class/hwmon")) -> int | None:
    """Read CPU temperature in Celsius from Linux hwmon (coretemp/k10temp/zenpower/acpitz)."""
    if not hwmon_dir.is_dir():
        return None

    preferred_order = ("coretemp", "k10temp", "zenpower", "acpitz")
    by_name: dict[str, Path] = {}
    for entry in sorted(hwmon_dir.iterdir()):
        name = _read_text(entry / "name")
        if name and name not in by_name:
            by_name[name] = entry

    for driver in preferred_order:
        dev = by_name.get(driver)
        if dev is None:
            continue
        # Prefer labeled Package / Tctl / Tdie sensor if present
        temps: list[int] = []
        package_temp: int | None = None
        for temp_file in sorted(dev.glob("temp*_input")):
            milli = _read_int(temp_file)
            if milli is None or milli <= 0:
                continue
            celsius = round(milli / 1000.0)
            label_file = temp_file.with_name(temp_file.name.replace("_input", "_label"))
            label = (_read_text(label_file) or "").lower()
            if any(tok in label for tok in ("package", "tctl", "tdie")):
                package_temp = celsius
                break
            temps.append(celsius)
        if package_temp is not None:
            return package_temp
        if temps:
            return max(temps)
    return None


def read_sysfs_fan_rpm(hwmon_dir: Path = Path("/sys/class/hwmon")) -> int | None:
    """Read maximum fan RPM from Linux hwmon (preferring `asus` / `asus-ec-sensors`)."""
    if not hwmon_dir.is_dir():
        return None

    asus_rpms: list[int] = []
    other_rpms: list[int] = []
    for entry in sorted(hwmon_dir.iterdir()):
        name = (_read_text(entry / "name") or "").lower()
        rpms: list[int] = []
        for fan_file in sorted(entry.glob("fan*_input")):
            val = _read_int(fan_file)
            if val is not None and val >= 0:
                rpms.append(val)
        if not rpms:
            continue
        if "asus" in name:
            asus_rpms.extend(rpms)
        else:
            other_rpms.extend(rpms)

    if asus_rpms:
        return max(asus_rpms)
    if other_rpms:
        return max(other_rpms)
    return None


def read_proc_uptime(uptime_path: Path = Path("/proc/uptime")) -> int:
    raw = _read_text(uptime_path)
    if not raw:
        return 0
    try:
        return max(0, int(float(raw.split()[0])))
    except (ValueError, IndexError):
        return 0


class TelemetryBackend(Protocol):
    """Abstract hardware telemetry + power control backend (mockable in tests)."""

    async def collect(self) -> LaptopTelemetrySnapshot: ...

    async def set_profile(self, profile: str) -> bool: ...

    async def set_system_power_mode(self, mode: str) -> bool: ...

    async def set_charge_limit(self, limit_percent: int) -> bool: ...

    async def set_gpu_mode(self, mode: str) -> bool: ...


def _read_dbus_system_power_mode_sync() -> str | None:
    try:
        import gi

        gi.require_version("Gio", "2.0")
        from gi.repository import Gio, GLib

        bus = Gio.bus_get_sync(Gio.BusType.SYSTEM, None)
        for svc, path, iface in _POWER_PROFILES_BUS_TARGETS:
            try:
                res = bus.call_sync(
                    svc,
                    path,
                    "org.freedesktop.DBus.Properties",
                    "Get",
                    GLib.Variant("(ss)", (iface, "ActiveProfile")),
                    None,
                    Gio.DBusCallFlags.NONE,
                    1500,
                    None,
                )
                val = str(res.unpack()[0]).strip().lower()
                if val in ALLOWED_SYSTEM_POWER_MODES:
                    return val
            except Exception:
                continue
    except Exception:
        return None
    return None


def _set_dbus_system_power_mode_sync(mode: str) -> bool:
    if mode not in ALLOWED_SYSTEM_POWER_MODES:
        return False
    try:
        import gi

        gi.require_version("Gio", "2.0")
        from gi.repository import Gio, GLib

        bus = Gio.bus_get_sync(Gio.BusType.SYSTEM, None)
        for svc, path, iface in _POWER_PROFILES_BUS_TARGETS:
            try:
                bus.call_sync(
                    svc,
                    path,
                    "org.freedesktop.DBus.Properties",
                    "Set",
                    GLib.Variant("(ssv)", (iface, "ActiveProfile", GLib.Variant("s", mode))),
                    None,
                    Gio.DBusCallFlags.NONE,
                    2000,
                    None,
                )
                return True
            except Exception:
                continue
    except Exception as exc:
        LOGGER.debug("Failed to set GNOME Power Mode via D-Bus: %s", exc)
    return False


class LinuxAsusTelemetryBackend:
    """Reads Fedora Linux sysfs + `asusctl` v6 / `supergfxctl` and applies whitelisted commands."""

    def __init__(
        self,
        *,
        host_label: str | None = None,
        power_supply_dir: Path = Path("/sys/class/power_supply"),
        hwmon_dir: Path = Path("/sys/class/hwmon"),
    ) -> None:
        self._host = host_label or socket.gethostname() or "Fedora Laptop"
        self._power_supply_dir = power_supply_dir
        self._hwmon_dir = hwmon_dir
        self._asusctl = shutil.which("asusctl")
        self._supergfxctl = shutil.which("supergfxctl")

    async def _run_cmd(self, args: list[str], *, timeout: float = 3.0) -> tuple[int, str]:
        proc = await asyncio.create_subprocess_exec(
            *args,
            stdout=asyncio.subprocess.PIPE,
            stderr=asyncio.subprocess.STDOUT,
        )
        try:
            out_b, _ = await asyncio.wait_for(proc.communicate(), timeout=timeout)
        except asyncio.TimeoutError:
            proc.kill()
            await proc.wait()
            return 124, ""
        return proc.returncode or 0, out_b.decode("utf-8", errors="replace")

    async def collect(self) -> LaptopTelemetrySnapshot:
        battery_pct, is_charging, charge_limit = read_sysfs_battery(self._power_supply_dir)
        cpu_temp = read_sysfs_cpu_temp(self._hwmon_dir)
        fan_rpm = read_sysfs_fan_rpm(self._hwmon_dir)
        uptime_sec = read_proc_uptime()

        profile: str | None = None
        if self._asusctl:
            code, out = await self._run_cmd([self._asusctl, "profile", "get"])
            if code == 0:
                profile = parse_asusctl_profile(out)
            if charge_limit is None:
                code_b, out_b = await self._run_cmd([self._asusctl, "battery", "info"])
                if code_b == 0:
                    charge_limit = parse_asusctl_battery_limit(out_b)

        gpu_mode: str | None = None
        if self._supergfxctl:
            code_g, out_g = await self._run_cmd([self._supergfxctl, "-g"])
            if code_g == 0:
                gpu_mode = parse_supergfxctl_mode(out_g)

        system_power_mode = await asyncio.to_thread(_read_dbus_system_power_mode_sync)

        return LaptopTelemetrySnapshot(
            host=self._host,
            platform="linux",
            battery_percent=battery_pct,
            is_charging=is_charging,
            cpu_temp_c=cpu_temp,
            fan_rpm=fan_rpm,
            power_profile=profile,
            system_power_mode=system_power_mode,
            gpu_mode=gpu_mode,
            charge_limit_percent=charge_limit,
            uptime_sec=uptime_sec,
        )

    async def set_profile(self, profile: str) -> bool:
        if profile not in ALLOWED_PROFILES or not self._asusctl:
            return False
        code, _ = await self._run_cmd([self._asusctl, "profile", "set", profile], timeout=4.0)
        return code == 0

    async def set_system_power_mode(self, mode: str) -> bool:
        if mode not in ALLOWED_SYSTEM_POWER_MODES:
            return False
        return await asyncio.to_thread(_set_dbus_system_power_mode_sync, mode)

    async def set_charge_limit(self, limit_percent: int) -> bool:
        if limit_percent not in ALLOWED_CHARGE_LIMITS or not self._asusctl:
            return False
        code, _ = await self._run_cmd(
            [self._asusctl, "battery", "limit", str(limit_percent)], timeout=4.0
        )
        return code == 0

    async def set_gpu_mode(self, mode: str) -> bool:
        if mode not in ALLOWED_GPU_MODES or not self._supergfxctl:
            return False
        code, _ = await self._run_cmd([self._supergfxctl, "-m", mode], timeout=8.0)
        return code == 0


class StatusPowerService:
    """Pushes periodic `status.telemetry` and handles `status.request` / `power.command`."""

    def __init__(
        self,
        backend: TelemetryBackend | None = None,
        *,
        interval_sec: float = 30.0,
        mode_settle_sec: float = 0.25,
        background_commands: bool = False,
    ) -> None:
        self._backend = backend or LinuxAsusTelemetryBackend()
        self._interval = interval_sec
        self._mode_settle_sec = max(0.0, mode_settle_sec)
        self._background_commands = background_commands
        self._last_snapshot: LaptopTelemetrySnapshot | None = None
        self._task: asyncio.Task[None] | None = None
        self._stop_event = asyncio.Event()
        self._cmd_lock = asyncio.Lock()
        self._bg_tasks: set[asyncio.Task[None]] = set()
        self._latest_seq: dict[str, int] = {
            "profile": 0,
            "system_power_mode": 0,
            "charge_limit": 0,
            "gpu_mode": 0,
        }

    @property
    def handled_prefixes(self) -> tuple[str, ...]:
        return ("status.", "power.")

    @property
    def last_snapshot(self) -> LaptopTelemetrySnapshot | None:
        return self._last_snapshot

    async def collect_snapshot(self) -> LaptopTelemetrySnapshot:
        snap = await self._backend.collect()
        self._last_snapshot = snap
        return snap

    async def push_telemetry(self, send: SendEnvelopeFn) -> LaptopTelemetrySnapshot:
        snap = await self.collect_snapshot()
        await send(TYPE_STATUS_TELEMETRY, snap.to_payload())
        return snap

    async def start_publisher(self, send: SendEnvelopeFn) -> None:
        if self._task is not None:
            return
        self._stop_event.clear()

        async def _loop() -> None:
            while not self._stop_event.is_set():
                try:
                    if not self._cmd_lock.locked():
                        await self.push_telemetry(send)
                except Exception as exc:
                    LOGGER.debug("Periodic telemetry push failed: %s", exc)
                try:
                    await asyncio.wait_for(self._stop_event.wait(), timeout=self._interval)
                except asyncio.TimeoutError:
                    pass

        self._task = asyncio.create_task(_loop())

    async def stop_publisher(self) -> None:
        self._stop_event.set()
        if self._task is not None:
            self._task.cancel()
            try:
                await self._task
            except asyncio.CancelledError:
                pass
            self._task = None
        for bg in list(self._bg_tasks):
            bg.cancel()
        self._bg_tasks.clear()

    async def on_message(
        self,
        envelope: WsEnvelope,
        send: SendEnvelopeFn,
    ) -> None:
        if envelope.type == TYPE_STATUS_REQUEST:
            await self.push_telemetry(send)
            return

        if envelope.type == TYPE_POWER_COMMAND:
            kind, value, sync_modes, cmd_id, tracked_axes = self._register_power_command(envelope)
            if self._background_commands:
                task = asyncio.create_task(
                    self._execute_power_command(
                        envelope.id, kind, value, sync_modes, cmd_id, tracked_axes, send
                    )
                )
                self._bg_tasks.add(task)
                task.add_done_callback(self._bg_tasks.discard)
            else:
                await self._execute_power_command(
                    envelope.id, kind, value, sync_modes, cmd_id, tracked_axes, send
                )

    async def _settle(self) -> None:
        if self._mode_settle_sec > 0:
            await asyncio.sleep(self._mode_settle_sec)

    async def _converge_power_modes(
        self,
        *,
        target_profile: str | None,
        target_mode: str | None,
    ) -> bool:
        """Apply (target_profile, target_mode) deterministically despite tuned-ppd/asusd cross-talk.

        On Fedora with `tuned-ppd` + `asusd`, both daemons share `/sys/firmware/acpi/platform_profile`:
        - Switching `tuned` profiles temporarily writes `balanced` during teardown, which can cause
          `tuned-ppd`'s inotify monitor to bounce `performance -> power-saver` back to `balanced`.
        - Writing `platform_profile` via `asusctl` can sometimes cross-trigger `tuned-ppd` depending
          on kernel notify timing (> 0.1s), and `tuned-ppd` ignores `quiet` altogether.

        Converging `system_power_mode` first (with one settle+retry if it bounced) and then
        converging `power_profile` (preserving `target_mode` if it drifted) guarantees both
        synchronized and strictly separate modes behave predictably.
        """
        applied_any = False

        if target_mode is not None:
            cur = await self._backend.collect()
            if cur.system_power_mode != target_mode:
                if await self._backend.set_system_power_mode(target_mode):
                    applied_any = True
                await self._settle()
                cur = await self._backend.collect()
                if cur.system_power_mode != target_mode:
                    if await self._backend.set_system_power_mode(target_mode):
                        applied_any = True
                    await self._settle()
            else:
                applied_any = True

        if target_profile is not None:
            cur = await self._backend.collect()
            if cur.power_profile != target_profile:
                if await self._backend.set_profile(target_profile):
                    applied_any = True
                await self._settle()
            else:
                applied_any = True

            # Verify GNOME mode did not drift after asusctl touched platform_profile
            if target_mode is not None:
                cur = await self._backend.collect()
                if cur.system_power_mode != target_mode:
                    await self._backend.set_system_power_mode(target_mode)
                    await self._settle()
                    cur = await self._backend.collect()
                    if cur.power_profile != target_profile:
                        await self._backend.set_profile(target_profile)
                        await self._settle()

        return applied_any

    def _register_power_command(
        self,
        envelope: WsEnvelope,
    ) -> tuple[str, Any, bool | None, str | None, dict[str, int]]:
        kind = str(envelope.payload.get("kind") or "").strip().lower()
        value = envelope.payload.get("value")
        raw_sync = envelope.payload.get("sync_modes")
        sync_modes: bool | None = raw_sync if isinstance(raw_sync, bool) else None
        raw_cmd_id = envelope.payload.get("cmd_id")
        cmd_id: str | None = (
            raw_cmd_id.strip() if isinstance(raw_cmd_id, str) and raw_cmd_id.strip() else None
        )

        # Record latest sequence BEFORE waiting on _cmd_lock so obsolete rapid taps are skipped
        tracked_axes: dict[str, int] = {}
        if kind == "profile":
            self._latest_seq["profile"] += 1
            tracked_axes["profile"] = self._latest_seq["profile"]
            if sync_modes is True:
                self._latest_seq["system_power_mode"] += 1
                tracked_axes["system_power_mode"] = self._latest_seq["system_power_mode"]
        elif kind == "system_power_mode":
            self._latest_seq["system_power_mode"] += 1
            tracked_axes["system_power_mode"] = self._latest_seq["system_power_mode"]
            if sync_modes is True:
                self._latest_seq["profile"] += 1
                tracked_axes["profile"] = self._latest_seq["profile"]
        elif kind in ("charge_limit", "gpu_mode"):
            self._latest_seq[kind] += 1
            tracked_axes[kind] = self._latest_seq[kind]

        return kind, value, sync_modes, cmd_id, tracked_axes

    async def _execute_power_command(
        self,
        envelope_id: str,
        kind: str,
        value: Any,
        sync_modes: bool | None,
        cmd_id: str | None,
        tracked_axes: dict[str, int],
        send: SendEnvelopeFn,
    ) -> None:
        async with self._cmd_lock:
            if any(self._latest_seq[axis] > seq for axis, seq in tracked_axes.items()):
                LOGGER.debug(
                    "Skipping superseded power.command kind=%r value=%r cmd_id=%r",
                    kind,
                    value,
                    cmd_id,
                )
                return

            applied = False

            if kind == "profile" and isinstance(value, str) and value in ALLOWED_PROFILES:
                if sync_modes is True:
                    applied = await self._converge_power_modes(
                        target_profile=value,
                        target_mode=PROFILE_TO_SYSTEM_MODE[value],
                    )
                elif sync_modes is False:
                    cur = await self._backend.collect()
                    applied = await self._converge_power_modes(
                        target_profile=value,
                        target_mode=cur.system_power_mode,
                    )
                else:
                    applied = await self._backend.set_profile(value)
            elif (
                kind == "system_power_mode"
                and isinstance(value, str)
                and value.strip().lower() in ALLOWED_SYSTEM_POWER_MODES
            ):
                norm_mode = value.strip().lower()
                if sync_modes is True:
                    applied = await self._converge_power_modes(
                        target_profile=SYSTEM_MODE_TO_PROFILE[norm_mode],
                        target_mode=norm_mode,
                    )
                elif sync_modes is False:
                    cur = await self._backend.collect()
                    applied = await self._converge_power_modes(
                        target_profile=cur.power_profile,
                        target_mode=norm_mode,
                    )
                else:
                    applied = await self._backend.set_system_power_mode(norm_mode)
            elif kind == "charge_limit":
                try:
                    limit = int(value) if value is not None else -1
                except (TypeError, ValueError):
                    limit = -1
                if limit in ALLOWED_CHARGE_LIMITS:
                    applied = await self._backend.set_charge_limit(limit)
            elif kind == "gpu_mode" and isinstance(value, str) and value in ALLOWED_GPU_MODES:
                applied = await self._backend.set_gpu_mode(value)
            else:
                LOGGER.warning("Rejected non-whitelisted power.command: kind=%r value=%r", kind, value)

            # If a newer command arrived while this one was executing, skip pushing stale telemetry
            superseded_after = any(
                self._latest_seq[axis] > seq for axis, seq in tracked_axes.items()
            )
            if applied and not superseded_after:
                await self.push_telemetry(send)

            ack_payload: dict[str, Any] = {
                "reply_to": envelope_id,
                "applied": applied,
                "kind": kind,
                "value": value,
            }
            if cmd_id is not None:
                ack_payload["cmd_id"] = cmd_id
            await send(TYPE_POWER_ACK, ack_payload)
