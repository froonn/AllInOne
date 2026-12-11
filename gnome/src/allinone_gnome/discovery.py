"""Route discovery helpers for Fedora Linux / GNOME (ADB, Default Gateway, Avahi)."""

from __future__ import annotations

import asyncio
import ipaddress
import logging
import re
import shutil
from typing import Protocol

from .models import RouteCandidate, RouteKind

LOGGER = logging.getLogger(__name__)

_DEFAULT_GW_RE = re.compile(r"\bvia\s+([0-9]+\.[0-9]+\.[0-9]+\.[0-9]+)\b")


async def _run_command(args: list[str], *, timeout: float = 1.5) -> tuple[int, str, str]:
    proc = await asyncio.create_subprocess_exec(
        *args,
        stdout=asyncio.subprocess.PIPE,
        stderr=asyncio.subprocess.PIPE,
    )
    try:
        stdout_b, stderr_b = await asyncio.wait_for(proc.communicate(), timeout=timeout)
    except asyncio.TimeoutError:
        proc.kill()
        try:
            await proc.wait()
        except Exception:
            pass
        return 124, "", "timeout"
    return (
        proc.returncode or 0,
        stdout_b.decode("utf-8", errors="replace"),
        stderr_b.decode("utf-8", errors="replace"),
    )


def parse_adb_devices(output: str) -> list[str]:
    """Extract online ADB serials (state == 'device') from `adb devices` output."""
    serials: list[str] = []
    for line in output.splitlines():
        line = line.strip()
        if not line or line.startswith("List of devices"):
            continue
        parts = line.split()
        if len(parts) >= 2 and parts[1] == "device":
            serials.append(parts[0])
    return serials


def parse_default_gateways(output: str) -> list[str]:
    """Extract private IPv4 default gateway addresses from `ip -4 route show default`."""
    gateways: list[str] = []
    for line in output.splitlines():
        match = _DEFAULT_GW_RE.search(line)
        if not match:
            continue
        ip_str = match.group(1)
        try:
            ip_obj = ipaddress.IPv4Address(ip_str)
        except ValueError:
            continue
        if ip_obj.is_private and not ip_obj.is_loopback:
            if ip_str not in gateways:
                gateways.append(ip_str)
    return gateways


def parse_avahi_browse(
    output: str,
    *,
    expected_fp_prefix: str | None = None,
) -> list[RouteCandidate]:
    """Parse `avahi-browse -rtpk _allinone._tcp` semicolon-delimited output."""
    candidates: list[RouteCandidate] = []
    seen: set[tuple[str, int]] = set()
    fp_target = expected_fp_prefix.lower() if expected_fp_prefix else None

    for line in output.splitlines():
        if not line.startswith("="):
            continue
        fields = line.split(";")
        # Format: =;iface;protocol;name;type;domain;hostname;address;port;txt
        if len(fields) < 10:
            continue
        proto = fields[2].strip()
        address = fields[7].strip()
        port_raw = fields[8].strip()
        txt_raw = fields[9].strip()

        if proto != "IPv4" or not address:
            continue
        try:
            port = int(port_raw)
        except ValueError:
            continue

        # Parse TXT records like: "v=1" "device=Galaxy S24" "fp=abcdef0123456789"
        txt_fp: str | None = None
        for token in re.findall(r'"([^"]*)"', txt_raw):
            if token.startswith("fp="):
                txt_fp = token[3:].strip().lower()

        if fp_target and txt_fp and not txt_fp.startswith(fp_target[: len(txt_fp)]):
            continue

        key = (address, port)
        if key not in seen:
            seen.add(key)
            candidates.append(
                RouteCandidate(
                    kind=RouteKind.LOCAL_WIFI,
                    host=address,
                    port=port,
                    source="avahi",
                )
            )
    return candidates


class RouteDiscoverer(Protocol):
    """Protocol for pluggable route discovery (mockable in tests)."""

    async def ensure_usb_forward(
        self, remote_port: int, local_port: int
    ) -> RouteCandidate | None: ...

    async def discover_gateways(self, remote_port: int) -> list[RouteCandidate]: ...

    async def discover_avahi(
        self, expected_fp_prefix: str | None
    ) -> list[RouteCandidate]: ...


class LinuxRouteDiscoverer:
    """Concrete Fedora/Linux discoverer using `adb`, `ip`, and `avahi-browse`."""

    async def ensure_usb_forward(
        self, remote_port: int, local_port: int
    ) -> RouteCandidate | None:
        if not shutil.which("adb"):
            return None
        code, stdout, _ = await _run_command(["adb", "devices"], timeout=1.0)
        if code != 0:
            return None
        serials = parse_adb_devices(stdout)
        if not serials:
            return None

        # Forward the first online USB device (preferring non-TCP serials if multiple exist).
        usb_serials = [s for s in serials if ":" not in s]
        serial = usb_serials[0] if usb_serials else serials[0]
        fwd_code, _, fwd_err = await _run_command(
            ["adb", "-s", serial, "forward", f"tcp:{local_port}", f"tcp:{remote_port}"],
            timeout=1.0,
        )
        if fwd_code != 0:
            LOGGER.debug("adb forward failed for %s: %s", serial, fwd_err.strip())
            return None
        return RouteCandidate(
            kind=RouteKind.USB,
            host="127.0.0.1",
            port=local_port,
            source=f"adb:{serial}",
        )

    async def discover_gateways(self, remote_port: int) -> list[RouteCandidate]:
        if not shutil.which("ip"):
            return []
        code, stdout, _ = await _run_command(
            ["ip", "-4", "route", "show", "default"], timeout=0.5
        )
        if code != 0:
            return []
        return [
            RouteCandidate(
                kind=RouteKind.LOCAL_WIFI,
                host=gw,
                port=remote_port,
                source="gateway",
            )
            for gw in parse_default_gateways(stdout)
        ]

    async def discover_avahi(
        self, expected_fp_prefix: str | None
    ) -> list[RouteCandidate]:
        if not shutil.which("avahi-browse"):
            return []
        code, stdout, _ = await _run_command(
            ["avahi-browse", "-rtpk", "_allinone._tcp"], timeout=0.45
        )
        if code != 0 and not stdout:
            return []
        return parse_avahi_browse(stdout, expected_fp_prefix=expected_fp_prefix)
