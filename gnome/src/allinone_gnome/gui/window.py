"""Main GTK4 + Libadwaita window for the AllInOne GNOME companion."""

from __future__ import annotations

from datetime import datetime
from pathlib import Path
from typing import Any

import gi

gi.require_version("Gtk", "4.0")
gi.require_version("Adw", "1")
from gi.repository import Adw, Gio, GLib, Gtk

from .backend import GuiBackend, load_saved_language, run_async_in_thread
from .dialogs import PairDialog
from .i18n import LANGUAGE_CHOICES, Translator


def _clear_listbox_group(group: Adw.PreferencesGroup, rows: list[Gtk.Widget]) -> None:
    for row in rows:
        group.remove(row)
    rows.clear()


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
        self._translator = Translator(load_saved_language())
        self._latest_dashboard: dict[str, Any] = {}
        self._syncing_controls = False
        self._refresh_in_flight = False

        self._clip_rows: list[Gtk.Widget] = []
        self._share_rows: list[Gtk.Widget] = []
        self._event_rows: list[Gtk.Widget] = []
        self._route_rows: list[Gtk.Widget] = []

        self.set_default_size(780, 680)
        self.set_size_request(460, 460)

        # Register window actions once
        act_pair = Gio.SimpleAction.new("pair", None)
        act_pair.connect("activate", lambda *_: self._open_pair_dialog())
        self.add_action(act_pair)

        act_restart = Gio.SimpleAction.new("restart-daemon", None)
        act_restart.connect("activate", lambda *_: self._control_daemon("restart"))
        self.add_action(act_restart)

        self._build_ui(active_page="overview")
        self._refresh_dashboard(refresh_route=False)
        self._timer_id = GLib.timeout_add_seconds(4, self._on_periodic_refresh)
        self.connect("close-request", self._on_close_request)

    @property
    def translator(self) -> Translator:
        return self._translator

    def _t(self, key: str, **kwargs: object) -> str:
        return self._translator.t(key, **kwargs)

    def _m(self, key: str, **kwargs: object) -> str:
        """Return Pango-markup-safe translated string for Adw row/group titles."""
        return GLib.markup_escape_text(self._translator.t(key, **kwargs))

    def _on_close_request(self, *_args) -> bool:
        if self._timer_id:
            GLib.source_remove(self._timer_id)
            self._timer_id = 0
        return False

    def _rebuild_for_language(self, language_choice: str) -> None:
        current_page = self._view_stack.get_visible_child_name() or "settings"
        self._translator = Translator(language_choice)
        self._clip_rows.clear()
        self._share_rows.clear()
        self._event_rows.clear()
        self._route_rows.clear()
        self._build_ui(active_page=current_page)
        if self._latest_dashboard:
            self._apply_dashboard(self._latest_dashboard)

    def _build_ui(self, *, active_page: str = "overview") -> None:
        t = self._t
        self._toast_overlay = Adw.ToastOverlay()
        toolbar_view = Adw.ToolbarView()

        header = Adw.HeaderBar()
        self._view_stack = Adw.ViewStack()

        switcher = Adw.ViewSwitcher()
        switcher.set_stack(self._view_stack)
        switcher.set_policy(Adw.ViewSwitcherPolicy.WIDE)
        header.set_title_widget(switcher)

        self._refresh_btn = Gtk.Button(icon_name="view-refresh-symbolic")
        self._refresh_btn.set_tooltip_text(t("tooltip_refresh"))
        self._refresh_btn.connect("clicked", lambda *_: self._refresh_dashboard(refresh_route=True))
        header.pack_start(self._refresh_btn)

        menu = Gio.Menu()
        menu.append(t("menu_pair"), "win.pair")
        menu.append(t("menu_restart_daemon"), "win.restart-daemon")
        menu.append(t("menu_about"), "app.about")

        menu_btn = Gtk.MenuButton(icon_name="open-menu-symbolic", menu_model=menu)
        menu_btn.set_tooltip_text(t("tooltip_menu"))
        header.pack_end(menu_btn)

        toolbar_view.add_top_bar(header)

        self._daemon_banner = Adw.Banner(title=t("banner_daemon_stopped"))
        self._daemon_banner.set_button_label(t("btn_start"))
        self._daemon_banner.connect("button-clicked", lambda *_: self._control_daemon("start"))
        self._daemon_banner.set_revealed(False)

        root_box = Gtk.Box(orientation=Gtk.Orientation.VERTICAL, spacing=0)
        root_box.append(self._daemon_banner)
        root_box.append(self._view_stack)

        self._build_overview_page()
        self._build_activity_page()
        self._build_routes_page()
        self._build_settings_page()
        self._view_stack.set_visible_child_name(active_page)

        switcher_bar = Adw.ViewSwitcherBar()
        switcher_bar.set_stack(self._view_stack)
        toolbar_view.add_bottom_bar(switcher_bar)

        toolbar_view.set_content(root_box)
        self._toast_overlay.set_child(toolbar_view)
        self.set_content(self._toast_overlay)

    # ------------------------------------------------------------------ Page 1: Overview
    def _build_overview_page(self) -> None:
        t = self._t
        m = self._m
        self._overview_stack = Gtk.Stack()

        unpaired = Adw.StatusPage()
        unpaired.set_icon_name("phone-symbolic")
        unpaired.set_title(t("unpaired_title"))
        unpaired.set_description(m("unpaired_desc"))
        pair_btn = Gtk.Button(label=t("btn_pair_device"))
        pair_btn.add_css_class("suggested-action")
        pair_btn.add_css_class("pill")
        pair_btn.set_halign(Gtk.Align.CENTER)
        pair_btn.connect("clicked", lambda *_: self._open_pair_dialog())
        unpaired.set_child(pair_btn)
        self._overview_stack.add_named(unpaired, "unpaired")

        page = Adw.PreferencesPage()

        dev_group = Adw.PreferencesGroup(title=m("group_device"))

        self._device_row = Adw.ActionRow(title="Galaxy S24", subtitle=m("row_checking_route"))
        self._device_row.add_prefix(Gtk.Image.new_from_icon_name("phone-symbolic"))
        self._transport_pill = Gtk.Label(label=t("pill_waiting"))
        self._transport_pill.set_valign(Gtk.Align.CENTER)
        self._transport_pill.add_css_class("status-pill")
        self._transport_pill.add_css_class("pill-muted")
        self._device_row.add_suffix(self._transport_pill)
        dev_group.add(self._device_row)

        self._bridge_row = Adw.ActionRow(title=m("row_bridge_state"), subtitle="—")
        self._bridge_row.add_prefix(Gtk.Image.new_from_icon_name("network-transmit-receive-symbolic"))
        self._ws_pill = Gtk.Label(label="WSS —")
        self._ws_pill.set_valign(Gtk.Align.CENTER)
        self._ws_pill.add_css_class("status-pill")
        self._ws_pill.add_css_class("pill-muted")
        self._bridge_row.add_suffix(self._ws_pill)
        dev_group.add(self._bridge_row)
        page.add(dev_group)

        actions_group = Adw.PreferencesGroup(title=m("group_actions"))

        self._mount_row = Adw.ActionRow(
            title=m("row_mount_title"),
            subtitle="dav://127.0.0.1:18080/dav/",
        )
        self._mount_row.add_prefix(Gtk.Image.new_from_icon_name("folder-remote-symbolic"))
        mount_box = Gtk.Box(orientation=Gtk.Orientation.HORIZONTAL, spacing=6)
        mount_box.set_valign(Gtk.Align.CENTER)

        self._mount_btn = Gtk.Button(label=t("btn_mount"))
        self._mount_btn.add_css_class("suggested-action")
        self._mount_btn.connect("clicked", lambda *_: self._handle_mount_or_open())
        mount_box.append(self._mount_btn)

        self._umount_btn = Gtk.Button(icon_name="media-eject-symbolic")
        self._umount_btn.set_tooltip_text(t("tooltip_umount"))
        self._umount_btn.set_visible(False)
        self._umount_btn.connect("clicked", lambda *_: self._handle_umount())
        mount_box.append(self._umount_btn)
        self._mount_row.add_suffix(mount_box)
        actions_group.add(self._mount_row)

        ring_row = Adw.ActionRow(title=m("row_ring_title"), subtitle=m("row_ring_sub"))
        ring_row.add_prefix(Gtk.Image.new_from_icon_name("audio-volume-high-symbolic"))
        ring_box = Gtk.Box(orientation=Gtk.Orientation.HORIZONTAL, spacing=6)
        ring_box.set_valign(Gtk.Align.CENTER)
        ring_start_btn = Gtk.Button(label=t("btn_ring"))
        ring_start_btn.connect("clicked", lambda *_: self._handle_ring(stop=False))
        ring_stop_btn = Gtk.Button(label=t("btn_stop"))
        ring_stop_btn.connect("clicked", lambda *_: self._handle_ring(stop=True))
        ring_box.append(ring_start_btn)
        ring_box.append(ring_stop_btn)
        ring_row.add_suffix(ring_box)
        actions_group.add(ring_row)

        clip_quick_row = Adw.ActionRow(
            title=m("row_clip_quick_title"),
            subtitle=m("row_clip_quick_sub"),
        )
        clip_quick_row.add_prefix(Gtk.Image.new_from_icon_name("edit-paste-symbolic"))
        clip_box = Gtk.Box(orientation=Gtk.Orientation.HORIZONTAL, spacing=6)
        clip_box.set_valign(Gtk.Align.CENTER)
        clip_push_btn = Gtk.Button(label=t("btn_send"))
        clip_push_btn.connect("clicked", lambda *_: self._handle_push_wayland_clipboard())
        clip_pull_btn = Gtk.Button(label=t("btn_pull"))
        clip_pull_btn.connect("clicked", lambda *_: self._handle_pull_clipboard())
        clip_box.append(clip_push_btn)
        clip_box.append(clip_pull_btn)
        clip_quick_row.add_suffix(clip_box)
        actions_group.add(clip_quick_row)
        page.add(actions_group)

        laptop_group = Adw.PreferencesGroup(title=m("group_laptop"))
        push_tel_btn = Gtk.Button(label=t("btn_push_s24"))
        push_tel_btn.set_valign(Gtk.Align.CENTER)
        push_tel_btn.connect("clicked", lambda *_: self._handle_push_telemetry())
        laptop_group.set_header_suffix(push_tel_btn)

        self._laptop_batt_row = Adw.ActionRow(title=m("row_laptop_batt"), subtitle="—")
        self._laptop_batt_row.add_prefix(Gtk.Image.new_from_icon_name("battery-good-symbolic"))
        laptop_group.add(self._laptop_batt_row)

        self._laptop_therm_row = Adw.ActionRow(title=m("row_laptop_therm"), subtitle="—")
        self._laptop_therm_row.add_prefix(Gtk.Image.new_from_icon_name("sensors-temperature-symbolic"))
        laptop_group.add(self._laptop_therm_row)

        self._laptop_mode_row = Adw.ActionRow(title=m("row_laptop_mode"), subtitle="—")
        self._laptop_mode_row.add_prefix(Gtk.Image.new_from_icon_name("preferences-system-symbolic"))
        laptop_group.add(self._laptop_mode_row)
        page.add(laptop_group)

        self._overview_stack.add_named(page, "paired")
        self._view_stack.add_titled_with_icon(
            self._overview_stack, "overview", t("tab_overview"), "phone-symbolic"
        )

    # ------------------------------------------------------------------ Page 2: Activity
    def _build_activity_page(self) -> None:
        t = self._t
        m = self._m
        page = Adw.PreferencesPage()

        send_group = Adw.PreferencesGroup(title=m("group_send_text"))
        self._clip_entry = Adw.EntryRow(title=m("entry_clip_title"))
        self._clip_entry.set_show_apply_button(True)
        self._clip_entry.connect("apply", lambda *_: self._handle_send_entry_text())
        send_group.add(self._clip_entry)

        self._clip_sensitive_switch = Adw.SwitchRow(
            title=m("sw_clip_sensitive_title"),
            subtitle=m("sw_clip_sensitive_sub"),
        )
        send_group.add(self._clip_sensitive_switch)
        page.add(send_group)

        self._clip_group = Adw.PreferencesGroup(title=m("group_clip_history"))
        page.add(self._clip_group)

        self._share_group = Adw.PreferencesGroup(title=m("group_shares"))
        open_dl_btn = Gtk.Button(label=t("btn_open_folder"))
        open_dl_btn.set_valign(Gtk.Align.CENTER)
        open_dl_btn.connect("clicked", lambda *_: self._open_downloads_dir())
        self._share_group.set_header_suffix(open_dl_btn)
        page.add(self._share_group)

        self._events_group = Adw.PreferencesGroup(title=m("group_events"))
        page.add(self._events_group)

        self._view_stack.add_titled_with_icon(
            page, "activity", t("tab_activity"), "folder-download-symbolic"
        )

    # ------------------------------------------------------------------ Page 3: Routes
    def _build_routes_page(self) -> None:
        t = self._t
        m = self._m
        page = Adw.PreferencesPage()
        self._routes_group = Adw.PreferencesGroup(
            title=m("group_routes"),
            description=m("group_routes_desc"),
        )

        btn_box = Gtk.Box(orientation=Gtk.Orientation.HORIZONTAL, spacing=6)
        btn_box.set_valign(Gtk.Align.CENTER)
        probe_btn = Gtk.Button(label=t("btn_probe_all"))
        probe_btn.add_css_class("suggested-action")
        probe_btn.connect("clicked", lambda *_: self._handle_probe_routes())
        btn_box.append(probe_btn)
        self._routes_group.set_header_suffix(btn_box)

        placeholder = Adw.ActionRow(
            title=m("routes_placeholder_title"),
            subtitle=m("routes_placeholder_sub"),
        )
        self._route_rows.append(placeholder)
        self._routes_group.add(placeholder)
        page.add(self._routes_group)

        self._view_stack.add_titled_with_icon(
            page, "routes", t("tab_routes"), "network-wired-symbolic"
        )

    # ------------------------------------------------------------------ Page 4: Settings
    def _build_settings_page(self) -> None:
        t = self._t
        m = self._m
        page = Adw.PreferencesPage()

        # Language selector group
        appearance_group = Adw.PreferencesGroup(title=m("group_appearance"))
        self._lang_combo = Adw.ComboRow(
            title=m("row_language_title"),
            subtitle=m("row_language_sub"),
        )
        lang_model = Gtk.StringList.new(self._translator.language_display_labels())
        self._lang_combo.set_model(lang_model)
        self._syncing_controls = True
        try:
            self._lang_combo.set_selected(LANGUAGE_CHOICES.index(self._translator.choice))
        finally:
            self._syncing_controls = False
        self._lang_combo.connect("notify::selected", self._on_language_selected)
        appearance_group.add(self._lang_combo)
        page.add(appearance_group)

        modules_group = Adw.PreferencesGroup(title=m("group_modules"))
        self._sw_clip_in = self._make_setting_switch(
            "clipboard_auto_apply", m("sw_clip_in_title"), m("sw_clip_in_sub")
        )
        self._sw_clip_out = self._make_setting_switch(
            "clipboard_auto_push", m("sw_clip_out_title"), m("sw_clip_out_sub")
        )
        self._sw_share_open = self._make_setting_switch(
            "share_auto_open_urls", m("sw_share_open_title"), m("sw_share_open_sub")
        )
        self._sw_call_pause = self._make_setting_switch(
            "call_pause_media", m("sw_call_pause_title"), m("sw_call_pause_sub")
        )
        self._sw_dnd = self._make_setting_switch(
            "dnd_sync_enabled", m("sw_dnd_title"), m("sw_dnd_sub")
        )
        self._sw_telemetry = self._make_setting_switch(
            "telemetry_enabled", m("sw_telemetry_title"), m("sw_telemetry_sub")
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

        sys_group = Adw.PreferencesGroup(title=m("group_system"))

        self._downloads_row = Adw.ActionRow(
            title=m("row_downloads_title"),
            subtitle="~/Downloads/AllInOne",
        )
        open_btn = Gtk.Button(label=t("btn_open"))
        open_btn.set_valign(Gtk.Align.CENTER)
        open_btn.connect("clicked", lambda *_: self._open_downloads_dir())
        self._downloads_row.add_suffix(open_btn)
        sys_group.add(self._downloads_row)

        self._portal_row = Adw.ActionRow(
            title=m("row_portal_title"),
            subtitle=m("row_checking_route"),
        )
        reset_portal_btn = Gtk.Button(label=t("btn_reset_token"))
        reset_portal_btn.set_valign(Gtk.Align.CENTER)
        reset_portal_btn.connect("clicked", lambda *_: self._handle_clear_portal_token())
        self._portal_row.add_suffix(reset_portal_btn)
        sys_group.add(self._portal_row)

        daemon_row = Adw.ActionRow(
            title=m("row_daemon_title"),
            subtitle="allinone-daemon.service",
        )
        restart_btn = Gtk.Button(label=t("btn_restart"))
        restart_btn.set_valign(Gtk.Align.CENTER)
        restart_btn.connect("clicked", lambda *_: self._control_daemon("restart"))
        daemon_row.add_suffix(restart_btn)
        sys_group.add(daemon_row)

        pair_row = Adw.ActionRow(
            title=m("row_pair_title"),
            subtitle=m("row_pair_sub"),
        )
        pair_btns = Gtk.Box(orientation=Gtk.Orientation.HORIZONTAL, spacing=6)
        pair_btns.set_valign(Gtk.Align.CENTER)
        repair_btn = Gtk.Button(label=t("btn_repair"))
        repair_btn.connect("clicked", lambda *_: self._open_pair_dialog())
        unpair_btn = Gtk.Button(label=t("btn_remove"))
        unpair_btn.add_css_class("destructive-action")
        unpair_btn.connect("clicked", lambda *_: self._confirm_unpair())
        pair_btns.append(repair_btn)
        pair_btns.append(unpair_btn)
        pair_row.add_suffix(pair_btns)
        sys_group.add(pair_row)
        page.add(sys_group)

        self._view_stack.add_titled_with_icon(
            page, "settings", t("tab_settings"), "emblem-system-symbolic"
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
            self._show_toast(self._t("toast_refresh_err", err=exc))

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
        t = self._t
        self._latest_dashboard = data
        status = data.get("status") or {}
        daemon_running = bool(status.get("daemon_running"))
        paired = bool(status.get("paired"))

        # Sync language choice if daemon config changed externally
        settings = data.get("settings")
        if isinstance(settings, dict):
            saved_lang = str(settings.get("language") or "system")
            if saved_lang in LANGUAGE_CHOICES and saved_lang != self._translator.choice:
                self._rebuild_for_language(saved_lang)
                return

        self._daemon_banner.set_revealed(not daemon_running)
        self._overview_stack.set_visible_child_name("paired" if paired else "unpaired")

        if paired:
            dev_name = str(status.get("device_name") or "Galaxy S24")
            fp = str(status.get("cert_sha256_prefix") or "")
            route = status.get("route")
            self._device_row.set_title(GLib.markup_escape_text(dev_name))
            if route:
                self._device_row.set_subtitle(
                    GLib.markup_escape_text(
                        f"{route['host']}:{route['port']} · {route['source']} · fp:{fp}…"
                    )
                )
                pill_style = (
                    "pill-active"
                    if route["kind"] in ("usb", "local_wifi")
                    else "pill-info"
                )
                self._set_pill(
                    self._transport_pill,
                    f"{route['label']} · {route['latency_ms']} {t('ms_unit')}",
                    pill_style,
                )
            else:
                self._device_row.set_subtitle(t("sub_unreachable", fp=fp))
                self._set_pill(self._transport_pill, t("pill_disconnected"), "pill-muted")

            dev_st = status.get("device_status")
            if dev_st:
                chg = t("chg_charging") if dev_st.get("is_charging") else t("chg_battery")
                dav = t("dav_on") if dev_st.get("webdav_enabled") else t("dav_off")
                self._bridge_row.set_subtitle(
                    t(
                        "sub_bridge_details",
                        pct=dev_st.get("battery_percent"),
                        chg=chg,
                        dav=dav,
                        policy=dev_st.get("access_policy"),
                    )
                )
            else:
                self._bridge_row.set_subtitle(t("sub_no_api_status"))

            if status.get("ws_connected"):
                self._set_pill(self._ws_pill, t("pill_ws_connected"), "pill-active")
            elif daemon_running:
                self._set_pill(self._ws_pill, t("pill_ws_waiting"), "pill-warn")
            else:
                self._set_pill(self._ws_pill, t("pill_daemon_stopped"), "pill-muted")

            gvfs_mounted = bool(status.get("gvfs_mounted"))
            gvfs_path = status.get("gvfs_path")
            dav_uri = str(status.get("dav_uri") or "dav://127.0.0.1:18080/dav/")
            if gvfs_mounted and gvfs_path:
                self._mount_row.set_subtitle(
                    GLib.markup_escape_text(t("sub_mounted", path=gvfs_path))
                )
                self._mount_btn.set_label(t("btn_open_files"))
                self._umount_btn.set_visible(True)
            else:
                self._mount_row.set_subtitle(
                    GLib.markup_escape_text(t("sub_not_mounted", uri=dav_uri))
                )
                self._mount_btn.set_label(t("btn_mount"))
                self._umount_btn.set_visible(False)

        tel = status.get("laptop_telemetry")
        if tel:
            chg = t("chg_charging") if tel.get("is_charging") else t("chg_battery")
            limit = tel.get("charge_limit_percent")
            limit_str = t("sub_limit", limit=limit) if limit is not None else ""
            uptime_str = t(
                "sub_uptime",
                uptime=self._translator.format_uptime(int(tel.get("uptime_sec", 0))),
            )
            self._laptop_batt_row.set_subtitle(
                f"{tel.get('battery_percent')}% ({chg}){limit_str}{uptime_str}"
            )
            cpu = f"{tel['cpu_temp_c']}°C" if tel.get("cpu_temp_c") is not None else "—"
            fan = f"{tel['fan_rpm']} RPM" if tel.get("fan_rpm") is not None else "—"
            self._laptop_therm_row.set_subtitle(t("sub_thermals", cpu=cpu, fan=fan))
            self._laptop_mode_row.set_subtitle(
                t(
                    "sub_modes",
                    asus=tel.get("power_profile") or "—",
                    gnome=tel.get("system_power_mode") or "—",
                    gpu=tel.get("gpu_mode") or "—",
                )
            )

        self._rebuild_clipboard_list(data.get("clipboard_history") or [])
        self._rebuild_share_list(data.get("share_history") or [])
        self._rebuild_events_list(data.get("events") or [])

        dl_dir = str(status.get("downloads_dir") or "~/Downloads/AllInOne")
        self._downloads_row.set_subtitle(GLib.markup_escape_text(dl_dir))

        has_token = bool(data.get("has_remote_restore_token"))
        self._portal_row.set_subtitle(
            t("sub_portal_saved") if has_token else t("sub_portal_missing")
        )

        if isinstance(settings, dict):
            self._syncing_controls = True
            try:
                self._sw_clip_in.set_active(bool(settings.get("clipboard_auto_apply", True)))
                self._sw_clip_out.set_active(bool(settings.get("clipboard_auto_push", True)))
                self._sw_share_open.set_active(bool(settings.get("share_auto_open_urls", True)))
                self._sw_call_pause.set_active(bool(settings.get("call_pause_media", True)))
                self._sw_dnd.set_active(bool(settings.get("dnd_sync_enabled", True)))
                self._sw_telemetry.set_active(bool(settings.get("telemetry_enabled", True)))
            finally:
                self._syncing_controls = False

    def _rebuild_clipboard_list(self, items: list[dict[str, Any]]) -> None:
        t = self._t
        _clear_listbox_group(self._clip_group, self._clip_rows)
        if not items:
            row = Adw.ActionRow(title=t("empty_clip_title"), subtitle=t("empty_clip_sub"))
            self._clip_rows.append(row)
            self._clip_group.add(row)
            return

        for item in items[:15]:
            sensitive = bool(item.get("sensitive"))
            raw_text = str(item.get("text") or "")
            preview = "••••••••••••" if sensitive else raw_text.replace("\n", " ")[:90]
            direction = (
                t("dir_incoming")
                if item.get("direction") == "incoming"
                else t("dir_outgoing")
            )
            ts = _format_ts(int(item.get("timestamp_ms") or 0))
            row = Adw.ActionRow(
                title=GLib.markup_escape_text(preview),
                subtitle=GLib.markup_escape_text(f"{direction} · {item.get('peer', 'S24')} · {ts}"),
            )
            if not raw_text.startswith("[Image "):
                copy_btn = Gtk.Button(icon_name="edit-copy-symbolic")
                copy_btn.set_valign(Gtk.Align.CENTER)
                copy_btn.set_tooltip_text(t("tooltip_copy_wayland"))
                copy_btn.connect("clicked", lambda _b, txt=raw_text: self._copy_local(txt))
                row.add_suffix(copy_btn)
            self._clip_rows.append(row)
            self._clip_group.add(row)

    def _rebuild_share_list(self, items: list[dict[str, Any]]) -> None:
        t = self._t
        _clear_listbox_group(self._share_group, self._share_rows)
        if not items:
            row = Adw.ActionRow(title=t("empty_shares_title"), subtitle=t("empty_shares_sub"))
            self._share_rows.append(row)
            self._share_group.add(row)
            return

        for item in items[:15]:
            kind = str(item.get("kind") or "file").upper()
            title = str(item.get("title") or "Item")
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
                open_btn.set_tooltip_text(t("tooltip_open_file"))
                open_btn.connect(
                    "clicked", lambda _b, p=str(local_path): self._backend.open_path_or_uri(p)
                )
                row.add_suffix(open_btn)
            self._share_rows.append(row)
            self._share_group.add(row)

    def _rebuild_events_list(self, items: list[dict[str, Any]]) -> None:
        t = self._t
        _clear_listbox_group(self._events_group, self._event_rows)
        if not items:
            row = Adw.ActionRow(title=t("empty_events_title"), subtitle=t("empty_events_sub"))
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
    def _on_language_selected(self, combo: Adw.ComboRow, _pspec) -> None:
        if self._syncing_controls:
            return
        idx = int(combo.get_selected())
        if not (0 <= idx < len(LANGUAGE_CHOICES)):
            return
        choice = LANGUAGE_CHOICES[idx]
        if choice == self._translator.choice:
            return

        # Rebuild immediately for snappy UX, then persist in background
        if isinstance(self._latest_dashboard.get("settings"), dict):
            self._latest_dashboard["settings"]["language"] = choice
        self._rebuild_for_language(choice)

        run_async_in_thread(
            lambda: self._backend.update_settings({"language": choice}),
            on_success=lambda _r: self._show_toast(self._t("toast_settings_saved")),
            on_error=lambda exc: self._show_toast(self._t("toast_settings_err", err=exc)),
        )

    def _handle_mount_or_open(self) -> None:
        status = self._latest_dashboard.get("status") or {}
        if status.get("gvfs_mounted") and status.get("gvfs_path"):
            self._backend.open_path_or_uri(str(status["gvfs_path"]))
            return

        self._mount_btn.set_sensitive(False)

        def _ok(res: dict[str, Any]) -> None:
            self._mount_btn.set_sensitive(True)
            if res.get("ok"):
                self._show_toast(self._t("toast_mounted"))
            else:
                self._show_toast(str(res.get("message") or self._t("toast_mount_fail")))
            self._refresh_dashboard(refresh_route=False)

        def _err(exc: Exception) -> None:
            self._mount_btn.set_sensitive(True)
            self._show_toast(self._t("toast_mount_err", err=exc))

        run_async_in_thread(
            lambda: self._backend.mount(open_files=True),
            on_success=_ok,
            on_error=_err,
        )

    def _handle_umount(self) -> None:
        run_async_in_thread(
            lambda: self._backend.umount(),
            on_success=lambda _r: (
                self._show_toast(self._t("toast_unmounted")),
                self._refresh_dashboard(refresh_route=False),
            ),
            on_error=lambda exc: self._show_toast(self._t("toast_umount_err", err=exc)),
        )

    def _handle_ring(self, *, stop: bool) -> None:
        run_async_in_thread(
            lambda: self._backend.ring(stop=stop, duration_sec=30),
            on_success=lambda _r: self._show_toast(
                self._t("toast_ring_stopped") if stop else self._t("toast_ring_started")
            ),
            on_error=lambda exc: self._show_toast(self._t("toast_err", err=exc)),
        )

    def _handle_push_wayland_clipboard(self) -> None:
        run_async_in_thread(
            lambda: self._backend.push_clipboard(None),
            on_success=lambda res: (
                self._show_toast(
                    self._t("toast_clip_sent") if res.get("sent") else self._t("toast_ws_offline")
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
                self._show_toast(self._t("toast_text_sent"))
                self._refresh_dashboard(refresh_route=False)
            else:
                self._show_toast(self._t("toast_ws_offline"))

        run_async_in_thread(
            lambda: self._backend.push_clipboard(text, sensitive=sensitive),
            on_success=_ok,
            on_error=lambda exc: self._show_toast(self._t("toast_err", err=exc)),
        )

    def _handle_pull_clipboard(self) -> None:
        run_async_in_thread(
            lambda: self._backend.pull_clipboard(),
            on_success=lambda res: self._show_toast(
                self._t("toast_clip_requested")
                if res.get("requested")
                else self._t("toast_ws_offline")
            ),
            on_error=lambda exc: self._show_toast(self._t("toast_err", err=exc)),
        )

    def _copy_local(self, text: str) -> None:
        run_async_in_thread(
            lambda: self._backend.copy_local_text(text),
            on_success=lambda _ok: self._show_toast(self._t("toast_copied_local")),
            on_error=lambda exc: self._show_toast(self._t("toast_err", err=exc)),
        )

    def _handle_push_telemetry(self) -> None:
        run_async_in_thread(
            lambda: self._backend.push_telemetry(),
            on_success=lambda _r: (
                self._show_toast(self._t("toast_telemetry_sent")),
                self._refresh_dashboard(refresh_route=False),
            ),
            on_error=lambda exc: self._show_toast(self._t("toast_err", err=exc)),
        )

    def _handle_probe_routes(self) -> None:
        t = self._t

        def _ok(res: dict[str, Any]) -> None:
            _clear_listbox_group(self._routes_group, self._route_rows)
            routes = res.get("routes") or []
            if not routes:
                row = Adw.ActionRow(title=t("routes_none"))
                self._route_rows.append(row)
                self._routes_group.add(row)
                return
            for item in routes:
                ok = bool(item.get("ok"))
                detail = (
                    f"{item['latency_ms']} {t('ms_unit')} · {item['source']}"
                    if ok
                    else f"{item['source']} · {item.get('error') or t('route_unreachable')}"
                )
                row = Adw.ActionRow(
                    title=GLib.markup_escape_text(
                        f"P{item['priority_rank']} · {item['label']} ({item['host']}:{item['port']})"
                    ),
                    subtitle=GLib.markup_escape_text(detail),
                )
                badge = Gtk.Label(label="OK" if ok else "FAIL")
                badge.set_valign(Gtk.Align.CENTER)
                badge.add_css_class("status-pill")
                badge.add_css_class("pill-active" if ok else "pill-muted")
                row.add_suffix(badge)
                self._route_rows.append(row)
                self._routes_group.add(row)
            self._show_toast(t("toast_routes_probed", count=len(routes)))

        run_async_in_thread(
            lambda: self._backend.fetch_routes(),
            on_success=_ok,
            on_error=lambda exc: self._show_toast(t("toast_routes_err", err=exc)),
        )

    def _on_setting_toggled(self, switch: Adw.SwitchRow, _pspec, key: str) -> None:
        if self._syncing_controls:
            return
        value = bool(switch.get_active())
        run_async_in_thread(
            lambda: self._backend.update_settings({key: value}),
            on_success=lambda _r: self._show_toast(self._t("toast_settings_saved")),
            on_error=lambda exc: self._show_toast(self._t("toast_settings_err", err=exc)),
        )

    def _handle_clear_portal_token(self) -> None:
        run_async_in_thread(
            lambda: self._backend.clear_remote_token(),
            on_success=lambda _r: (
                self._show_toast(self._t("toast_portal_cleared")),
                self._refresh_dashboard(refresh_route=False),
            ),
            on_error=lambda exc: self._show_toast(self._t("toast_err", err=exc)),
        )

    def _control_daemon(self, action: str) -> None:
        run_async_in_thread(
            lambda: self._backend.control_systemd_daemon(action),
            on_success=lambda _ok: (
                self._show_toast(
                    self._t("toast_daemon_restarted")
                    if action == "restart"
                    else self._t("toast_daemon_started")
                ),
                self._refresh_dashboard(refresh_route=True),
            ),
            on_error=lambda exc: self._show_toast(f"systemd: {exc}"),
        )

    def _open_pair_dialog(self) -> None:
        def _submit(raw_json: str) -> None:
            run_async_in_thread(
                lambda: self._backend.pair(raw_json),
                on_success=lambda res: (
                    self._show_toast(
                        self._t("toast_paired", device=res.get("device_name", "S24"))
                    ),
                    self._refresh_dashboard(refresh_route=True),
                ),
                on_error=lambda exc: self._show_toast(self._t("toast_pair_err", err=exc)),
            )

        dialog = PairDialog(on_submit=_submit, translator=self._translator)
        dialog.present(self)

    def _confirm_unpair(self) -> None:
        t = self._t
        dlg = Adw.AlertDialog(
            heading=t("dlg_unpair_heading"),
            body=t("dlg_unpair_body"),
        )
        dlg.add_response("cancel", t("btn_cancel"))
        dlg.add_response("unpair", t("btn_remove"))
        dlg.set_response_appearance("unpair", Adw.ResponseAppearance.DESTRUCTIVE)
        dlg.set_default_response("cancel")
        dlg.set_close_response("cancel")

        def _on_response(_d, resp: str) -> None:
            if resp != "unpair":
                return
            run_async_in_thread(
                lambda: self._backend.unpair(),
                on_success=lambda _r: (
                    self._show_toast(t("toast_unpaired")),
                    self._refresh_dashboard(refresh_route=False),
                ),
                on_error=lambda exc: self._show_toast(t("toast_err", err=exc)),
            )

        dlg.connect("response", _on_response)
        dlg.present(self)

    def _open_downloads_dir(self) -> None:
        status = self._latest_dashboard.get("status") or {}
        dl = Path(str(status.get("downloads_dir") or "~/Downloads/AllInOne")).expanduser()
        dl.mkdir(parents=True, exist_ok=True)
        self._backend.open_path_or_uri(str(dl))
