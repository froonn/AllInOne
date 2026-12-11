"""Tests for Stage 4 (Calls, 2FA OTP, DND, Remote, Ring) and Stage 5 (ASUS ROG Telemetry/Power)."""

from __future__ import annotations

import asyncio
from pathlib import Path
from typing import Any, Awaitable, Callable

from allinone_gnome.clipboard import ClipboardSyncService
from allinone_gnome.models import (
    ActiveRoute,
    PairedDevice,
    PairedDeviceConfig,
    PairedSecrets,
    RouteCandidate,
    RouteKind,
)
from allinone_gnome.notifications_dnd import DndSyncCoordinator, NotificationsDndService
from allinone_gnome.remote import (
    KEYSYM_CONTROL_L,
    KEYSYM_F5,
    GnomeRemoteController,
    RemoteCommandService,
    trigger_phone_ring,
)
from allinone_gnome.router import RouteManager
from allinone_gnome.telemetry import (
    LaptopTelemetrySnapshot,
    StatusPowerService,
    parse_asusctl_battery_limit,
    parse_asusctl_profile,
    parse_supergfxctl_mode,
    read_sysfs_battery,
    read_sysfs_cpu_temp,
    read_sysfs_fan_rpm,
)
from allinone_gnome.ws_client import WsEnvelope
from conftest import MockBridgeServer, generate_ecdsa_self_signed_cert


class FakeClipboard:
    def __init__(self) -> None:
        self.text: str | None = None
        self.writes: list[tuple[str, bool]] = []

    async def read_text(self) -> str | None:
        return self.text

    async def write_text(self, text: str, *, sensitive: bool = False) -> bool:
        self.text = text
        self.writes.append((text, sensitive))
        return True

    async def watch_changes(self, on_change, stop_event) -> None:
        await stop_event.wait()


class FakeNotifier:
    def __init__(self) -> None:
        self.shown: list[tuple[int, str, str, str, int]] = []
        self.closed: list[int] = []
        self._next_id = 10

    async def notify(
        self,
        summary: str,
        body: str = "",
        *,
        urgency: str = "normal",
        replace_id: int = 0,
        icon: str = "phone-symbolic",
    ) -> int:
        nid = replace_id if replace_id else self._next_id
        if not replace_id:
            self._next_id += 1
        self.shown.append((nid, summary, body, urgency, replace_id))
        return nid

    async def close(self, notification_id: int) -> None:
        self.closed.append(notification_id)


class FakeMedia:
    def __init__(self) -> None:
        self.paused_calls = 0
        self.actions: list[str] = []

    async def pause_all_playing(self) -> list[str]:
        self.paused_calls += 1
        return ["org.mpris.MediaPlayer2.spotify"]

    async def play_pause(self) -> bool:
        self.actions.append("play_pause")
        return True

    async def next_track(self) -> bool:
        self.actions.append("next")
        return True

    async def previous_track(self) -> bool:
        self.actions.append("prev")
        return True


class FakeDnd:
    def __init__(self, initial: bool = False) -> None:
        self.enabled = initial
        self.set_calls: list[bool] = []
        self._queue: asyncio.Queue[bool] = asyncio.Queue()

    async def get_dnd_enabled(self) -> bool | None:
        return self.enabled

    async def set_dnd_enabled(self, enabled: bool) -> bool:
        self.enabled = enabled
        self.set_calls.append(enabled)
        return True

    async def watch_dnd(
        self,
        on_change: Callable[[bool], Awaitable[None]],
        stop_event: asyncio.Event,
    ) -> None:
        while not stop_event.is_set():
            get_task = asyncio.create_task(self._queue.get())
            stop_task = asyncio.create_task(stop_event.wait())
            done, pending = await asyncio.wait(
                [get_task, stop_task], return_when=asyncio.FIRST_COMPLETED
            )
            for p in pending:
                p.cancel()
            if stop_task in done:
                return
            await on_change(get_task.result())

    def simulate_toggle(self, enabled: bool) -> None:
        self.enabled = enabled
        self._queue.put_nowait(enabled)


class FakeRemoteController:
    def __init__(self) -> None:
        self.executed: list[str] = []

    async def execute_action(self, action: str) -> bool:
        self.executed.append(action)
        return True


