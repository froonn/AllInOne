# AllInOne

Личная модульная экосистема для связки **Android (Samsung Galaxy S24)** и десктопа (**Fedora Linux / GNOME Wayland**, в планах — **macOS**) поверх единого локального протокола связи (`HTTPS TLS 1.3` с TOFU SHA-256 pinning, `WebDAV` и `WSS /ws`).

Проект строится без облачных посредников, без правки системных CA и без сторонних драйверов ФС: телефон поднимает встроенный сервер на `Ktor`, а десктопный компаньон подключается к нему по каскаду маршрутов **USB (`adb forward`) → Wi-Fi / Хотспот → WireGuard**.

---

## Возможности

### Android (`android/`)
- **Мост и сетевой диск (`:feature:bridge`)** — встроенный TLS 1.3 сервер (`Ktor` + Netty) с QR/JSON-спариванием, `WebDAV` доступом к хранилищу, `WSS /ws` каналом событий, Quick Settings плиткой и `specialUse` foreground-сервисом.
- **Проездной Минского метрополитена (`:feature:metro`)** — проверка остатка поездок и срока действия карт через `metropoliten.by`, оффлайн-кэш, виджет `Jetpack Glance`, фоновые проверки `WorkManager` и настраиваемые пороги уведомлений.
- **Обмен ссылками, текстом и файлами (`:feature:share`)** — Share Sheet интеграция, отправка ссылок/файлов на ПК и приём с ПК.
- **Общий буфер обмена (`:feature:clipboard`)** — двусторонняя синхронизация текста и отправка изображений/скриншотов из буфера Android на ПК.
- **Пульт и «Найти телефон» (`:feature:remote`)** — управление слайдами (включая `Ctrl+F5` для Google Slides), медиа (MPRIS), громкостью, блокировкой ПК и громкий поиск телефона поверх беззвучного режима.
- **Звонки, 2FA OTP и DND (`:feature:notifications`)** — уведомления о входящих звонках с автопаузой медиа на ПК, извлечение и копирование 2FA-кодов, двусторонняя синхронизация «Не беспокоить».
- **Монитор и управление питанием ПК (`:feature:status`)** — телеметрия ноутбука (батарея, температуры, вентиляторы, GPU) и переключение профилей `asusctl` и системного режима питания GNOME (`tuned-ppd`) с опцией синхронизации режимов.
- **Локализация и интерфейс** — Material 3 + Jetpack Compose, Dynamic Color / AMOLED, поддержка **EN / RU / BE / PL**.

### Fedora Linux / GNOME (`gnome/`)
- **Фоновый демон (`allinone-daemon`)** — `systemd --user` сервис (`graphical-session.target`), хранение секретов в GNOME Keyring (`libsecret`), автоматический каскад маршрутов (`USB` → `Wi-Fi/Hotspot` → `WireGuard`) и потоковый loopback WebDAV-прокси (`http://127.0.0.1:18080/dav/`) для нативного монтирования в **Nautilus** (`gio mount`) или через `rclone`.
- **Интеграция с Wayland / GNOME** — двусторонний буфер обмена (`wl-clipboard` с поддержкой изображений), пульт через `xdg-desktop-portal` RemoteDesktop с сохранением `restore_token`, MPRIS D-Bus, `wpctl`, `loginctl`, `asusctl` / `supergfxctl` / `tuned-ppd`.
- **Нативный GUI (`allinone-gui`)** — приложение на **GTK4 + Libadwaita** (с переключением языка **RU / EN / PL / System**) и CLI (`allinone`).

---

## Структура репозитория

```text
AllInOne/
├── android/          # Многомодульное Android-приложение (Kotlin, Jetpack Compose, Ktor, Koin)
├── gnome/            # Десктопный компаньон для Fedora / GNOME (Python 3.12+, asyncio, GTK4/Libadwaita)
├── docs/             # Архитектура, формальный протокол и планы развития
└── LICENSE           # MIT
```

Документация в `docs/`:
- [docs/PROTOCOL.md](./docs/PROTOCOL.md) — контракт протокола (`/api/*`, `WSS /ws`, `/dav/*`, QR-спаривание, TLS pinning);
- [docs/PLAN.md](./docs/PLAN.md) — общий план экосистемы, этапы и список модулей;
- [docs/ANDROID_PLAN.md](./docs/ANDROID_PLAN.md) — архитектура Android-приложения и дизайн-система;
- [docs/INTEGRATION_GNOME.md](./docs/INTEGRATION_GNOME.md) — интеграция с Fedora / GNOME;
- [docs/INTEGRATION_MACOS.md](./docs/INTEGRATION_MACOS.md) — план будущего нативного компаньона для macOS;
- [gnome/README.md](./gnome/README.md) — подробная инструкция по установке и CLI-командам GNOME-компаньона.

---

## Сборка и запуск

### Android
Требуется JDK 21+ и Android SDK API 36 (`minSdk = 36`, `targetSdk = 36`).

```bash
cd android
./gradlew testDebugUnitTest :app:assembleDebug
```

Готовый APK: `android/app/build/outputs/apk/debug/app-debug.apk`.

### Fedora / GNOME
Требуется Python 3.12+, PyGObject (`gtk4`, `libadwaita`), `wl-clipboard`, `libsecret`.

```bash
cd gnome
pip install --user --no-build-isolation -e .
python3 -m pytest -v

allinone pair              # спаривание по JSON из экрана «Мост и диск»
allinone install-service   # запуск systemd --user демона
allinone install-desktop   # ярлык и иконка GTK4-приложения в GNOME
```

---

## Безопасность

- Все соединения между ПК и смартфоном идут по **TLS 1.3** с проверкой **SHA-256 отпечатка сертификата (TOFU pinning)** до отправки `Authorization: Bearer` и до `WebSocket Upgrade`.
- Секреты не хранятся в репозитории: на Android используется Android Keystore / `EncryptedSharedPreferences`, на Linux — **GNOME Keyring** (`libsecret`).

## Лицензия

Распространяется под лицензией [MIT](./LICENSE).
