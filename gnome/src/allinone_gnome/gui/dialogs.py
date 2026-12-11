"""Libadwaita dialogs for pairing and confirmation."""

from __future__ import annotations

from typing import Callable

import gi

gi.require_version("Gtk", "4.0")
gi.require_version("Adw", "1")
from gi.repository import Adw, Gtk

from ..models import PairingPayload
from .i18n import Translator


class PairDialog(Adw.Dialog):
    """Modal Adw.Dialog to paste and validate the Galaxy S24 Bridge pairing JSON."""

    def __init__(
        self,
        on_submit: Callable[[str], None],
        translator: Translator | None = None,
    ) -> None:
        super().__init__()
        self._on_submit = on_submit
        self._tr = translator or Translator("system")
        t = self._tr.t

        self.set_title(t("dlg_pair_title"))
        self.set_content_width(480)
        self.set_content_height(380)

        toolbar_view = Adw.ToolbarView()
        header = Adw.HeaderBar()
        header.set_show_end_title_buttons(False)
        header.set_show_start_title_buttons(False)

        cancel_btn = Gtk.Button(label=t("btn_cancel"))
        cancel_btn.connect("clicked", lambda *_: self.close())
        header.pack_start(cancel_btn)

        self._save_btn = Gtk.Button(label=t("btn_pair"))
        self._save_btn.add_css_class("suggested-action")
        self._save_btn.set_sensitive(False)
        self._save_btn.connect("clicked", self._handle_save)
        header.pack_end(self._save_btn)
        toolbar_view.add_top_bar(header)

        content = Gtk.Box(orientation=Gtk.Orientation.VERTICAL, spacing=12)
        content.set_margin_top(16)
        content.set_margin_bottom(16)
        content.set_margin_start(16)
        content.set_margin_end(16)

        hint = Gtk.Label(label=t("dlg_pair_hint"))
        hint.set_wrap(True)
        hint.set_xalign(0.0)
        hint.add_css_class("dim-label")
        content.append(hint)

        paste_btn = Gtk.Button(label=t("btn_paste_clipboard"))
        paste_btn.set_halign(Gtk.Align.START)
        paste_btn.connect("clicked", self._handle_paste)
        content.append(paste_btn)

        scrolled = Gtk.ScrolledWindow()
        scrolled.set_vexpand(True)
        scrolled.set_min_content_height(140)
        scrolled.add_css_class("card")

        self._text_view = Gtk.TextView()
        self._text_view.set_wrap_mode(Gtk.WrapMode.CHAR)
        self._text_view.set_monospace(True)
        self._text_view.set_top_margin(10)
        self._text_view.set_bottom_margin(10)
        self._text_view.set_left_margin(10)
        self._text_view.set_right_margin(10)
        self._buffer = self._text_view.get_buffer()
        self._buffer.connect("changed", self._validate)
        scrolled.set_child(self._text_view)
        content.append(scrolled)

        self._status_label = Gtk.Label(label=t("dlg_pair_waiting"))
        self._status_label.set_xalign(0.0)
        self._status_label.set_wrap(True)
        self._status_label.add_css_class("caption")
        self._status_label.add_css_class("dim-label")
        content.append(self._status_label)

        toolbar_view.set_content(content)
        self.set_child(toolbar_view)

    def _get_text(self) -> str:
        start, end = self._buffer.get_bounds()
        return self._buffer.get_text(start, end, False).strip()

    def _handle_paste(self, *_args) -> None:
        display = self.get_display()
        if display is None:
            return
        clipboard = display.get_clipboard()

        def _on_read(cb, result) -> None:
            try:
                text = cb.read_text_finish(result)
            except Exception:
                return
            if text:
                self._buffer.set_text(text.strip())

        clipboard.read_text_async(None, _on_read)

    def _validate(self, *_args) -> None:
        t = self._tr.t
        raw = self._get_text()
        self._status_label.remove_css_class("error")
        self._status_label.remove_css_class("success")
        if not raw:
            self._status_label.set_text(t("dlg_pair_waiting"))
            self._save_btn.set_sensitive(False)
            return
        try:
            parsed = PairingPayload.from_json(raw)
        except Exception as exc:
            self._status_label.set_text(t("dlg_pair_invalid", err=exc))
            self._status_label.add_css_class("error")
            self._save_btn.set_sensitive(False)
            return

        wg = f" · WG {parsed.wg_ip}" if parsed.wg_ip else ""
        self._status_label.set_text(
            t(
                "dlg_pair_ready",
                device=parsed.device,
                port=parsed.port,
                wg=wg,
                fp=parsed.cert_sha256[:16],
            )
        )
        self._status_label.add_css_class("success")
        self._save_btn.set_sensitive(True)

    def _handle_save(self, *_args) -> None:
        raw = self._get_text()
        self.close()
        self._on_submit(raw)