class FakeTelemetryBackend:
    def __init__(self) -> None:
        self.profile = "Balanced"
        self.system_power_mode = "balanced"
        self.charge_limit = 80
        self.gpu_mode = "Integrated"

    async def collect(self) -> LaptopTelemetrySnapshot:
        return LaptopTelemetrySnapshot(
            host="Fedora ROG",
            platform="linux",
            battery_percent=76,
            is_charging=False,
            cpu_temp_c=52,
            fan_rpm=2400,
            power_profile=self.profile,
            system_power_mode=self.system_power_mode,
            gpu_mode=self.gpu_mode,
            charge_limit_percent=self.charge_limit,
            uptime_sec=7200,
        )

    async def set_profile(self, profile: str) -> bool:
        self.profile = profile
        return True

    async def set_system_power_mode(self, mode: str) -> bool:
        self.system_power_mode = mode
        return True

    async def set_charge_limit(self, limit_percent: int) -> bool:
        self.charge_limit = limit_percent
        return True

    async def set_gpu_mode(self, mode: str) -> bool:
        self.gpu_mode = mode
        return True


class StaticRouteManager(RouteManager):
    def __init__(self, device: PairedDevice, route: ActiveRoute) -> None:
        super().__init__(device)
        self._active = route

    async def select_best_route(self) -> ActiveRoute | None:
        return self._active


def test_call_notifications_mpris_pause_otp_and_dnd_anti_loop() -> None:
    async def _run() -> None:
        now = 50.0
        clip = FakeClipboard()
        clip_svc = ClipboardSyncService(clipboard=clip)
        notifier = FakeNotifier()
        media = FakeMedia()
        dnd = FakeDnd(initial=False)
        coord = DndSyncCoordinator(debounce_sec=2.0, clock=lambda: now)

        svc = NotificationsDndService(
            clip_svc,
            notifier=notifier,
            media_controller=media,
            dnd_adapter=dnd,
            coordinator=coord,
        )
        sent: list[tuple[str, dict[str, Any]]] = []

        async def _send(t: str, p: dict[str, Any]) -> bool:
            sent.append((t, p))
            return True

        # 1. Incoming ringing call -> critical notification + pauses MPRIS
        await svc.on_message(
            WsEnvelope.create(
                "notify.call",
                {"state": "ringing", "caller": "Анна", "app": "Telegram", "pause_media": True},
                source="s24",
            ),
            _send,
        )
        assert media.paused_calls == 1
        assert notifier.shown[-1][1] == "Incoming call: Анна"
        assert notifier.shown[-1][3] == "critical"
        call_nid = notifier.shown[-1][0]

        # 2. Answered -> replaces same notification ID
        await svc.on_message(
            WsEnvelope.create(
                "notify.call",
                {"state": "answered", "caller": "Анна", "app": "Telegram"},
                source="s24",
            ),
            _send,
        )
        assert notifier.shown[-1][4] == call_nid

        # 3. Ended -> closes active call notification
        await svc.on_message(
            WsEnvelope.create(
                "notify.call",
                {"state": "ended", "caller": "Анна", "app": "Telegram"},
                source="s24",
            ),
            _send,
        )
        assert notifier.closed == [call_nid]

        # 4. 2FA OTP -> copies to Wayland clipboard as sensitive + notifies
        await svc.on_message(
            WsEnvelope.create(
                "notify.otp",
                {"code": "482910", "sender": "Alfa-Bank", "snippet": "Код 482910"},
                source="s24",
            ),
            _send,
        )
        assert clip.text == "482910"
        assert clip.writes[-1] == ("482910", True)
        assert "482910" in notifier.shown[-1][1]

        # 5. Remote DND ON -> applies + acks + suppresses echo from gsettings watcher
        await svc.start_watcher(_send)
        try:
            dnd_env = WsEnvelope.create(
                "dnd.state",
                {"enabled": True, "source_device": "s24", "timestamp": 1733500000000},
                source="s24",
            )
            await svc.on_message(dnd_env, _send)
            assert dnd.enabled is True
            assert sent[-1] == (
                "dnd.ack",
                {"reply_to": dnd_env.id, "applied": True, "enabled": True},
            )

            # Immediate gsettings echo within 2s must NOT bounce back to S24
            sent.clear()
            dnd.simulate_toggle(True)
            await asyncio.sleep(0.05)
            assert sent == []

            # Genuine local toggle OFF -> emits dnd.state with source_device=fedora
            now = 55.0
            dnd.simulate_toggle(False)
            await asyncio.sleep(0.05)
            assert len(sent) == 1
            assert sent[0][0] == "dnd.state"
            assert sent[0][1]["enabled"] is False
            assert sent[0][1]["source_device"] == "fedora"
        finally:
            await svc.stop_watcher()

    asyncio.run(_run())


