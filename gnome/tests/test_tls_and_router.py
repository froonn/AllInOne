"""Tests for TOFU TLS 1.3 pinning, discovery parsers, and priority route cascade."""

from __future__ import annotations

import asyncio
from pathlib import Path

import pytest

from allinone_gnome.discovery import (
    parse_adb_devices,
    parse_avahi_browse,
    parse_default_gateways,
)
from allinone_gnome.models import (
    PairedDevice,
    PairedDeviceConfig,
    PairedSecrets,
    RouteCandidate,
    RouteKind,
)
from allinone_gnome.router import RouteManager
from allinone_gnome.tls_client import (
    BridgeApiClient,
    BridgeHttpError,
    CertificatePinningError,
)
from conftest import MockBridgeServer, generate_ecdsa_self_signed_cert


class FakeDiscoverer:
    def __init__(
        self,
        *,
        usb: RouteCandidate | None = None,
        gateways: list[RouteCandidate] | None = None,
        avahi: list[RouteCandidate] | None = None,
    ) -> None:
        self.usb = usb
        self.gateways = gateways or []
        self.avahi = avahi or []

    async def ensure_usb_forward(
        self, remote_port: int, local_port: int
    ) -> RouteCandidate | None:
        return self.usb

    async def discover_gateways(self, remote_port: int) -> list[RouteCandidate]:
        return list(self.gateways)

    async def discover_avahi(
        self, expected_fp_prefix: str | None
    ) -> list[RouteCandidate]:
        return list(self.avahi)


def test_parse_adb_devices() -> None:
    out = (
        "List of devices attached\n"
        "R5CX123456A\tdevice\n"
        "emulator-5554\toffline\n"
        "192.168.1.5:5555\tunauthorized\n"
    )
    assert parse_adb_devices(out) == ["R5CX123456A"]


def test_parse_default_gateways() -> None:
    out = (
        "default via 10.42.0.1 dev wlp2s0 proto dhcp metric 600\n"
        "default via 192.168.1.1 dev enp3s0 proto static metric 100\n"
        "default via 1.2.3.4 dev wg0 scope link\n"
    )
    assert parse_default_gateways(out) == ["10.42.0.1", "192.168.1.1"]


def test_parse_avahi_browse_filters_by_fingerprint_prefix() -> None:
    out = (
        '=;wlp2s0;IPv4;Galaxy S24;_allinone._tcp;local;s24.local;192.168.1.42;8443;"v=1" "device=Galaxy S24" "fp=abcdef0123456789"\n'
        '=;wlp2s0;IPv4;Other Phone;_allinone._tcp;local;other.local;192.168.1.99;8443;"v=1" "fp=0000000000000000"\n'
        '=;wlp2s0;IPv6;Galaxy S24;_allinone._tcp;local;s24.local;fe80::1;8443;"v=1" "fp=abcdef0123456789"\n'
    )
    hits = parse_avahi_browse(out, expected_fp_prefix="abcdef0123456789")
    assert len(hits) == 1
    assert hits[0].host == "192.168.1.42"
    assert hits[0].port == 8443
    assert hits[0].kind == RouteKind.LOCAL_WIFI


def test_tls_tofu_pinning_accepts_valid_and_rejects_mismatched_cert(tmp_path: Path) -> None:
    async def _run() -> None:
        cert = generate_ecdsa_self_signed_cert(tmp_path, "valid")
        other_cert = generate_ecdsa_self_signed_cert(tmp_path, "wrong")
        server = MockBridgeServer(cert=cert, token="valid-token")
        port = await server.start()
        try:
            good_device = PairedDevice(
                config=PairedDeviceConfig(device_name="Galaxy S24", port=port),
                secrets=PairedSecrets(token="valid-token", cert_sha256=cert.sha256_hex),
            )
            client = BridgeApiClient(good_device)
            ping, latency = await client.ping("127.0.0.1", port, timeout=2.0)
            assert ping.ok is True
            assert ping.device == "Galaxy S24"
            assert latency >= 0.0

            status = await client.status("127.0.0.1", port, timeout=2.0)
            assert status.battery_percent == 84
            assert status.webdav_enabled is True

            # Wrong fingerprint must fail BEFORE sending HTTP or Bearer token!
            server.recorded_requests.clear()
            pinned_wrong = PairedDevice(
                config=PairedDeviceConfig(device_name="Galaxy S24", port=port),
                secrets=PairedSecrets(token="leaked-token", cert_sha256=other_cert.sha256_hex),
            )
            with pytest.raises(CertificatePinningError):
                await BridgeApiClient(pinned_wrong).ping("127.0.0.1", port, timeout=2.0)
            assert server.recorded_requests == []

            # Wrong bearer token returns HTTP 401
            wrong_token = PairedDevice(
                config=PairedDeviceConfig(device_name="Galaxy S24", port=port),
                secrets=PairedSecrets(token="bad-token", cert_sha256=cert.sha256_hex),
            )
            with pytest.raises(BridgeHttpError) as exc_info:
                await BridgeApiClient(wrong_token).ping("127.0.0.1", port, timeout=2.0)
            assert exc_info.value.status == 401
        finally:
            await server.stop()

    asyncio.run(_run())


