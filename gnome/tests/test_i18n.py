"""Tests for GNOME GUI i18n (Russian, English, Polish, and System fallback to English)."""

from __future__ import annotations

from allinone_gnome.gui.i18n import (
    _STRINGS,
    Translator,
    detect_system_language,
    resolve_language,
)


def test_detect_system_language_supported_and_english_fallback() -> None:
    assert detect_system_language({"LANG": "ru_RU.UTF-8"}) == "ru"
    assert detect_system_language({"LANG": "pl_PL.UTF-8"}) == "pl"
    assert detect_system_language({"LANG": "en_US.UTF-8"}) == "en"
    assert detect_system_language({"LANGUAGE": "pl_PL:en_US"}) == "pl"
    # Unsupported system locale falls back to English
    assert detect_system_language({"LANG": "de_DE.UTF-8"}) == "en"
    assert detect_system_language({"LANG": "be_BY.UTF-8"}) == "en"
    assert detect_system_language({"LANG": "C.UTF-8"}) == "en"
    assert detect_system_language({}) == "en"


def test_resolve_language_explicit_and_system() -> None:
    assert resolve_language("ru", {"LANG": "en_US.UTF-8"}) == "ru"
    assert resolve_language("pl", {"LANG": "ru_RU.UTF-8"}) == "pl"
    assert resolve_language("en", {"LANG": "pl_PL.UTF-8"}) == "en"
    assert resolve_language("system", {"LANG": "pl_PL.UTF-8"}) == "pl"
    assert resolve_language("system", {"LANG": "ja_JP.UTF-8"}) == "en"
    assert resolve_language("invalid", {"LANG": "ru_RU.UTF-8"}) == "ru"


def test_translation_catalogs_have_complete_key_parity() -> None:
    en_keys = set(_STRINGS["en"].keys())
    assert set(_STRINGS["ru"].keys()) == en_keys
    assert set(_STRINGS["pl"].keys()) == en_keys

    for lang in ("en", "ru", "pl"):
        tr = Translator(lang)
        assert tr.t("tab_settings")
        assert len(tr.language_display_labels()) == 4
        assert tr.format_uptime(3660)