def test_remote_command_whitelist_and_find_my_phone_ring(tmp_path: Path) -> None:
    async def _run() -> None:
        ctrl = FakeRemoteController()
        remote_svc = RemoteCommandService(controller=ctrl)

        async def _noop_send(t: str, p: dict[str, Any]) -> bool:
            return True

        await remote_svc.on_message(
            WsEnvelope.create("remote.command", {"action": "slide_next"}, source="s24"),
            _noop_send,
        )
        await remote_svc.on_message(
            WsEnvelope.create("remote.command", {"action": "slide_start_ctrl_f5"}, source="s24"),
            _noop_send,
        )
        await remote_svc.on_message(
            WsEnvelope.create("remote.command", {"action": "rm -rf /"}, source="s24"),
            _noop_send,
        )
        await remote_svc.on_message(
            WsEnvelope.create("remote.command", {"action": "lock_screen"}, source="s24"),
            _noop_send,
        )
        assert ctrl.executed == ["slide_next", "slide_start_ctrl_f5", "lock_screen"]

        # Verify GnomeRemoteController sends (Ctrl, F5) combo for Google Slides
        combos: list[tuple[int, ...]] = []

        class _FakePortalKb:
            async def send_combo(self, keysyms) -> bool:
                combos.append(tuple(keysyms))
                return True

        gnome_ctrl = GnomeRemoteController(media=FakeMedia(), portal_keyboard=_FakePortalKb())
        assert await gnome_ctrl.execute_action("slide_start_ctrl_f5") is True
        assert combos == [(KEYSYM_CONTROL_L, KEYSYM_F5)]

        # End-to-end POST/DELETE /api/ring over pinned TLS 1.3
        cert = generate_ecdsa_self_signed_cert(tmp_path)
        srv = MockBridgeServer(cert=cert, token="ring-tok")
        port = await srv.start()
        try:
            device = PairedDevice(
                config=PairedDeviceConfig(device_name="Galaxy S24", port=port),
                secrets=PairedSecrets(token="ring-tok", cert_sha256=cert.sha256_hex),
            )
            route = ActiveRoute(
                candidate=RouteCandidate(RouteKind.USB, "127.0.0.1", port, "adb:S24"),
                latency_ms=1.0,
                checked_at=0.0,
                device="Galaxy S24",
            )
            rm = StaticRouteManager(device, route)

            started = await trigger_phone_ring(rm, duration_sec=45)
            assert started["ringing"] is True
            assert started["duration_sec"] == 45
            assert srv.ringing is True

            stopped = await trigger_phone_ring(rm, stop=True)
            assert stopped["ringing"] is False
            assert srv.ringing is False
        finally:
            await srv.stop()

    asyncio.run(_run())


