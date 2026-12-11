"""Priority route cascade (<500ms USB -> Local Wi-Fi/Hotspot -> WireGuard)."""

from __future__ import annotations

import asyncio
import logging
import time
from typing import Callable

from .discovery import LinuxRouteDiscoverer, RouteDiscoverer
from .models import (
    ActiveRoute,
    PairedDevice,
    RouteCandidate,
    RouteKind,
    RouteProbeResult,
    route_priority,
)
from .storage import DeviceRepository
from .tls_client import BridgeApiClient

LOGGER = logging.getLogger(__name__)


class RouteManager:
    """Maintains the best verified TLS route to the paired Android device."""

    def __init__(
        self,
        device: PairedDevice,
        *,
        repository: DeviceRepository | None = None,
        discoverer: RouteDiscoverer | None = None,
        api_client: BridgeApiClient | None = None,
        usb_timeout: float = 0.35,
        local_timeout: float = 0.40,
        wg_timeout: float = 1.20,
        on_route_changed: Callable[[ActiveRoute | None], None] | None = None,
    ) -> None:
        self._device = device
        self._repository = repository
        self._discoverer = discoverer or LinuxRouteDiscoverer()
        self._api = api_client or BridgeApiClient(device)
        self._usb_timeout = usb_timeout
        self._local_timeout = local_timeout
        self._wg_timeout = wg_timeout
        self._on_route_changed = on_route_changed

        self._active: ActiveRoute | None = None
        self._lock = asyncio.Lock()

    @property
    def device(self) -> PairedDevice:
        return self._device

    @property
    def active_route(self) -> ActiveRoute | None:
        return self._active

    def _set_active(self, new_route: ActiveRoute | None) -> None:
        old = self._active
        self._active = new_route
        old_key = (old.candidate.kind, old.candidate.host, old.candidate.port) if old else None
        new_key = (
            (new_route.candidate.kind, new_route.candidate.host, new_route.candidate.port)
            if new_route
            else None
        )
        if old_key != new_key:
            LOGGER.info(
                "Active route changed: %s -> %s",
                f"{old.candidate.kind.value}://{old.candidate.authority}" if old else "none",
                (
                    f"{new_route.candidate.kind.value}://{new_route.candidate.authority} "
                    f"({new_route.latency_ms:.1f} ms)"
                    if new_route
                    else "none"
                ),
            )
            if self._on_route_changed:
                self._on_route_changed(new_route)

    async def probe_candidate(
        self, candidate: RouteCandidate, *, timeout: float
    ) -> RouteProbeResult:
        try:
            ping, latency_ms = await self._api.ping(
                candidate.host, candidate.port, timeout=timeout
            )
            if not ping.ok:
                return RouteProbeResult(
                    candidate=candidate,
                    ok=False,
                    error="Bridge returned ok=false",
                )
            return RouteProbeResult(
                candidate=candidate,
                ok=True,
                latency_ms=latency_ms,
                device=ping.device,
            )
        except Exception as exc:
            return RouteProbeResult(
                candidate=candidate,
                ok=False,
                error=f"{type(exc).__name__}: {exc}",
            )

    async def _probe_first_local(
        self, candidates: list[RouteCandidate]
    ) -> RouteProbeResult | None:
        unique = _dedupe_candidates(candidates)
        if not unique:
            return None
        tasks = [
            asyncio.create_task(self.probe_candidate(c, timeout=self._local_timeout))
            for c in unique
        ]
        results = await asyncio.gather(*tasks)
        successes = [r for r in results if r.ok]
        if not successes:
            return None
        successes.sort(key=lambda r: r.latency_ms if r.latency_ms is not None else 9999.0)
        return successes[0]

    async def select_best_route(self) -> ActiveRoute | None:
        """Run the priority cascade: USB -> Local Wi-Fi/Hotspot -> WireGuard (+ LAN upgrade)."""
        async with self._lock:
            cfg = self._device.config

            # Priority 1: USB via adb forward
            usb_candidate = await self._discoverer.ensure_usb_forward(
                remote_port=cfg.port,
                local_port=cfg.adb_local_port,
            )
            if usb_candidate is not None:
                usb_probe = await self.probe_candidate(
                    usb_candidate, timeout=self._usb_timeout
                )
                if usb_probe.ok:
                    route = ActiveRoute(
                        candidate=usb_candidate,
                        latency_ms=usb_probe.latency_ms or 0.0,
                        checked_at=time.time(),
                        device=usb_probe.device or self._device.device_name,
                    )
                    self._set_active(route)
                    return route

            # Priority 2: Local Wi-Fi / Hotspot / USB Tether (Default Gateway + Avahi + Cached)
            gw_task = asyncio.create_task(self._discoverer.discover_gateways(cfg.port))
            avahi_task = asyncio.create_task(
                self._discoverer.discover_avahi(self._device.fingerprint_prefix)
            )
            gateways, avahi_hits = await asyncio.gather(gw_task, avahi_task)

            local_candidates: list[RouteCandidate] = []
            local_candidates.extend(gateways)
            local_candidates.extend(avahi_hits)
            for cached_ip in cfg.known_local_ips:
                local_candidates.append(
                    RouteCandidate(
                        kind=RouteKind.LOCAL_WIFI,
                        host=cached_ip,
                        port=cfg.port,
                        source="cached",
                    )
                )

            local_winner = await self._probe_first_local(local_candidates)
            if local_winner is not None:
                route = ActiveRoute(
                    candidate=local_winner.candidate,
                    latency_ms=local_winner.latency_ms or 0.0,
                    checked_at=time.time(),
                    device=local_winner.device or self._device.device_name,
                )
                self._set_active(route)
                await self._refresh_endpoints_background(route)
                return route

            # Priority 3: WireGuard fallback (and try upgrading to fresh local IPs via /api/endpoints)
            if cfg.wg_ip:
                wg_candidate = RouteCandidate(
                    kind=RouteKind.WIREGUARD,
                    host=cfg.wg_ip,
                    port=cfg.port,
                    source="wireguard",
                )
                wg_probe = await self.probe_candidate(
                    wg_candidate, timeout=self._wg_timeout
                )
                if wg_probe.ok:
                    upgraded = await self._try_upgrade_from_wireguard(wg_candidate)
                    if upgraded is not None:
                        self._set_active(upgraded)
                        return upgraded
                    route = ActiveRoute(
                        candidate=wg_candidate,
                        latency_ms=wg_probe.latency_ms or 0.0,
                        checked_at=time.time(),
                        device=wg_probe.device or self._device.device_name,
                    )
                    self._set_active(route)
                    return route

            self._set_active(None)
            return None

    async def _try_upgrade_from_wireguard(
        self, wg_candidate: RouteCandidate
    ) -> ActiveRoute | None:
        """Ask the phone over WireGuard for its current LAN/hotspot IPs and race them."""
        try:
            endpoints = await self._api.endpoints(
                wg_candidate.host, wg_candidate.port, timeout=0.8
            )
        except Exception as exc:
            LOGGER.debug("Failed to query /api/endpoints over WireGuard: %s", exc)
            return None

        discovered_ips = [ep.address for ep in endpoints.local_ips if ep.address]
        if self._repository is not None and (discovered_ips or endpoints.wg_ip):
            self._repository.update_discovered_endpoints(
                local_ips=discovered_ips,
                wg_ip=endpoints.wg_ip,
            )
            if discovered_ips:
                self._device.config.known_local_ips = list(dict.fromkeys(discovered_ips))

        if endpoints.access_policy == "WIREGUARD_ONLY" or not discovered_ips:
            return None

        ep_candidates = [
            RouteCandidate(
                kind=RouteKind.LOCAL_WIFI,
                host=ep.address,
                port=endpoints.port,
                source=f"endpoints:{ep.kind}",
            )
            for ep in endpoints.local_ips
            if ep.address and ep.address != wg_candidate.host
        ]
        winner = await self._probe_first_local(ep_candidates)
        if winner is None:
            return None
        return ActiveRoute(
            candidate=winner.candidate,
            latency_ms=winner.latency_ms or 0.0,
            checked_at=time.time(),
            device=winner.device or self._device.device_name,
        )

    async def _refresh_endpoints_background(self, route: ActiveRoute) -> None:
        """Opportunistically persist latest LAN/WG IPs reported by the phone."""
        if self._repository is None:
            return
        try:
            endpoints = await self._api.endpoints(
                route.candidate.host, route.candidate.port, timeout=0.6
            )
            ips = [ep.address for ep in endpoints.local_ips if ep.address]
            self._repository.update_discovered_endpoints(
                local_ips=ips,
                wg_ip=endpoints.wg_ip,
            )
            if ips:
                self._device.config.known_local_ips = list(dict.fromkeys(ips))
            if endpoints.wg_ip:
                self._device.config.wg_ip = endpoints.wg_ip
        except Exception:
            pass

    async def diagnose_all(self) -> list[RouteProbeResult]:
        """Discover and probe every candidate route for CLI diagnostics."""
        cfg = self._device.config
        usb_task = asyncio.create_task(
            self._discoverer.ensure_usb_forward(cfg.port, cfg.adb_local_port)
        )
        gw_task = asyncio.create_task(self._discoverer.discover_gateways(cfg.port))
        avahi_task = asyncio.create_task(
            self._discoverer.discover_avahi(self._device.fingerprint_prefix)
        )
        usb_cand, gateways, avahi_hits = await asyncio.gather(
            usb_task, gw_task, avahi_task
        )

        candidates: list[RouteCandidate] = []
        if usb_cand is not None:
            candidates.append(usb_cand)
        candidates.extend(gateways)
        candidates.extend(avahi_hits)
        for ip in cfg.known_local_ips:
            candidates.append(
                RouteCandidate(
                    kind=RouteKind.LOCAL_WIFI,
                    host=ip,
                    port=cfg.port,
                    source="cached",
                )
            )
        if cfg.wg_ip:
            candidates.append(
                RouteCandidate(
                    kind=RouteKind.WIREGUARD,
                    host=cfg.wg_ip,
                    port=cfg.port,
                    source="wireguard",
                )
            )

        deduped = _dedupe_candidates(candidates)
        if not deduped:
            return []

        async def _probe(c: RouteCandidate) -> RouteProbeResult:
            timeout = (
                self._usb_timeout
                if c.kind == RouteKind.USB
                else self._wg_timeout
                if c.kind == RouteKind.WIREGUARD
                else self._local_timeout
            )
            return await self.probe_candidate(c, timeout=timeout)

        results = list(await asyncio.gather(*(_probe(c) for c in deduped)))
        results.sort(
            key=lambda r: (
                route_priority(r.candidate.kind),
                0 if r.ok else 1,
                r.latency_ms if r.latency_ms is not None else 9999.0,
            )
        )
        return results


def _dedupe_candidates(candidates: list[RouteCandidate]) -> list[RouteCandidate]:
    seen: set[tuple[str, int]] = set()
    result: list[RouteCandidate] = []
    for cand in candidates:
        key = (cand.host, cand.port)
        if key not in seen:
            seen.add(key)
            result.append(cand)
    return result
