# AllInOne — План развития личного Android-приложения

> Личное модульное приложение («швейцарский нож») для **Samsung Galaxy S24** (`org.froonn.all_in_one`, `minSdk = 36`, `targetSdk = 36`, без публикации в Google Play).
> Проектируется так, чтобы легко добавлять новые утилиты и удобно интегрироваться с **Fedora Linux** сейчас и с **macOS (MacBook Pro)** в будущем.

---

## 1. Архитектурные принципы и стек

- **Платформа:** Kotlin (`2.2.10`), Jetpack Compose + Material 3, `minSdk = 36` (только под свой S24 — без лишнего кода обратной совместимости).
- **Модульная структура:**
  - `core/` — общие настройки (`DataStore`), сеть, тема, уведомления, единый `Foreground Service`.
  - `feature/<module>/` — каждый инструмент изолирован в своём пакете (экран, ViewModel/логика, при необходимости виджет или Quick Settings Tile).
  - Главный экран — **хаб-панель с карточками модулей** (удобно масштабируется, когда модулей станет больше 3–4, вместо перегруженной нижней панели).
- **Планируемые библиотеки:**
  - `androidx.navigation:navigation-compose` — навигация между хабом и модулями;
  - `androidx.datastore:datastore-preferences` — хранение настроек, карт и токенов;
  - `androidx.work:work-runtime-ktx` — фоновое обновление данных (метро и др.);
  - `androidx.glance:glance-appwidget` — виджеты на рабочий стол;
  - `io.ktor:ktor-server-cio` — встроенный HTTP / WebDAV / WebSocket-сервер;
  - `com.squareup.okhttp3:okhttp` *(или `ktor-client-okhttp`)* — исходящие HTTP-запросы.

---

## 2. Этап 0 — Подготовка базового каркаса

- [x] Инициализировать git-репозиторий в `/home/froonn/Projects/AllInOne` (монорепозиторий: `android/`, `gnome/`, `docs/`, позже `macos/`).
- [x] Почистить `android/app/src/main/AndroidManifest.xml`:
  - убрать неиспользуемые разрешения локации (сейчас там ещё и опечатка `android.android.permission.ACCESS_FINE_LOCATION`);
  - добавить базовые разрешения: `INTERNET`, `ACCESS_NETWORK_STATE`, `ACCESS_WIFI_STATE`, `POST_NOTIFICATIONS`, `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_DATA_SYNC` *(остальные разрешения — `MANAGE_EXTERNAL_STORAGE`, `ACCESS_NOTIFICATION_POLICY`, `NotificationListenerService` — добавляются в соответствующих модулях)*.
- [x] Сделать базовый каркас приложения:
  - экран-хаб «Инструменты» с Bento-сеткой модулей, `LiveBridgeHeroBanner` и реестром `FeaturePlugin`;
  - общий экран настроек (темы, Dynamic Color, AMOLED чёрный, центр разрешений).

---

## 3. Модуль 1 — Проездной Минского метрополитена (`feature/metro`)

