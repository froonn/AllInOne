"""Entry point for the GTK4 + Libadwaita GUI (`allinone-gui`)."""

from __future__ import annotations

import sys

import gi

gi.require_version("Gtk", "4.0")
gi.require_version("Adw", "1")
from gi.repository import Adw, Gdk, Gio, Gtk

from .. import __version__
from .window import AllInOneWindow

APP_ID = "org.froonn.AllInOne"

_CSS = b"""
.status-pill {
    border-radius: 999px;
    padding: 3px 10px;
    font-size: 0.85em;
    font-weight: 600;
}
.pill-active {
    background-color: alpha(@success_bg_color, 0.22);
    color: @success_color;
}
.pill-info {
    background-color: alpha(@accent_bg_color, 0.20);
    color: @accent_color;
}
.pill-warn {
    background-color: alpha(@warning_bg_color, 0.24);
    color: @warning_color;
}
.pill-muted {
    background-color: alpha(@window_fg_color, 0.10);
    color: alpha(@window_fg_color, 0.72);
}
"""


class AllInOneApplication(Adw.Application):
    """Single-instance GNOME application for AllInOne."""

    def __init__(self) -> None:
        super().__init__(
            application_id=APP_ID,
            flags=Gio.ApplicationFlags.DEFAULT_FLAGS,
        )
        self._window: AllInOneWindow | None = None

    def do_startup(self) -> None:
        Adw.Application.do_startup(self)

        provider = Gtk.CssProvider()
        provider.load_from_data(_CSS)
        display = Gdk.Display.get_default()
        if display is not None:
            Gtk.StyleContext.add_provider_for_display(
                display, provider, Gtk.STYLE_PROVIDER_PRIORITY_APPLICATION
            )

        about_action = Gio.SimpleAction.new("about", None)
        about_action.connect("activate", self._on_about)
        self.add_action(about_action)

        quit_action = Gio.SimpleAction.new("quit", None)
        quit_action.connect("activate", lambda *_: self.quit())
        self.add_action(quit_action)
        self.set_accels_for_action("app.quit", ["<Primary>q"])

    def do_activate(self) -> None:
        if self._window is None:
            self._window = AllInOneWindow(application=self)
        self._window.present()

    def _on_about(self, *_args) -> None:
        comments = (
            self._window.translator.t("about_comments")
            if self._window is not None
            else "Fedora Linux / GNOME companion for Galaxy S24."
        )
        dialog = Adw.AboutDialog(
            application_name="AllInOne",
            application_icon=APP_ID,
            version=__version__,
            developer_name="froonn",
            comments=comments,
        )
        dialog.present(self._window)


def main(argv: list[str] | None = None) -> int:
    app = AllInOneApplication()
    return int(app.run(sys.argv if argv is None else argv))


if __name__ == "__main__":
    raise SystemExit(main())