def test_route_cascade_prefers_usb_over_local_and_wg(tmp_path: Path) -> None:
    async def _run() -> None:
        cert = generate_ecdsa_self_signed_cert(tmp_path)
        usb_srv = MockBridgeServer(cert=cert, token="tok")
        lan_srv = MockBridgeServer(cert=cert, token="tok")
        usb_port = await usb_srv.start()
        lan_port = await lan_srv.start()
        try:
            device = PairedDevice(
                config=PairedDeviceConfig(
                    device_name="Galaxy S24",
                    port=lan_port,
                    wg_ip="127.0.0.1",
                    known_local_ips=["127.0.0.1"],
                    adb_local_port=usb_port,
                ),
                secrets=PairedSecrets(token="tok", cert_sha256=cert.sha256_hex),
            )
            discoverer = FakeDiscoverer(
                usb=RouteCandidate(RouteKind.USB, "127.0.0.1", usb_port, "adb:S24"),
                avahi=[RouteCandidate(RouteKind.LOCAL_WIFI, "127.0.0.1", lan_port, "avahi")],
            )
            rm = RouteManager(device, discoverer=discoverer)
            active = await rm.select_best_route()
            assert active is not None
            assert active.candidate.kind == RouteKind.USB
            assert active.candidate.port == usb_port

            # If USB disappears, seamlessly fall back to Local Wi-Fi
            discoverer.usb = None
            active2 = await rm.select_best_route()
            assert active2 is not None
            assert active2.candidate.kind == RouteKind.LOCAL_WIFI
            assert active2.candidate.port == lan_port
        finally:
            await usb_srv.stop()
            await lan_srv.stop()

    asyncio.run(_run())


def test_route_cascade_upgrades_wireguard_to_lan_via_endpoints(tmp_path: Path) -> None:
    async def _run() -> None:
        cert = generate_ecdsa_self_signed_cert(tmp_path)
        lan_srv = MockBridgeServer(cert=cert, token="tok", bind_host="127.0.0.1")
        lan_port = await lan_srv.start()

        wg_srv = MockBridgeServer(
            cert=cert,
            token="tok",
            bind_host="127.0.0.2",
            wg_ip="127.0.0.2",
            endpoints_port_override=lan_port,
            local_endpoints=[
                {"interface": "wlan0", "address": "127.0.0.1", "kind": "wifi"}
            ],
        )
        wg_port = await wg_srv.start()
        try:
            device = PairedDevice(
                config=PairedDeviceConfig(
                    device_name="Galaxy S24",
                    port=wg_port,
                    wg_ip="127.0.0.2",
                    known_local_ips=[],
                ),
                secrets=PairedSecrets(token="tok", cert_sha256=cert.sha256_hex),
            )
            rm = RouteManager(device, discoverer=FakeDiscoverer())

            # 1. With no local discovery hits, hits WG -> queries /api/endpoints -> upgrades to LAN!
            active = await rm.select_best_route()
            assert active is not None
            assert active.candidate.kind == RouteKind.LOCAL_WIFI
            assert active.candidate.host == "127.0.0.1"
            assert active.candidate.port == lan_port
            assert active.candidate.source == "endpoints:wifi"

            # 2. When policy is WIREGUARD_ONLY, stays on WireGuard without upgrading to LAN
            wg_srv.access_policy = "WIREGUARD_ONLY"
            device.config.known_local_ips = []
            active_wg = await rm.select_best_route()
            assert active_wg is not None
            assert active_wg.candidate.kind == RouteKind.WIREGUARD
            assert active_wg.candidate.host == "127.0.0.2"
        finally:
            await wg_srv.stop()
            await lan_srv.stop()

    asyncio.run(_run())