*Быстрый и сразу полезный модуль — порт скрипта [check_card.py](file:///home/froonn/Projects/python_scripts/check_card.py) на чистый Kotlin.*

- [x] **Клиент `metropoliten.by`:**
  - `POST` на `https://metropoliten.by/local/components/vosko/application/templates/.default/ajax/application.php` с полями `FILTER[UF_NUMBER]=%<16 цифр>%` и `language=ru|by`;
  - парсинг HTML-блока `container-items` (без строки *«По состоянию на ...»*) + аккуратное форматирование остатка поездок и срока действия.
- [x] **Хранение карт и оффлайн-кэш:**
  - сохранение одной или нескольких карт (название + 16 цифр) в `DataStore`;
  - кэширование последнего успешного ответа с меткой времени (*«Обновлено сегодня в 08:40»*) — чтобы смотреть остаток прямо в метро без сети;
  - понятная обработка ошибок (нет интернета или VPN мешает доступу к `metropoliten.by` → показать кэш + предупреждение).
- [x] **Виджет на рабочий стол (`Jetpack Glance`):**
  - отображение остатка поездок/дней и времени последнего обновления;
  - кнопка ручного обновления прямо на виджете.
- [x] **Фоновые проверки и уведомления (`WorkManager`):**
  - периодическое фоновое обновление (настраиваемый интервал, только при наличии сети);
  - опциональное уведомление, если осталось мало поездок (например, `≤ 3`) или скоро заканчивается срок действия.

---

## 4. Модуль 2 — Сетевой диск и мост Android ↔ ПК (`feature/bridge`)

*Единый встроенный сервер **`Ktor CIO` поверх HTTPS (TLS 1.3)** на телефоне (`0.0.0.0:8443`), одинаково безопасно и нативно работающий с **Fedora Linux (GNOME)** сейчас и с **macOS (MacBook Pro)** в будущем — без `macFUSE`, `FUSE-T` и платного аккаунта Apple Developer.*

### 4.1. Единый транспорт, шифрование и контракт API
- [x] **HTTPS (TLS 1.3) + Certificate Pinning (TOFU):**
  - при первом запуске на телефоне генерируется локальный ECDSA-сертификат и случайный токен доступа;
  - десктоп-клиент (Linux / macOS) один раз сохраняет токен и **SHA-256 отпечаток сертификата** (как SSH fingerprint) — это даёт шифрование уровня SFTP в любом Wi-Fi и **не ломается при смене локального IP** роутера или хотспота;
  - переключатель режима доступа: **«Локальная сеть + WireGuard»** / **«Только WireGuard»** (для публичных Wi-Fi).
- [x] **Единые эндпоинты на порту `8443` (Ktor Netty TLS 1.3, контракт в [PROTOCOL.md](./PROTOCOL.md)):**
  - `GET /api/ping` — быстрая проверка доступности маршрута (таймаут `300–500 мс`);
  - `GET /api/endpoints` — список всех текущих интерфейсов телефона (`local_ips` через перебор `NetworkInterface.getNetworkInterfaces()`: `wlan0`, хотспот `swlan0`/`ap0`, USB-модем `rndis0`; отдельно `wg_ip`, `port`, `webdav_enabled`);
  - `GET /api/status` — заряд батареи, статус зарядки, активный транспорт и состояние WebDAV;
  - `WS /ws` — двусторонний канал реального времени (буфер обмена, уведомления, пересылка ссылок/файлов);
  - `ANY /dav/*` — сам сетевой диск по WebDAV.

### 4.2. Сетевой диск по WebDAV (`/dav/*`)
- [x] **Полноценный Read/Write на Linux (GNOME Files) и macOS (Finder / `mount_webdav`):**
  - реализовать методы: `OPTIONS`, `PROPFIND`, `PROPPATCH`, `MKCOL`, `GET` (с `Accept-Ranges: bytes` / `206 Partial Content` для перемотки видео и QuickLook), `HEAD`, `PUT` (потоковая запись больших файлов без загрузки в RAM), `DELETE`, `MOVE`, `COPY`;
  - реализовать минимальные `LOCK` / `UNLOCK` *(обязательно, иначе macOS Finder монтирует WebDAV в режиме Read-Only)*;
  - фильтровать / виртуализировать в памяти служебный мусор macOS (`.DS_Store` и `._*`), чтобы он не засорял память S24.
- [x] **Доступ к памяти и управление:**
  - разрешение `MANAGE_EXTERNAL_STORAGE` + выбор расшариваемой корневой папки (вся внутренняя память `/storage/emulated/0` или отдельные каталоги — `Download`, `DCIM`, `Documents`);
  - экран спаривания с QR-кодом (JSON: `wg_ip`, `port`, `token`, `cert_sha256`);
  - `Foreground Service` (`dataSync`) с постоянным уведомлением, `WifiLock` / `PartialWakeLock` и **Quick Settings Tile** в шторке Android (включение/выключение в один тап).

### 4.3. Автовыбор маршрута (USB → Локальный Wi-Fi / Хотспот ПК или S24 → WireGuard VPS)
- [ ] **Приоритетный каскад на стороне ПК** *(выбор занимает `< 0.5 сек`)*:
  1. **USB-кабель (`127.0.0.1:8443` через `adb forward`)** — если телефон подключён по кабелю (максимум скорости, 0 нагрузки на Wi-Fi и VPS).
  2. **Прямой локальный канал (общий роутер, хотспот на ПК или хотспот/USB-модем на самом S24):**
     - ПК собирает кандидаты локальных IP из трёх источников:
       - **текущий Default Gateway ноутбука** *(для точки доступа или USB-модема на самом S24 — находит телефон за 2 мс и проверяет SHA-256 отпечаток сертификата даже **полностью без интернета и без WireGuard**)*;
       - **`mDNS/Bonjour`** (`_allinone._tcp`);
       - **`GET https://<wg_ip>:8443/api/endpoints`** через постоянный WireGuard (если доступен).
     - параллельно пингует кандидаты (`GET /api/ping`, таймаут `400 мс`) и подключается к первому ответившему с совпавшим отпечатком сертификата напрямую, минуя VPS.
  3. **WireGuard через свой VPS (`<wg_ip>:8443`)** — автоматический fallback, если телефон в другой сети / на 4G / за гостевым Wi-Fi с изоляцией клиентов.
- [ ] **Важная настройка WireGuard на Android (делается 1 раз):** чтобы при активном full-tunnel WireGuard (`0.0.0.0/0`) ответы телефона на локальные запросы от роутера, хотспота ПК или собственного хотспота S24 (`swlan0`) не уходили обратно в туннель (асимметричный роутинг), исключить в `AllowedIPs` локальные частные подсети (`192.168.0.0/16`, `10.42.0.0/16`), оставив подсеть самого WireGuard внутри туннеля.

---

## 5. Детальная документация по платформам

- [ANDROID_PLAN.md](./ANDROID_PLAN.md) — детальная архитектура Android-приложения (multi-module Gradle, плагинная система `FeaturePlugin` / `BridgeWsHandler`, дизайн-система для Galaxy S24 и пошаговый план реализации).
- [INTEGRATION_MACOS.md](./INTEGRATION_MACOS.md) — архитектура будущего нативного приложения для **macOS (Swift / SwiftUI Menu Bar App)**: TLS-пининг, локальный loopback-прокси в нативный `mount_webdav` (без `macFUSE` и без Keychain-сертификатов), `NWBrowser`, буфер обмена и USB.
- [INTEGRATION_GNOME.md](./INTEGRATION_GNOME.md) — интеграция с **Fedora Linux / GNOME**: быстрый CLI-мост + план полноценного десктопного приложения (`GTK4 / Libadwaita` или `systemd` + индикатор трея), монтирование в GNOME Files (`gio mount`), Avahi, Wayland-буфер и `udev`/ADB.

---

## 6. Бэклог модулей *(связка S24 ↔ Ноутбук поверх единого Ktor-сервера и `WSS /ws`)*

Все модули ниже используют уже заложенные в Модуле 2 **TLS-канал, авторизацию по токену, автовыбор маршрута и WebSocket `/ws`**:

- [x] **Модуль 3 — Свой «AirDrop» (`feature/share`, Share Target):**
  - регистрация Android `ACTION_SEND` / `ACTION_SEND_MULTIPLE` (`ShareActivity` в системном меню *«Поделиться»* на S24);
  - отправка **ссылки** (`share.url` с выбором `open` / `copy`) → сразу открывается в браузере на ноутбуке или копируется в буфер;
  - отправка **фото / файлов** (`share.file_ready` + потоковый `GET /api/share/files/{fileId}` + `share.ack`) с нативной автоконвертацией `HEIC → JPG` прямо на S24 через `ImageDecoder`;
  - режим для чужого ПК: временная веб-страница загрузки/выгрузки `/share/{token}` по одноразовому QR-коду (TTL, constant-time проверка токена, потоковая загрузка в `Downloads/AllInOne`) через `BridgeRouteContributor`.
- [x] **Модуль 4 — Общий буфер обмена (`feature/clipboard`):**
  - двусторонняя синхронизация текста между S24 и ноутбуком через `WSS /ws` (`clipboard.push` / `clipboard.ack` / `clipboard.request`, защита от петель, локальная история до 30 записей, флаг `sensitive` для 2FA/паролей, quick action с хаба);
  - удобно для 2FA-кодов, ссылок, команд и фрагментов кода.
- [ ] **Модуль 5 — Сканер-камера сразу на ПК (`feature/scan`):**
  - быстрый снимок документа / конспекта на камеру S24 (с обрезкой / опциональной конвертацией в PDF или JPG) → файл мгновенно прилетает на ноутбук (в `~/Downloads` или выбранную папку).
- [x] **Модуль 6 — Пульт для ноутбука и «Найти телефон» (`feature/remote`):**
  - управление презентациями (`slide_next`, `slide_prev`, `slide_start`, `slide_escape` — крупные кнопки на S24);
  - управление медиа и громкостью (`media_play_pause`, `media_next`, `media_prev`, `volume_up`, `volume_down`, `volume_mute`);
  - быстрая кнопка «Заблокировать экран ноутбука» (`lock_screen`);
  - обратная команда с ноутбука **«Найти телефон»** (`POST /api/ring`, `DELETE /api/ring`, `remote.ring` по `WSS /ws`) — включает громкий будильниковый сигнал `USAGE_ALARM` + вибрацию поверх беззвучного режима с автовосстановлением громкости и уведомлением-выключателем.
- [x] **Модуль 7 — Звонки, синхронизация DND и 2FA-коды (`feature/notifications`):**
  - **Входящие звонки на ПК:** через `TelephonyCallback` и `AllInOneNotificationListenerService` (обычные звонки + звонки в Telegram/WhatsApp/Viber/Signal) мгновенно слать событие `notify.call` (`ringing / answered / ended`) с именем звонящего и флагом `pause_media` по `WSS /ws`;
  - **Двусторонняя синхронизация «Не беспокоить» (DND / Focus):** `NotificationManager` (`ACCESS_NOTIFICATION_POLICY`) ↔ ПК по `dnd.state` / `dnd.ack` с `source_device`, `timestamp` и анти-петлевым дебаунсом `2 с`;
  - **Пересылка SMS с 2FA-кодами:** `OtpCodeExtractor` фильтрует входящие SMS/уведомления банков и сервисов (RU/BE/EN, 4–8 цифр с отсечением дат, сумм, телефонов и масок карт + дедупликация 30 с) → шлёт `notify.otp` на ПК.

- [ ] **Модуль 8 — Статус и мониторинг (`feature/status`):**
  - **Мониторинг ноутбука с S24:** демон на ПК (`allinone-agent`) шлёт по `WSS /ws` батарею (`/sys/class/power_supply`), температуру CPU, обороты вентиляторов, профиль `asusctl` и режим GPU (`supergfxctl`); на macOS — `pmset` / `IOKit`;
  - **Удалённое управление питанием:** с S24 переключать `Quiet / Balanced / Performance` (`asusctl profile set`), лимит заряда `80%` (`asusctl battery limit 80`) и режим GPU `Integrated / Hybrid`; команды из белого списка, без произвольного shell;
  - **Уведомления «ноутбук разряжается» / «S24 заряжен»:** пороги (например, ноутбук `< 20%` без зарядки, S24 `≥ 80%`) срабатывают на любом из двух устройств, с гистерезисом против повторных сигналов;
  - **Состояние VPS:** статус WireGuard-туннеля, uptime, место на диске и загрузка; кнопка перезапуска сервисов (`systemctl restart` из белого списка) через SSH-ключ или маленький API на VPS поверх WireGuard;
  - виджет Glance «Статус» и плитка Quick Settings; кэш последнего состояния на случай, когда ПК недоступен.

- [ ] **Модуль 9 — Синхронизация папок с Google Drive (`feature/drivesync`):**
  *Автономный модуль (не зависит от Ktor-моста и `WSS /ws`): свой лёгкий аналог `DriveSync` / `FolderSync` без рекламы, лимитов на число папок и без root — в первую очередь для локального хранилища заметок Obsidian (`/storage/emulated/0/Documents/ObsidianNotes`) в паре с `rclone bisync` на ПК (Linux / macOS).*
  - **Авторизация Google OAuth 2.0 (PKCE):** собственный Google Cloud клиент (`Google Drive API v3`), хранение `access_token` / `refresh_token` в зашифрованном хранилище (`Android Keystore` + AES-GCM).
  - **Пары синхронизации (`SyncPair`):** локальная папка (`MANAGE_EXTERNAL_STORAGE`, общее разрешение с Модулем 2) ↔ папка в Google Drive (`folderId`); режимы `Two-way`, `Upload only`, `Download only`; glob-фильтры исключений (`.obsidian/workspace*.json`, `.obsidian/cache/**`, `.idea/**`, `.DS_Store` и т.п.).
  - **Инкрементальный синк по дельтам:** локальная база состояния (`relativePath`, `driveFileId`, `md5Checksum`, `mtime`, `startPageToken`) + запрос **`changes.list`** в Google Drive API v3 (1 лёгкий запрос вместо полного обхода диска), потоковая загрузка/скачивание (`resumable upload`) только изменённых файлов.
  - **Безопасные конфликты и отказоустойчивость:** при одновременной правке на ПК и S24 сохраняются обе версии (`<name>.conflict-<timestamp>.<ext>` + уведомление), режим **Dry-run** (просмотр плана изменений до записи) и мягкое удаление в корзину Google Drive / `.trash` по выбору.
  - **Триггеры и UI:** периодический `WorkManager` (с опцией «Только по Wi-Fi»), опциональный `FileObserver` с дебаунсом `3–5 с` для автовыгрузки правок из Obsidian, кнопка ручного запуска, **Quick Settings Tile**, виджет Glance и журнал последних синхронизаций.

### Идеи «на потом»
- [ ] **Отправка Wi-Fi в 1 клик** *(полуавтоматически, так как Android без root и macOS Keychain не позволяют фоновую автосинхронизацию паролей)*: ПК → S24 через системный диалог `ACTION_WIFI_ADD_NETWORKS`; S24 → ПК через разбор системного Wi-Fi QR-кода (`WIFI:S:...;P:...;;`) с автоподключением на ноутбуке (`nmcli` / `networksetup`).
- [ ] Автосинхронизация фото/скриншотов на ПК, автоблокировка ПК по пропаже S24 из сети, тоннель localhost, уведомления от CI, телефон как вебкамера.
- [ ] Другие личные утилиты *(дописывать по мере появления задач)*.

---

## 7. Рекомендуемый порядок реализации (когда решим кодить)

1. **Этап 0** — чистка манифеста + хаб-экран модулей.
2. **Модуль 1 (`feature/metro`)** — быстрый результат, проверка сборки и установки на S24, виджет на рабочий стол.
3. **Модуль 2 (`feature/bridge` — HTTPS/WebDAV + `/api` + `Foreground Service` + Quick Settings Tile + mDNS)** — проверка монтирования в Fedora GNOME Files (по Wi-Fi, хотспоту, WireGuard и USB) + тест методов `PROPFIND`, `PUT`, `LOCK`/`UNLOCK`, `Range` и фильтрации `.DS_Store`/`._*`.
4. **Десктопный клиент (сначала CLI/GNOME по [INTEGRATION_GNOME.md](./INTEGRATION_GNOME.md), затем macOS по [INTEGRATION_MACOS.md](./INTEGRATION_MACOS.md))**.
5. **Новые модули из раздела 6** — добавлять по одному по мере появления идей.
