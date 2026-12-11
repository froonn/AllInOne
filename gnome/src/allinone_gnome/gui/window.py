"""Main GTK4 + Libadwaita window for the AllInOne GNOME companion."""

from __future__ import annotations

from datetime import datetime
from pathlib import Path
from typing import Any

import gi

gi.require_version("Gtk", "4.0")
gi.require_version("Adw", "1")
from gi.repository import Adw, Gio, GLib, Gtk

from .backend import GuiBackend, run_async_in_thread
from .dialogs import PairDialog


def _clear_listbox_group(group: Adw.PreferencesGroup, rows: list[Gtk.Widget]) -> None:
    for row in rows:
        group.remove(row)
    rows.clear()


def _format_uptime_sec(sec: int) -> str:
    sec = max(0, int(sec))
    days, rem = divmod(sec, 86400)
    hours, rem = divmod(rem, 3600)
    minutes = rem // 60
    if days:
        return f"{days} д {hours} ч"
    if hours:
        return f"{hours} ч {minutes} мин"
    return f"{minutes} мин"


def _format_ts(ts_ms: int) -> str:
    if not ts_ms:
        return ""
    try:
        return datetime.fromtimestamp(ts_ms / 1000.0).strftime("%H:%M")
    except Exception:
        return ""


class AllInOneWindow(Adw.ApplicationWindow):
    """Adaptive GNOME 50 / Libadwaita 1.9 window wrapping AllInOne daemon state."""

    def __init__(self, application: Adw.Application, backend: GuiBackend | None = None) -> None:
        super().__init__(application=application, title="AllInOne")
        self._backend = backend or GuiBackend()
        self._latest_dashboard: dict[str, Any] = {}
        self._syncing_switches = False
        self._refresh_in_flight = False

        self._clip_rows: list[Gtk.Widget] = []
        self._share_rows: list[Gtk.Widget] = []
        self._event_rows: list[Gtk.Widget] = []
        self._route_rows: list[Gtk.Widget] = []

        self.set_default_size(780, 680)
        self.set_size_request(460, 460)

        self._build_ui()
        self._refresh_dashboard(refresh_route=False)
        self._timer_id = GLib.timeout_add_seconds(4, self._on_periodic_refresh)
        self.connect("close-request", self._on_close_request)

    def _on_close_request(self, *_args) -> bool:
        if self._timer_id:
            GLib.source_remove(self._timer_id)
            self._timer_id = 0
        return False

    def _build_ui(self) -> None:
        self._toast_overlay = Adw.ToastOverlay()
        toolbar_view = Adw.ToolbarView()

        # HeaderBar with ViewSwitcher
        header = Adw.HeaderBar()
        self._view_stack = Adw.ViewStack()

        switcher = Adw.ViewSwitcher()
        switcher.set_stack(self._view_stack)
        switcher.set_policy(Adw.ViewSwitcherPolicy.WIDE)
        header.set_title_widget(switcher)

        self._refresh_btn = Gtk.Button(icon_name="view-refresh-symbolic")
        self._refresh_btn.set_tooltip_text("Обновить состояние и маршруты")
        self._refresh_btn.connect("clicked", lambda *_: self._refresh_dashboard(refresh_route=True))
        header.pack_start(self._refresh_btn)

        menu = Gio.Menu()
        menu.append("Спарить устройство…", "win.pair")
        menu.append("Перезапустить демон", "win.restart-daemon")
        menu.append("О приложении", "app.about")

        menu_btn = Gtk.MenuButton(icon_name="open-menu-symbolic", menu_model=menu)
        menu_btn.set_tooltip_text("Меню")
        header.pack_end(menu_btn)

        toolbar_view.add_top_bar(header)

        # Window actions
        act_pair = Gio.SimpleAction.new("pair", None)
        act_pair.connect("activate", lambda *_: self._open_pair_dialog())
        self.add_action(act_pair)

        act_restart = Gio.SimpleAction.new("restart-daemon", None)
        act_restart.connect("activate", lambda *_: self._control_daemon("restart"))
        self.add_action(act_restart)

        # Daemon-stopped warning banner
        self._daemon_banner = Adw.Banner(title="Фоновый сервис allinone-daemon не запущен")
        self._daemon_banner.set_button_label("Запустить")
        self._daemon_banner.connect("button-clicked", lambda *_: self._control_daemon("start"))
        self._daemon_banner.set_revealed(False)

        root_box = Gtk.Box(orientation=Gtk.Orientation.VERTICAL, spacing=0)
        root_box.append(self._daemon_banner)
        root_box.append(self._view_stack)

        # Build the 4 pages
        self._build_overview_page()
        self._build_activity_page()
        self._build_routes_page()
        self._build_settings_page()

        # Bottom switcher bar for narrow widths
        switcher_bar = Adw.ViewSwitcherBar()
        switcher_bar.set_stack(self._view_stack)
        toolbar_view.add_bottom_bar(switcher_bar)

        toolbar_view.set_content(root_box)
        self._toast_overlay.set_child(toolbar_view)
        self.set_content(self._toast_overlay)

    # ------------------------------------------------------------------ Page 1: Overview
    def _build_overview_page(self) -> None:
        self._overview_stack = Gtk.Stack()

        # Unpaired empty state
        unpaired = Adw.StatusPage()
        unpaired.set_icon_name("phone-symbolic")
        unpaired.set_title("Подключите Galaxy S24")
        unpaired.set_description(
            "Скопируйте JSON спаривания на экране «Мост и диск» в AllInOne на телефоне."
        )
        pair_btn = Gtk.Button(label="Спарить устройство…")
        pair_btn.add_css_class("suggested-action")
        pair_btn.add_css_class("pill")
        pair_btn.set_halign(Gtk.Align.CENTER)
        pair_btn.connect("clicked", lambda *_: self._open_pair_dialog())
        unpaired.set_child(pair_btn)
        self._overview_stack.add_named(unpaired, "unpaired")

        # Paired dashboard
        page = Adw.PreferencesPage()

        # Group 1: Device & active transport
        dev_group = Adw.PreferencesGroup(title="Устройство и транспорт")

        self._device_row = Adw.ActionRow(title="Galaxy S24", subtitle="Проверка маршрута…")
        self._device_row.add_prefix(Gtk.Image.new_from_icon_name("phone-symbolic"))
        self._transport_pill = Gtk.Label(label="Ожидание")
        self._transport_pill.set_valign(Gtk.Align.CENTER)
        self._transport_pill.add_css_class("status-pill")
        self._transport_pill.add_css_class("pill-muted")
        self._device_row.add_suffix(self._transport_pill)
        dev_group.add(self._device_row)

        self._bridge_row = Adw.ActionRow(title="Состояние моста", subtitle="—")
        self._bridge_row.add_prefix(Gtk.Image.new_from_icon_name("network-transmit-receive-symbolic"))
        self._ws_pill = Gtk.Label(label="WSS —")
        self._ws_pill.set_valign(Gtk.Align.CENTER)
        self._ws_pill.add_css_class("status-pill")
        self._ws_pill.add_css_class("pill-muted")
        self._bridge_row.add_suffix(self._ws_pill)
        dev_group.add(self._bridge_row)
        page.add(dev_group)

        # Group 2: Quick Actions
        actions_group = Adw.PreferencesGroup(title="Быстрые действия")

        self._mount_row = Adw.ActionRow(
            title="Сетевой диск (GNOME Files)",
            subtitle="dav://127.0.0.1:18080/dav/",
        )
        self._mount_row.add_prefix(Gtk.Image.new_from_icon_name("folder-remote-symbolic"))
        mount_box = Gtk.Box(orientation=Gtk.Orientation.HORIZONTAL, spacing=6)
        mount_box.set_valign(Gtk.Align.CENTER)

        self._mount_btn = Gtk.Button(label="Примонтировать")
        self._mount_btn.add_css_class("suggested-action")
        self._mount_btn.connect("clicked", lambda *_: self._handle_mount_or_open())
        mount_box.append(self._mount_btn)

        self._umount_btn = Gtk.Button(icon_name="media-eject-symbolic")
        self._umount_btn.set_tooltip_text("Размонтировать диск")
        self._umount_btn.set_visible(False)
        self._umount_btn.connect("clicked", lambda *_: self._handle_umount())
        mount_box.append(self._umount_btn)
        self._mount_row.add_suffix(mount_box)
        actions_group.add(self._mount_row)

        ring_row = Adw.ActionRow(
            title="Найти телефон",
            subtitle="Громкий сигнал будильника поверх беззвучного режима",
        )
        ring_row.add_prefix(Gtk.Image.new_from_icon_name("audio-volume-high-symbolic"))
        ring_box = Gtk.Box(orientation=Gtk.Orientation.HORIZONTAL, spacing=6)
        ring_box.set_valign(Gtk.Align.CENTER)
        ring_start_btn = Gtk.Button(label="Позвонить")
        ring_start_btn.connect("clicked", lambda *_: self._handle_ring(stop=False))
        ring_stop_btn = Gtk.Button(label="Стоп")
        ring_stop_btn.connect("clicked", lambda *_: self._handle_ring(stop=True))
        ring_box.append(ring_start_btn)
        ring_box.append(ring_stop_btn)
        ring_row.add_suffix(ring_box)
        actions_group.add(ring_row)

        clip_quick_row = Adw.ActionRow(
            title="Буфер обмена Wayland",
            subtitle="Мгновенная синхронизация текста с Galaxy S24",
        )
        clip_quick_row.add_prefix(Gtk.Image.new_from_icon_name("edit-paste-symbolic"))
        clip_box = Gtk.Box(orientation=Gtk.Orientation.HORIZONTAL, spacing=6)
        clip_box.set_valign(Gtk.Align.CENTER)
        clip_push_btn = Gtk.Button(label="Отправить")
        clip_push_btn.connect("clicked", lambda *_: self._handle_push_wayland_clipboard())
        clip_pull_btn = Gtk.Button(label="Запросить")
        clip_pull_btn.connect("clicked", lambda *_: self._handle_pull_clipboard())
        clip_box.append(clip_push_btn)
        clip_box.append(clip_pull_btn)
        clip_quick_row.add_suffix(clip_box)
        actions_group.add(clip_quick_row)
        page.add(actions_group)

        # Group 3: Local Laptop Telemetry (ASUS / GNOME)
        laptop_group = Adw.PreferencesGroup(title="Этот ноутбук (ASUS ROG / GNOME)")
        push_tel_btn = Gtk.Button(label="Отправить на S24")
        push_tel_btn.set_valign(Gtk.Align.CENTER)
        push_tel_btn.connect("clicked", lambda *_: self._handle_push_telemetry())
        laptop_group.set_header_suffix(push_tel_btn)

        self._laptop_batt_row = Adw.ActionRow(title="Питание и лимит", subtitle="—")
        self._laptop_batt_row.add_prefix(Gtk.Image.new_from_icon_name("battery-good-symbolic"))
        laptop_group.add(self._laptop_batt_row)

        self._laptop_therm_row = Adw.ActionRow(title="Температура и охлаждение", subtitle="—")
        self._laptop_therm_row.add_prefix(Gtk.Image.new_from_icon_name("sensors-temperature-symbolic"))
        laptop_group.add(self._laptop_therm_row)

        self._laptop_mode_row = Adw.ActionRow(title="Профили и графика", subtitle="—")
        self._laptop_mode_row.add_prefix(Gtk.Image.new_from_icon_name("preferences-system-symbolic"))
        laptop_group.add(self._laptop_mode_row)
        page.add(laptop_group)

        self._overview_stack.add_named(page, "paired")
        self._view_stack.add_titled_with_icon(
            self._overview_stack, "overview", "Обзор", "phone-symbolic"
        )

    # ------------------------------------------------------------------ Page 2: Activity (Clipboard & Share)
    def _build_activity_page(self) -> None:
        page = Adw.PreferencesPage()

        # Quick text push entry
        send_group = Adw.PreferencesGroup(title="Отправить текст на S24")
        self._clip_entry = Adw.EntryRow(title="Текст, ссылка или 2FA-код")
        self._clip_entry.set_show_apply_button(True)
        self._clip_entry.connect("apply", lambda *_: self._handle_send_entry_text())
        send_group.add(self._clip_entry)

        self._clip_sensitive_switch = Adw.SwitchRow(
            title="Пометить как чувствительный (2FA / пароль)",
            subtitle="Скрывает предпросмотр в буфере Android 16",
        )
        send_group.add(self._clip_sensitive_switch)
        page.add(send_group)

        # Clipboard history
        self._clip_group = Adw.PreferencesGroup(title="История буфера обмена")
        page.add(self._clip_group)

        # Received shares
        self._share_group = Adw.PreferencesGroup(title="Входящие файлы и ссылки")
        open_dl_btn = Gtk.Button(label="Открыть папку")
        open_dl_btn.set_valign(Gtk.Align.CENTER)
        open_dl_btn.connect("clicked", lambda *_: self._open_downloads_dir())
        self._share_group.set_header_suffix(open_dl_btn)
        page.add(self._share_group)

        # Events log (Calls / 2FA / DND)
        self._events_group = Adw.PreferencesGroup(title="Звонки, 2FA и DND")
        page.add(self._events_group)

        self._view_stack.add_titled_with_icon(
            page, "activity", "Обмен", "folder-download-symbolic"
        )

    # ------------------------------------------------------------------ Page 3: Routes
    def _build_routes_page(self) -> None:
        page = Adw.PreferencesPage()
        self._routes_group = Adw.PreferencesGroup(
            title="Каскад маршрутов до S24",
            description="Приоритет: P1 USB (ADB) → P2 Wi-Fi / Хотспот → P3 WireGuard",
        )

        btn_box = Gtk.Box(orientation=Gtk.Orientation.HORIZONTAL, spacing=6)
        btn_box.set_valign(Gtk.Align.CENTER)
        probe_btn = Gtk.Button(label="Проверить все")
        probe_btn.add_css_class("suggested-action")
        probe_btn.connect("clicked", lambda *_: self._handle_probe_routes())
        btn_box.append(probe_btn)
        self._routes_group.set_header_suffix(btn_box)

        placeholder = Adw.ActionRow(
            title="Нажмите «Проверить все» для диагностики маршрутов",
            subtitle="Проверка USB, Default Gateway, Avahi и WireGuard занимает менее 1 с",
        )
        self._route_rows.append(placeholder)
        self._routes_group.add(placeholder)
        page.add(self._routes_group)

        self._view_stack.add_titled_with_icon(
            page, "routes", "Маршруты", "network-wired-symbolic"
        )

    # ------------------------------------------------------------------ Page 4: Settings
    def _build_settings_page(self) -> None:
        page = Adw.PreferencesPage()

        modules_group = Adw.PreferencesGroup(title="Модули компаньона")
        self._sw_clip_in = self._make_setting_switch(
            "clipboard_auto_apply",
            "Принимать буфер с S24",
            "Автоматически записывать текст и скриншоты с телефона в Wayland-буфер",
        )
        self._sw_clip_out = self._make_setting_switch(
            "clipboard_auto_push",
            "Автоотправка буфера Wayland на S24",
            "Отслеживать копирование через wl-paste --watch",
        )
        self._sw_share_open = self._make_setting_switch(
            "share_auto_open_urls",
            "Автоматически открывать входящие ссылки",
            "Открывать ссылки из меню «Поделиться» S24 в браузере по умолчанию",
        )
        self._sw_call_pause = self._make_setting_switch(
            "call_pause_media",
            "Автопауза медиа при входящем звонке",
            "Ставить на паузу плееры и браузер по MPRIS D-Bus",
        )
        self._sw_dnd = self._make_setting_switch(
            "dnd_sync_enabled",
            "Двусторонняя синхронизация DND",
            "Синхронизировать «Не беспокоить» GNOME и Galaxy S24",
        )
        self._sw_telemetry = self._make_setting_switch(
            "telemetry_enabled",
            "Отправлять телеметрию ноутбука на S24",
            "Передавать заряд, CPU, кулер, asusctl и режим GNOME каждые 30 с",
        )
        for sw in (
            self._sw_clip_in,
            self._sw_clip_out,
            self._sw_share_open,
            self._sw_call_pause,
            self._sw_dnd,
            self._sw_telemetry,
        ):
            modules_group.add(sw)
        page.add(modules_group)

        sys_group = Adw.PreferencesGroup(title="Система и безопасность")

        self._downloads_row = Adw.ActionRow(
            title="Папка загрузок Share",
            subtitle="~/Downloads/AllInOne",
        )
        open_btn = Gtk.Button(label="Открыть")
        open_btn.set_valign(Gtk.Align.CENTER)
        open_btn.connect("clicked", lambda *_: self._open_downloads_dir())
        self._downloads_row.add_suffix(open_btn)
        sys_group.add(self._downloads_row)

        self._portal_row = Adw.ActionRow(
            title="Разрешение слайдов Wayland (Remote Desktop)",
            subtitle="Проверка…",
        )
        reset_portal_btn = Gtk.Button(label="Сбросить токен")
        reset_portal_btn.set_valign(Gtk.Align.CENTER)
        reset_portal_btn.connect("clicked", lambda *_: self._handle_clear_portal_token())
        self._portal_row.add_suffix(reset_portal_btn)
        sys_group.add(self._portal_row)

        daemon_row = Adw.ActionRow(
            title="Фоновый сервис (systemd --user)",
            subtitle="allinone-daemon.service",
        )
        restart_btn = Gtk.Button(label="Перезапустить")
        restart_btn.set_valign(Gtk.Align.CENTER)
        restart_btn.connect("clicked", lambda *_: self._control_daemon("restart"))
        daemon_row.add_suffix(restart_btn)
        sys_group.add(daemon_row)

        pair_row = Adw.ActionRow(
            title="Спаривание и TLS-отпечаток",
            subtitle="Обновить токен и SHA-256 отпечаток сертификата S24",
        )
        pair_btns = Gtk.Box(orientation=Gtk.Orientation.HORIZONTAL, spacing=6)
        pair_btns.set_valign(Gtk.Align.CENTER)
        repair_btn = Gtk.Button(label="Переспарить…")
        repair_btn.connect("clicked", lambda *_: self._open_pair_dialog())
        unpair_btn = Gtk.Button(label="Удалить")
        unpair_btn.add_css_class("destructive-action")
        unpair_btn.connect("clicked", lambda *_: self._confirm_unpair())
        pair_btns.append(repair_btn)
        pair_btns.append(unpair_btn)
        pair_row.add_suffix(pair_btns)
        sys_group.add(pair_row)
        page.add(sys_group)

        self._view_stack.add_titled_with_icon(
            page, "settings", "Настройки", "emblem-system-symbolic"
        )

    def _make_setting_switch(self, key: str, title: str, subtitle: str) -> Adw.SwitchRow:
        row = Adw.SwitchRow(title=title, subtitle=subtitle)
        row.set_active(True)
        row.connect("notify::active", self._on_setting_toggled, key)
        return row

    # ------------------------------------------------------------------ State updates
    def _show_toast(self, message: str) -> None:
        self._toast_overlay.add_toast(Adw.Toast.new(message))

    def _on_periodic_refresh(self) -> bool:
        if self.is_visible() and not self._refresh_in_flight:
            self._refresh_dashboard(refresh_route=False)
        return True

    def _refresh_dashboard(self, *, refresh_route: bool) -> None:
        self._refresh_in_flight = True
        self._refresh_btn.set_sensitive(False)

        def _on_ok(data: dict[str, Any]) -> None:
            self._refresh_in_flight = False
            self._refresh_btn.set_sensitive(True)
            self._apply_dashboard(data)

        def _on_err(exc: Exception) -> None:
            self._refresh_in_flight = False
            self._refresh_btn.set_sensitive(True)
            self._show_toast(f"Ошибка обновления: {exc}")

        run_async_in_thread(
            lambda: self._backend.fetch_dashboard(refresh=refresh_route),
            on_success=_on_ok,
            on_error=_on_err,
        )

    def _set_pill(self, label: Gtk.Label, text: str, style: str) -> None:
        label.set_text(text)
        for cls in ("pill-active", "pill-info", "pill-warn", "pill-muted"):
            label.remove_css_class(cls)
        label.add_css_class(style)

    def _apply_dashboard(self, data: dict[str, Any]) -> None:
        self._latest_dashboard = data
        status = data.get("status") or {}
        daemon_running = bool(status.get("daemon_running"))
        paired = bool(status.get("paired"))

        self._daemon_banner.set_revealed(not daemon_running)
        self._overview_stack.set_visible_child_name("paired" if paired else "unpaired")

        if paired:
            dev_name = str(status.get("device_name") or "Galaxy S24")
            fp = str(status.get("cert_sha256_prefix") or "")
            route = status.get("route")
            self._device_row.set_title(dev_name)
            if route:
                self._device_row.set_subtitle(
                    f"{route['host']}:{route['port']} · {route['source']} · fp:{fp}…"
                )
                pill_style = (
                    "pill-active"
                    if route["kind"] in ("usb", "local_wifi")
                    else "pill-info"
                )
                self._set_pill(
                    self._transport_pill,
                    f"{route['label']} · {route['latency_ms']} мс",
                    pill_style,
                )
            else:
                self._device_row.set_subtitle(
                    f"Недоступен по USB, Wi-Fi и WireGuard · fp:{fp}…"
                )
                self._set_pill(self._transport_pill, "Отключён", "pill-muted")

            dev_st = status.get("device_status")
            if dev_st:
                chg = "заряжается" if dev_st.get("is_charging") else "от батареи"
                dav = "WebDAV вкл" if dev_st.get("webdav_enabled") else "WebDAV выкл"
                self._bridge_row.set_subtitle(
                    f"Батарея {dev_st.get('battery_percent')}% ({chg}) · {dav} · {dev_st.get('access_policy')}"
                )
            else:
                self._bridge_row.set_subtitle("Нет активного ответа /api/status")

            if status.get("ws_connected"):
                self._set_pill(self._ws_pill, "WSS подключён", "pill-active")
            elif daemon_running:
                self._set_pill(self._ws_pill, "WSS ожидание", "pill-warn")
            else:
                self._set_pill(self._ws_pill, "Демон остановлен", "pill-muted")

            # Mount row
            gvfs_mounted = bool(status.get("gvfs_mounted"))
            gvfs_path = status.get("gvfs_path")
            dav_uri = str(status.get("dav_uri") or "dav://127.0.0.1:18080/dav/")
            if gvfs_mounted and gvfs_path:
                self._mount_row.set_subtitle(f"Примонтирован: {gvfs_path}")
                self._mount_btn.set_label("Открыть в Файлах")
                self._umount_btn.set_visible(True)
            else:
                self._mount_row.set_subtitle(f"Не примонтирован · {dav_uri}")
                self._mount_btn.set_label("Примонтировать")
                self._umount_btn.set_visible(False)

        # Laptop telemetry
        tel = status.get("laptop_telemetry")
        if tel:
            chg = "заряжается" if tel.get("is_charging") else "от батареи"
            limit = tel.get("charge_limit_percent")
            limit_str = f" · лимит {limit}%" if limit is not None else ""
            self._laptop_batt_row.set_subtitle(
                f"{tel.get('battery_percent')}% ({chg}){limit_str} · uptime {_format_uptime_sec(tel.get('uptime_sec', 0))}"
            )
            cpu = f"{tel['cpu_temp_c']}°C" if tel.get("cpu_temp_c") is not None else "—"
            fan = f"{tel['fan_rpm']} RPM" if tel.get("fan_rpm") is not None else "—"
            self._laptop_therm_row.set_subtitle(f"CPU {cpu} · Кулер {fan}")
            asus_p = tel.get("power_profile") or "—"
            gnome_m = tel.get("system_power_mode") or "—"
            gpu_m = tel.get("gpu_mode") or "—"
            self._laptop_mode_row.set_subtitle(
                f"asusctl: {asus_p} · GNOME: {gnome_m} · GPU: {gpu_m}"
            )

        # Activity lists
        self._rebuild_clipboard_list(data.get("clipboard_history") or [])
        self._rebuild_share_list(data.get("share_history") or [])
        self._rebuild_events_list(data.get("events") or [])

        # Settings
        dl_dir = str(status.get("downloads_dir") or "~/Downloads/AllInOne")
        self._downloads_row.set_subtitle(dl_dir)

        has_token = bool(data.get("has_remote_restore_token"))
        self._portal_row.set_subtitle(
            "Токен сохранён — окно Remote Desktop больше не запрашивается"
            if has_token
            else "Токен ещё не сохранён (появится после первого нажатия слайда)"
        )

        settings = data.get("settings")
        if isinstance(settings, dict):
            self._syncing_switches = True
            try:
                self._sw_clip_in.set_active(bool(settings.get("clipboard_auto_apply", True)))
                self._sw_clip_out.set_active(bool(settings.get("clipboard_auto_push", True)))
                self._sw_share_open.set_active(bool(settings.get("share_auto_open_urls", True)))
                self._sw_call_pause.set_active(bool(settings.get("call_pause_media", True)))
                self._sw_dnd.set_active(bool(settings.get("dnd_sync_enabled", True)))
                self._sw_telemetry.set_active(bool(settings.get("telemetry_enabled", True)))
            finally:
                self._syncing_switches = False

    def _rebuild_clipboard_list(self, items: list[dict[str, Any]]) -> None:
        _clear_listbox_group(self._clip_group, self._clip_rows)
        if not items:
            row = Adw.ActionRow(title="История пуста", subtitle="Скопированные тексты и скриншоты появятся здесь")
            self._clip_rows.append(row)
            self._clip_group.add(row)
            return

        for item in items[:15]:
            sensitive = bool(item.get("sensitive"))
            raw_text = str(item.get("text") or "")
            preview = "••••••••••••" if sensitive else raw_text.replace("\n", " ")[:90]
            direction = "← Получено" if item.get("direction") == "incoming" else "→ Отправлено"
            ts = _format_ts(int(item.get("timestamp_ms") or 0))
            row = Adw.ActionRow(
                title=GLib.markup_escape_text(preview),
                subtitle=f"{direction} · {item.get('peer', 'S24')} · {ts}",
            )
            if not raw_text.startswith("[Image "):
                copy_btn = Gtk.Button(icon_name="edit-copy-symbolic")
                copy_btn.set_valign(Gtk.Align.CENTER)
                copy_btn.set_tooltip_text("Скопировать в буфер Wayland")
                copy_btn.connect("clicked", lambda _b, t=raw_text: self._copy_local(t))
                row.add_suffix(copy_btn)
            self._clip_rows.append(row)
            self._clip_group.add(row)

    def _rebuild_share_list(self, items: list[dict[str, Any]]) -> None:
        _clear_listbox_group(self._share_group, self._share_rows)
        if not items:
            row = Adw.ActionRow(
                title="Входящих файлов пока нет",
                subtitle="Поделитесь фото, файлом или ссылкой с Galaxy S24 через AllInOne",
            )
            self._share_rows.append(row)
            self._share_group.add(row)
            return

        for item in items[:15]:
            kind = str(item.get("kind") or "file").upper()
            title = str(item.get("title") or "Элемент")
            detail = str(item.get("detail") or "")
            ts = _format_ts(int(item.get("timestamp_ms") or 0))
            row = Adw.ActionRow(
                title=GLib.markup_escape_text(title),
                subtitle=GLib.markup_escape_text(f"{kind} · {detail} · {ts}"),
            )
            local_path = item.get("local_path")
            if local_path:
                open_btn = Gtk.Button(icon_name="document-open-symbolic")
                open_btn.set_valign(Gtk.Align.CENTER)
                open_btn.set_tooltip_text("Открыть файл")
                open_btn.connect("clicked", lambda _b, p=str(local_path): self._backend.open_path_or_uri(p))
                row.add_suffix(open_btn)
            self._share_rows.append(row)
            self._share_group.add(row)

    def _rebuild_events_list(self, items: list[dict[str, Any]]) -> None:
        _clear_listbox_group(self._events_group, self._event_rows)
        if not items:
            row = Adw.ActionRow(title="Событий пока нет", subtitle="Входящие звонки, 2FA-коды и переключения DND")
            self._event_rows.append(row)
            self._events_group.add(row)
            return

        for ev in items[:12]:
            ts = _format_ts(int(ev.get("timestamp_ms") or 0))
            row = Adw.ActionRow(
                title=GLib.markup_escape_text(str(ev.get("title") or "")),
                subtitle=GLib.markup_escape_text(f"{ev.get('detail', '')} · {ts}"),
            )
            self._event_rows.append(row)
            self._events_group.add(row)

    # ------------------------------------------------------------------ Actions
    def _handle_mount_or_open(self) -> None:
        status = self._latest_dashboard.get("status") or {}
        if status.get("gvfs_mounted") and status.get("gvfs_path"):
            self._backend.open_path_or_uri(str(status["gvfs_path"]))
            return

        self._mount_btn.set_sensitive(False)

        def _ok(res: dict[str, Any]) -> None:
            self._mount_btn.set_sensitive(True)
            if res.get("ok"):
                self._show_toast("Диск S24 примонтирован в GNOME Files")
            else:
                self._show_toast(str(res.get("message") or "Не удалось примонтировать"))
            self._refresh_dashboard(refresh_route=False)

        def _err(exc: Exception) -> None:
            self._mount_btn.set_sensitive(True)
            self._show_toast(f"Ошибка монтирования: {exc}")

        run_async_in_thread(
            lambda: self._backend.mount(open_files=True),
            on_success=_ok,
            on_error=_err,
        )

    def _handle_umount(self) -> None:
        run_async_in_thread(
            lambda: self._backend.umount(),
            on_success=lambda _r: (
                self._show_toast("Диск S24 размонтирован"),
                self._refresh_dashboard(refresh_route=False),
            ),
            on_error=lambda exc: self._show_toast(f"Ошибка размонтирования: {exc}"),
        )

    def _handle_ring(self, *, stop: bool) -> None:
        run_async_in_thread(
            lambda: self._backend.ring(stop=stop, duration_sec=30),
            on_success=lambda _r: self._show_toast(
                "Сигнал остановлен" if stop else "Телефон звонит (30 с)…"
            ),
            on_error=lambda exc: self._show_toast(f"Ошибка: {exc}"),
        )

    def _handle_push_wayland_clipboard(self) -> None:
        run_async_in_thread(
            lambda: self._backend.push_clipboard(None),
            on_success=lambda res: (
                self._show_toast(
                    "Буфер отправлен на S24" if res.get("sent") else "WSS не подключён"
                ),
                self._refresh_dashboard(refresh_route=False),
            ),
            on_error=lambda exc: self._show_toast(str(exc)),
        )

    def _handle_send_entry_text(self) -> None:
        text = self._clip_entry.get_text().strip()
        if not text:
            return
        sensitive = self._clip_sensitive_switch.get_active()

        def _ok(res: dict[str, Any]) -> None:
            if res.get("sent"):
                self._clip_entry.set_text("")
                self._show_toast("Текст отправлен на S24")
                self._refresh_dashboard(refresh_route=False)
            else:
                self._show_toast("WSS не подключён к S24")

        run_async_in_thread(
            lambda: self._backend.push_clipboard(text, sensitive=sensitive),
            on_success=_ok,
            on_error=lambda exc: self._show_toast(f"Ошибка отправки: {exc}"),
        )

    def _handle_pull_clipboard(self) -> None:
        run_async_in_thread(
            lambda: self._backend.pull_clipboard(),
            on_success=lambda res: self._show_toast(
                "Запрос буфера отправлен на S24" if res.get("requested") else "WSS не подключён"
            ),
            on_error=lambda exc: self._show_toast(f"Ошибка: {exc}"),
        )

    def _copy_local(self, text: str) -> None:
        run_async_in_thread(
            lambda: self._backend.copy_local_text(text),
            on_success=lambda _ok: self._show_toast("Скопировано в буфер Wayland"),
            on_error=lambda exc: self._show_toast(f"Ошибка: {exc}"),
        )

    def _handle_push_telemetry(self) -> None:
        run_async_in_thread(
            lambda: self._backend.push_telemetry(),
            on_success=lambda _r: (
                self._show_toast("Телеметрия обновлена и отправлена на S24"),
                self._refresh_dashboard(refresh_route=False),
            ),
            on_error=lambda exc: self._show_toast(f"Ошибка: {exc}"),
        )

    def _handle_probe_routes(self) -> None:
        def _ok(res: dict[str, Any]) -> None:
            _clear_listbox_group(self._routes_group, self._route_rows)
            routes = res.get("routes") or []
            if not routes:
                row = Adw.ActionRow(title="Кандидаты маршрутов не найдены")
                self._route_rows.append(row)
                self._routes_group.add(row)
                return
            for item in routes:
                ok = bool(item.get("ok"))
                detail = (
                    f"{item['latency_ms']} мс · {item['source']}"
                    if ok
                    else f"{item['source']} · {item.get('error') or 'недоступен'}"
                )
                row = Adw.ActionRow(
                    title=f"P{item['priority_rank']} · {item['label']} ({item['host']}:{item['port']})",
                    subtitle=GLib.markup_escape_text(detail),
                )
                badge = Gtk.Label(label="OK" if ok else "FAIL")
                badge.set_valign(Gtk.Align.CENTER)
                badge.add_css_class("status-pill")
                badge.add_css_class("pill-active" if ok else "pill-muted")
                row.add_suffix(badge)
                self._route_rows.append(row)
                self._routes_group.add(row)
            self._show_toast(f"Проверено маршрутов: {len(routes)}")

        run_async_in_thread(
            lambda: self._backend.fetch_routes(),
            on_success=_ok,
            on_error=lambda exc: self._show_toast(f"Ошибка диагностики: {exc}"),
        )

    def _on_setting_toggled(self, switch: Adw.SwitchRow, _pspec, key: str) -> None:
        if self._syncing_switches:
            return
        value = bool(switch.get_active())
        run_async_in_thread(
            lambda: self._backend.update_settings({key: value}),
            on_success=lambda _r: self._show_toast("Настройки применены"),
            on_error=lambda exc: self._show_toast(f"Ошибка сохранения: {exc}"),
        )

    def _handle_clear_portal_token(self) -> None:
        run_async_in_thread(
            lambda: self._backend.clear_remote_token(),
            on_success=lambda _r: (
                self._show_toast("Токен Remote Desktop сброшен"),
                self._refresh_dashboard(refresh_route=False),
            ),
            on_error=lambda exc: self._show_toast(f"Ошибка: {exc}"),
        )

    def _control_daemon(self, action: str) -> None:
        run_async_in_thread(
            lambda: self._backend.control_systemd_daemon(action),
            on_success=lambda _ok: (
                self._show_toast("Демон перезапущен" if action == "restart" else "Демон запущен"),
                self._refresh_dashboard(refresh_route=True),
            ),
            on_error=lambda exc: self._show_toast(f"systemd: {exc}"),
        )

    def _open_pair_dialog(self) -> None:
        def _submit(raw_json: str) -> None:
            run_async_in_thread(
                lambda: self._backend.pair(raw_json),
                on_success=lambda res: (
                    self._show_toast(f"Спарено с {res.get('device_name', 'S24')}"),
                    self._refresh_dashboard(refresh_route=True),
                ),
                on_error=lambda exc: self._show_toast(f"Ошибка спаривания: {exc}"),
            )

        dialog = PairDialog(on_submit=_submit)
        dialog.present(self)

    def _confirm_unpair(self) -> None:
        dlg = Adw.AlertDialog(
            heading="Удалить спаривание?",
            body="Токен и SHA-256 отпечаток сертификата будут удалены из GNOME Keyring.",
        )
        dlg.add_response("cancel", "Отмена")
        dlg.add_response("unpair", "Удалить")
        dlg.set_response_appearance("unpair", Adw.ResponseAppearance.DESTRUCTIVE)
        dlg.set_default_response("cancel")
        dlg.set_close_response("cancel")

        def _on_response(_d, resp: str) -> None:
            if resp != "unpair":
                return
            run_async_in_thread(
                lambda: self._backend.unpair(),
                on_success=lambda _r: (
                    self._show_toast("Спаривание удалено"),
                    self._refresh_dashboard(refresh_route=False),
                ),
                on_error=lambda exc: self._show_toast(f"Ошибка: {exc}"),
            )

        dlg.connect("response", _on_response)
        dlg.present(self)

    def _open_downloads_dir(self) -> None:
        status = self._latest_dashboard.get("status") or {}
        dl = Path(str(status.get("downloads_dir") or "~/Downloads/AllInOne")).expanduser()
        dl.mkdir(parents=True, exist_ok=True)
        self._backend.open_path_or_uri(str(dl))