def test_asus_parsers_sysfs_readers_and_power_command_whitelist(tmp_path: Path) -> None:
    assert parse_asusctl_profile("Active profile: Performance\nAC profile Performance\n") == "Performance"
    assert parse_asusctl_profile("Active profile is Quiet\n") == "Quiet"
    assert parse_asusctl_profile("Active profile: Bogus\n") is None
    assert parse_asusctl_battery_limit("Current battery charge limit: 80%\n") == 80
    assert parse_supergfxctl_mode("Integrated\n") == "Integrated"
    assert parse_supergfxctl_mode("Hybrid\n") == "Hybrid"
    assert parse_supergfxctl_mode("Unknown\n") is None

    # Fake sysfs hierarchy matching Fedora 44 ASUS ROG
    ps = tmp_path / "power_supply"
    (ps / "ACAD").mkdir(parents=True)
    (ps / "ACAD" / "type").write_text("Mains\n")
    (ps / "ACAD" / "online").write_text("1\n")
    (ps / "BAT1").mkdir()
    (ps / "BAT1" / "type").write_text("Battery\n")
    (ps / "BAT1" / "capacity").write_text("82\n")
    (ps / "BAT1" / "status").write_text("Charging\n")
    (ps / "BAT1" / "charge_control_end_threshold").write_text("80\n")
    assert read_sysfs_battery(ps) == (82, True, 80)

    hw = tmp_path / "hwmon"
    (hw / "hwmon10").mkdir(parents=True)
    (hw / "hwmon10" / "name").write_text("coretemp\n")
    (hw / "hwmon10" / "temp1_label").write_text("Package id 0\n")
    (hw / "hwmon10" / "temp1_input").write_text("54200\n")
    (hw / "hwmon6").mkdir()
    (hw / "hwmon6" / "name").write_text("asus\n")
    (hw / "hwmon6" / "fan1_input").write_text("2600\n")
    (hw / "hwmon6" / "fan2_input").write_text("3100\n")
    assert read_sysfs_cpu_temp(hw) == 54
    assert read_sysfs_fan_rpm(hw) == 3100

    async def _run() -> None:
        backend = FakeTelemetryBackend()
        svc = StatusPowerService(backend=backend)
        sent: list[tuple[str, dict[str, Any]]] = []

        async def _send(t: str, p: dict[str, Any]) -> bool:
            sent.append((t, p))
            return True

        # status.request -> replies with status.telemetry
        await svc.on_message(WsEnvelope.create("status.request", {}, source="s24"), _send)
        assert sent[-1][0] == "status.telemetry"
        assert sent[-1][1]["battery_percent"] == 76
        assert sent[-1][1]["power_profile"] == "Balanced"

        # Valid power.command -> applies, pushes telemetry BEFORE ack!
        cmd = WsEnvelope.create(
            "power.command",
            {"kind": "profile", "value": "Performance", "cmd_id": "c-1"},
            source="s24",
        )
        await svc.on_message(cmd, _send)
        assert backend.profile == "Performance"
        assert sent[-2][0] == "status.telemetry"
        assert sent[-2][1]["power_profile"] == "Performance"
        assert sent[-1] == (
            "power.ack",
            {
                "reply_to": cmd.id,
                "cmd_id": "c-1",
                "applied": True,
                "kind": "profile",
                "value": "Performance",
            },
        )

        # System power mode (GNOME Power Mode) command
        sys_cmd = WsEnvelope.create(
            "power.command",
            {"kind": "system_power_mode", "value": "power-saver"},
            source="s24",
        )
        await svc.on_message(sys_cmd, _send)
        assert backend.system_power_mode == "power-saver"
        assert sent[-2][0] == "status.telemetry"
        assert sent[-2][1]["system_power_mode"] == "power-saver"

        # Charge limit command
        cmd2 = WsEnvelope.create(
            "power.command", {"kind": "charge_limit", "value": 60}, source="s24"
        )
        await svc.on_message(cmd2, _send)
        assert backend.charge_limit == 60
        assert sent[-2][0] == "status.telemetry"
        assert sent[-2][1]["charge_limit_percent"] == 60

        # Non-whitelisted charge limit (e.g., 15) rejected
        bad = WsEnvelope.create(
            "power.command", {"kind": "charge_limit", "value": 15}, source="s24"
        )
        await svc.on_message(bad, _send)
        assert backend.charge_limit == 60
        assert sent[-1] == (
            "power.ack",
            {"reply_to": bad.id, "applied": False, "kind": "charge_limit", "value": 15},
        )

    asyncio.run(_run())


def test_power_modes_sync_and_separate_convergence() -> None:
    """Verify sync_modes=True keeps asusctl+GNOME matched and sync_modes=False isolates them."""

    class CrossTalkTelemetryBackend(FakeTelemetryBackend):
        def __init__(self) -> None:
            super().__init__()
            self.profile = "Performance"
            self.system_power_mode = "performance"
            self._bounce_once = True
            self._profile_drift_once = True

        async def set_system_power_mode(self, mode: str) -> bool:
            # Simulate Fedora tuned-ppd:
            # 1) First performance->power-saver transition bounces to balanced during teardown
            if self.system_power_mode == "performance" and mode == "power-saver" and self._bounce_once:
                self._bounce_once = False
                self.system_power_mode = "balanced"
                self.profile = "Balanced"
                return True
            self.system_power_mode = mode
            # 2) tuned always overwrites /sys/firmware/acpi/platform_profile
            self.profile = {
                "power-saver": "Quiet",
                "balanced": "Balanced",
                "performance": "Performance",
            }[mode]
            return True

        async def set_profile(self, profile: str) -> bool:
            self.profile = profile
            # Simulate occasional (>0.1s notify) tuned-ppd drift on Performance (never Quiet)
            if profile == "Performance" and self._profile_drift_once:
                self._profile_drift_once = False
                self.system_power_mode = "performance"
            return True

    async def _run() -> None:
        backend = CrossTalkTelemetryBackend()
        svc = StatusPowerService(backend=backend, mode_settle_sec=0.0)
        sent: list[tuple[str, dict[str, Any]]] = []

        async def _send(t: str, p: dict[str, Any]) -> bool:
            sent.append((t, p))
            return True

        # 1. sync_modes=True: Quiet from Performance/performance overcomes tuned rollback bounce
        await svc.on_message(
            WsEnvelope.create(
                "power.command",
                {"kind": "profile", "value": "Quiet", "sync_modes": True},
                source="s24",
            ),
            _send,
        )
        assert backend.profile == "Quiet"
        assert backend.system_power_mode == "power-saver"
        assert sent[-2][0] == "status.telemetry"
        assert sent[-2][1]["power_profile"] == "Quiet"
        assert sent[-2][1]["system_power_mode"] == "power-saver"

        # 2. sync_modes=False: switch GNOME to performance while preserving asusctl=Quiet
        await svc.on_message(
            WsEnvelope.create(
                "power.command",
                {"kind": "system_power_mode", "value": "performance", "sync_modes": False},
                source="s24",
            ),
            _send,
        )
        assert backend.system_power_mode == "performance"
        assert backend.profile == "Quiet"

        # 3. sync_modes=False: switch asusctl to Performance while preserving GNOME=power-saver
        backend.system_power_mode = "power-saver"
        backend.profile = "Quiet"
        await svc.on_message(
            WsEnvelope.create(
                "power.command",
                {"kind": "profile", "value": "Performance", "sync_modes": False},
                source="s24",
            ),
            _send,
        )
        assert backend.profile == "Performance"
        assert backend.system_power_mode == "power-saver"

        # 4. sync_modes=True from GNOME side: balanced syncs both
        await svc.on_message(
            WsEnvelope.create(
                "power.command",
                {"kind": "system_power_mode", "value": "balanced", "sync_modes": True},
                source="s24",
            ),
            _send,
        )
        assert backend.profile == "Balanced"
        assert backend.system_power_mode == "balanced"

    asyncio.run(_run())


def test_rapid_power_commands_coalesce_superseded_taps() -> None:
    """Rapid taps skip intermediate queued commands and never broadcast stale telemetry."""

    class SlowTelemetryBackend(FakeTelemetryBackend):
        def __init__(self) -> None:
            super().__init__()
            self.applied_profiles: list[str] = []

        async def set_profile(self, profile: str) -> bool:
            await asyncio.sleep(0.05)
            self.profile = profile
            self.applied_profiles.append(profile)
            return True

        async def set_system_power_mode(self, mode: str) -> bool:
            await asyncio.sleep(0.02)
            self.system_power_mode = mode
            return True

    async def _run() -> None:
        backend = SlowTelemetryBackend()
        svc = StatusPowerService(
            backend=backend,
            mode_settle_sec=0.0,
            background_commands=True,
        )
        sent: list[tuple[str, dict[str, Any]]] = []

        async def _send(t: str, p: dict[str, Any]) -> bool:
            sent.append((t, p))
            return True

        # Rapidly fire Quiet -> Balanced -> Performance -> Quiet while cmd-1 is running
        for cid, prof in [
            ("c-1", "Quiet"),
            ("c-2", "Balanced"),
            ("c-3", "Performance"),
            ("c-4", "Quiet"),
        ]:
            await svc.on_message(
                WsEnvelope.create(
                    "power.command",
                    {"kind": "profile", "value": prof, "sync_modes": True, "cmd_id": cid},
                    source="s24",
                ),
                _send,
            )
            await asyncio.sleep(0.005)

        # Wait for background tasks to finish
        while svc._bg_tasks:
            await asyncio.sleep(0.02)

        # Intermediate Balanced and Performance were skipped; only final telemetry pushed
        assert "Balanced" not in backend.applied_profiles
        assert "Performance" not in backend.applied_profiles
        telemetry_events = [p for t, p in sent if t == "status.telemetry"]
        assert len(telemetry_events) == 1
        assert telemetry_events[0]["power_profile"] == "Quiet"
        assert telemetry_events[0]["system_power_mode"] == "power-saver"
        ack_ids = [p.get("cmd_id") for t, p in sent if t == "power.ack"]
        assert ack_ids[-1] == "c-4"

    asyncio.run(_run())
