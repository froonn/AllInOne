# AllInOne Android — Архитектура, дизайн и план реализации

> Детальный технический и дизайн-план для Android-приложения **`org.froonn.all_in_one`** (Samsung Galaxy S24, `minSdk = 36`, `targetSdk = 36`, Kotlin `2.2.10`, AGP `9.5.1`, Jetpack Compose + Material 3).
> Документ дополняет обзорный [PLAN.md](./PLAN.md) и определяет архитектуру, механизм масштабирования (добавления новых модулей), систему дизайна и пошаговый план разработки.

---

## 1. Архитектурные цели и ограничения

1. **Масштабируемость без «раздувания» ядра:** добавление нового инструмента (от локальной утилиты вроде метро до сетевого модуля поверх `WSS /ws`) не должно требовать переписывания главного экрана, навигации или ядра Ktor-сервера.
2. **Единый протокол для всех компаньонов:** Android выступает источником правды и сервером. Контракты `/api/*`, `/dav/*` и `WSS /ws` изолированы в общем слое и версионируются, чтобы `gnome/` и будущий `macos/` работали без переделок.
3. **Надёжность на Samsung One UI / Android 16 (`SDK 36`):** корректная работа `Foreground Service`, `WifiLock`/`WakeLock`, системных разрешений и исключений оптимизации батареи без скрытого расхода заряда.
4. **Нулевой legacy:** `minSdk = 36` позволяет использовать современные Android API напрямую (без веток `Build.VERSION.SDK_INT < ...`), чистый Jetpack Compose, predictive back и edge-to-edge по умолчанию.
5. **Скорость сборки и простота поддержки:** чистый Kotlin + Koin DSL (без KAPT/KSP-магии, которая часто конфликтует со свежим AGP `9.5.x` / Kotlin `2.2.x`).

---

## 2. Модульная структура проекта (Gradle Multi-Module)

Вместо одного «толстого» модуля `:app` проект разделяется на лёгкие Gradle-модули со строгим направлением зависимостей.

```text
android/
├── app/                      # Тонкая оболочка: Application, DI-сборка, MainActivity, NavHost, Hub, Settings
├── core/
│   ├── model/                # Чистый Kotlin (JVM): контракты FeaturePlugin, BridgeEvent, доменные модели
│   ├── common/               # CoroutineDispatchers, AppError/Result, форматтеры, Logger, Clock
│   ├── data/                 # DataStore, Keystore/AES-GCM секреты, Ktor/OkHttp клиент, NetworkInfo
│   ├── ui/                   # Design System: тема, токены, ToolCard, StatusPill, BottomSheet, Haptics
│   └── bridge-api/           # Интерфейсы расширения моста: BridgeWsHandler, BridgeRouteContributor, BridgeState
└── feature/
    ├── metro/                # Модуль 1: Минский метрополитен (UI, парсер, кэш, WorkManager, Glance-виджет)
    ├── bridge/               # Модуль 2: Ktor CIO TLS 1.3, WebDAV, mDNS, Foreground Service, QS Tile, QR
    ├── share/                # (Модуль 3) Share Target + временная веб-страница обмена
    ├── clipboard/            # (Модуль 4) Общий буфер обмена
    ├── scan/                 # (Модуль 5) Сканер документов на ПК
    ├── remote/               # (Модуль 6) Пульт презентаций/медиа + «Найти телефон»
    ├── notifications/        # (Модуль 7) Звонки, DND, 2FA SMS
    ├── status/               # (Модуль 8) Телеметрия ноутбука, управление asusctl, статус VPS
    └── drivesync/            # (Модуль 9) Двусторонняя синхронизация папок с Google Drive (аналог DriveSync/FolderSync)
```

### Граф зависимостей

```mermaid
flowchart TD
    APP[":app (Shell, Hub, DI wiring)"]
    F_METRO[":feature:metro"]
    F_BRIDGE[":feature:bridge"]
    F_NEXT[":feature:<future>"]

    C_UI[":core:ui"]
    C_BRIDGE[":core:bridge-api"]
    C_DATA[":core:data"]
    C_COMMON[":core:common"]
    C_MODEL[":core:model (Pure Kotlin)"]

    APP --> F_METRO
    APP --> F_BRIDGE
    APP --> F_NEXT
    APP --> C_UI
    APP --> C_DATA
    APP --> C_BRIDGE

    F_METRO --> C_UI
    F_METRO --> C_DATA
    F_METRO --> C_MODEL

    F_BRIDGE --> C_UI
    F_BRIDGE --> C_DATA
    F_BRIDGE --> C_BRIDGE
    F_BRIDGE --> C_MODEL

    F_NEXT --> C_UI
    F_NEXT --> C_DATA
    F_NEXT --> C_BRIDGE
    F_NEXT --> C_MODEL

    C_BRIDGE --> C_MODEL
    C_DATA --> C_COMMON
    C_DATA --> C_MODEL
    C_UI --> C_MODEL
```

**Главное правило изоляции:**
- `:feature:*` **никогда не зависят друг от друга**. Например, `:feature:clipboard` не зависит от `:feature:bridge` — он зависит только от `:core:bridge-api`.
- `:core:model` и бизнес-логика (парсеры, WebDAV-резолвер, WS-роутер, state-машины) тестируются чистыми быстрыми JVM unit-тестами без эмулятора.

---

## 3. Механизм масштабирования: плагинная архитектура

Чтобы добавление каждого нового модуля занимало минимум кода и не превращало `MainActivity`, `HubScreen` и `BridgeServer` в гигантские `when`-блоки, вводятся **четыре точки расширения** (собираются через Koin multibinding `getAll<...>()`).

### 3.1. `FeaturePlugin` — регистрация модуля в UI и навигации

Каждый модуль реализует интерфейс в `:core:model` / `:core:ui`:

```kotlin
interface FeaturePlugin {
    val id: FeatureId                       // например, FeatureId("metro")
    val metadata: FeatureMetadata           // название, иконка, категория, размер карточки на хабе, порядок
    val requiresBridge: Boolean             // показывать ли предупреждение, если мост не настроен

    /** Живой статус для карточки на главном хабе (обновляется реактивно) */
    fun observeHubSummary(): StateFlow<HubCardSummary>

    /** Опциональное быстрое действие в 1 тап прямо с карточки хаба (обновить / вкл-выкл) */
    fun onQuickAction() {}

    /** Регистрация type-safe экранов модуля в общем NavGraph */
    fun registerNavigation(builder: NavGraphBuilder, navController: NavHostController)
}

data class HubCardSummary(
    val headline: String,                   // "14 поездок" / "Wi-Fi · 2 мс" / "Выкл"
    val subtitle: String? = null,           // "Обновлено в 08:40" / "WebDAV активен"
    val status: StatusTone = StatusTone.NEUTRAL,
    val quickAction: QuickActionState? = null, // иконка, состояние toggle или spinner
    val badgeCount: Int = 0
)
```

**Что это даёт:**
- `HubViewModel` просто получает `List<FeaturePlugin>` через DI, объединяет их `observeHubSummary()`, применяет пользовательский порядок/видимость из `DataStore` и рендерит Bento-сетку.
- `AppNavHost` в цикле вызывает `plugin.registerNavigation(this, navController)` — никаких ручных правок в маршрутизаторе при добавлении новой фичи.

### 3.2. `BridgeWsHandler` — расширение единого `WSS /ws` канала

Модули 3–8 работают поверх одного защищённого WebSocket-соединения. В `:core:bridge-api` вводится версионированный конверт сообщений и обработчик:

```kotlin
@Serializable
data class WsEnvelope(
    val v: Int = 1,
    val id: String,
    val type: String,                       // "<domain>.<action>", напр. "clipboard.push", "dnd.state"
    val source: String,                     // "s24" | "fedora" | "macbook"
    val ts: Long,                           // epoch millis (UTC)
    val payload: JsonObject = JsonObject(emptyMap())
)

interface BridgeWsHandler {
    /** Префиксы или точные типы событий, которые обрабатывает модуль (напр. "clipboard.") */
    val handledPrefixes: Set<String>

    suspend fun onMessage(envelope: WsEnvelope, client: ConnectedPeer, reply: suspend (WsEnvelope) -> Unit)
    suspend fun onPeerConnected(client: ConnectedPeer) {}
    suspend fun onPeerDisconnected(peerId: String) {}
}
```

А для отправки событий с телефона на ПК любому модулю доступен интерфейс `BridgeMessenger` из `:core:bridge-api`:
- `suspend fun broadcast(type: String, payload: JsonObject)`
- `val connectionState: StateFlow<BridgeConnectionState>` (подключённые клиенты, активный транспорт, статус WebDAV).

### 3.3. `BridgeRouteContributor` — расширение HTTP-эндпоинтов Ktor

Если модулю нужен собственный HTTP-эндпоинт (например, `POST /api/ring` для «Найти телефон» или временный одноразовый `GET/POST /share/{token}` для режима «чужой ПК»), он реализует:

```kotlin
interface BridgeRouteContributor {
    /** Авторизованные маршруты (под Bearer-токеном) */
    fun registerAuthenticatedRoutes(route: Route) {}

    /** Публичные маршруты с собственной одноразовой авторизацией (напр. /share/{oneTimeToken}) */
    fun registerPublicRoutes(route: Route) {}
}
```

`BridgeServer` в `:feature:bridge` при старте Ktor автоматически монтирует всех зарегистрированных `BridgeRouteContributor` — сам сервер не знает ничего о конкретных фичах.

### 3.4. `PermissionRequirement` — единый центр «Здоровье системы»

Каждый модуль может декларировать нужные ему системные разрешения и настройки (уведомления, `MANAGE_EXTERNAL_STORAGE`, `ACCESS_NOTIFICATION_POLICY`, `NotificationListenerService`, исключение из оптимизации батареи Samsung One UI). Общий экран «Настройки → Разрешения» собирает их автоматически и показывает статус каждого с кнопкой перехода в системный экран.

### 3.5. Чеклист: как добавить новый модуль (например, `:feature:clipboard`)

1. Создать Gradle-модуль `android/feature/clipboard` и подключить в `settings.gradle.kts` и `app/build.gradle.kts`.
2. Реализовать UI (Compose), ViewModel (UDF/MVI) и доменную логику внутри пакета `org.froonn.all_in_one.feature.clipboard`.
3. Реализовать `ClipboardFeaturePlugin : FeaturePlugin` и (при необходимости) `ClipboardWsHandler : BridgeWsHandler`.
4. Добавить Koin-модуль `clipboardModule` в список модулей `AllInOneApp`:
   ```kotlin
   singleOf(::ClipboardFeaturePlugin) bind FeaturePlugin::class
   singleOf(::ClipboardWsHandler) bind BridgeWsHandler::class
   ```
5. Всё — карточка сразу появляется на хабе, навигация работает, события `/ws` маршрутизируются автоматически.

---

## 4. Внутренняя архитектура модулей и технический стек

### 4.1. Паттерн экранов: MVI / Unidirectional Data Flow (UDF)

Каждый экран следует строгой однонаправленной модели данных:
- **`UiState`** — один неизменяемый `data class` (`StateFlow<UiState>`), оптимизированный под Compose (`@Immutable`).
- **`UiIntent` / `UiEvent`** — `sealed interface` действий пользователя (`RefreshClicked`, `CardAdded`, `ToggleBridge`).
- **`UiEffect`** — `Channel<UiEffect>` (`receiveAsFlow()`) для одноразовых событий (Snackbar, Haptic, открытие системных настроек, навигация).

Это полностью исключает рассинхронизацию состояния UI и делает ViewModel тривиально тестируемой на JVM.

### 4.2. Стек библиотек (актуальный для Kotlin `2.2.10` / AGP `9.5.1`)

| Слой | Библиотека | Назначение |
| :--- | :--- | :--- |
| **DI** | `io.insert-koin:koin-android`, `koin-androidx-compose`, `koin-androidx-workmanager` | Чистый Kotlin DSL, multibinding плагинов, нулевые проблемы с KSP/AGP 9.5 |
| **Навигация** | `androidx.navigation:navigation-compose` + `kotlinx-serialization-json` | Type-safe маршруты (`@Serializable data object MetroRoute`) |
| **Хранение** | `androidx.datastore:datastore-preferences` (+ `kotlinx-serialization` для списков/кэша) | Настройки, карты метро, кэш, порядок карточек |
| **Секреты и TLS** | Android Keystore (`AES/GCM/NoPadding`) + **BouncyCastle (`bcpkix-jdk18on`)** | Генерация self-signed ECDSA P-256 сертификата, вычисление SHA-256 отпечатка, шифрование токенов |
| **Встроенный сервер** | `io.ktor:ktor-server-cio`, `ktor-server-websockets`, `ktor-server-content-negotiation`, `ktor-serialization-kotlinx-json`, `ktor-network-tls-certificates` | Единый HTTPS (TLS 1.3) + WebSocket + WebDAV сервер на порту `8443` |
| **HTTP-клиент** | `io.ktor:ktor-client-okhttp` (или `okhttp3`) | Запросы к `metropoliten.by`, будущий статус VPS |
| **Фон и виджеты** | `androidx.work:work-runtime-ktx`, `androidx.glance:glance-appwidget`, `glance-material3` | Периодическая проверка метро, виджеты на рабочий стол |
| **QR-коды** | `com.google.zxing:core` (только генерация матрицы, без тяжёлого сканера) | Отрисовка QR-кода спаривания на Compose `Canvas` |
| **Иконки** | `androidx.compose.material:material-icons-extended` (или локальные векторные `ImageVector` для минимального веса APK) | Чёткая единая иконография (Rounded) |
| **Тесты** | `junit4`, `kotlinx-coroutines-test`, `app.cash.turbine:turbine`, `ktor-server-test-host`, `mockk` | Быстрые JVM-тесты для парсеров, ViewModel, WebDAV и WS |

### 4.3. Критические архитектурные детали Модуля 2 (`:feature:bridge`)

1. **Безопасность и TLS 1.3 (TOFU):**
   - При первом запуске генерируется ключ ECDSA P-256 и X.509-сертификат сроком на 10 лет (сохраняется в app-private PKCS12, пароль шифруется через Android Keystore `AES-GCM`).
   - Вычисляется `cert_sha256` (64 hex-символа) и криптостойкий 256-битный Bearer-токен (`SecureRandom`).
   - Проверка токена выполняется в constant-time (`MessageDigest.isEqual`), чтобы исключить timing attacks.
   - Переключатель **«Локальная сеть + WireGuard» / «Только WireGuard»**: в режиме «Только WireGuard» Ktor-плагин проверяет `call.request.local.localAddress` и отклоняет соединения, пришедшие не с WG-интерфейса (`tun*` / настроенный `wg_ip`).

2. **WebDAV-движок (`/dav/*`) — надёжный и без OOM:**
   - **Потоковый I/O:** `GET` и `PUT` работают стримингом (`InputStream` / `OutputStream` / `ByteReadChannel`) без загрузки файлов в RAM — безопасно для видео по 5–10 ГБ.
   - **`Range` / `206 Partial Content`:** корректный разбор `Range: bytes=start-end` и возврат `Accept-Ranges: bytes`, `Content-Range`, `ETag`, `Last-Modified` для перемотки видео и QuickLook на macOS.
   - **Защита от Path Traversal:** любой путь декодируется и приводится через `canonicalFile`; запрос с выходом за пределы выбранного корня (`/storage/emulated/0` или подпапки) получает `403 Forbidden`.
   - **Совместимость с macOS Finder & GNOME GVfs:**
     - минимальные `LOCK` / `UNLOCK` (in-memory таблица `opaquelocktoken:...` с TTL) — иначе Finder монтирует том в Read-Only;
     - `PROPFIND` (`Depth: 0` и `Depth: 1`, `Depth: infinity` -> `403` для защиты от рекурсивного сканирования всей памяти), корректный XML-экранированный `href` (URL-encoded UTF-8 для кириллицы и пробелов);
     - виртуальный фильтр мусора macOS: `.DS_Store`, `._*` хранятся в маленьком LRU-кэше в памяти (отвечают `201/200/204`, не попадают на диск S24), `.Spotlight-V100` / `.Trashes` / `.fseventsd` отклоняются с `403`.

3. **Жизненный цикл `BridgeForegroundService` на Galaxy S24:**
   - Единый `ForegroundService` (`foregroundServiceType="dataSync"`) запускает Ktor-сервер, регистрирует mDNS-сервис `_allinone._tcp` через `NsdManager`, держит `WifiManager.WifiLock` (`WIFI_MODE_FULL_LOW_LATENCY`) только при активной сессии.
   - Постоянное тихое уведомление показывает статус (`Wi-Fi · WebDAV вкл · 1 клиент`) и кнопку действия «Остановить».
   - **Quick Settings Tile (`BridgeTileService`)** напрямую связан с `BridgeController` — включает/выключает мост в 1 тап из шторки One UI.

4. **Последовательность работы моста:**

```mermaid
sequenceDiagram
    participant PC as "Desktop (GNOME / macOS)"
    participant Ktor as "BridgeServer (Ktor TLS 1.3 :8443)"
    participant Auth as "Auth & AccessPolicy"
    participant DAV as "WebDavEngine"
    participant WS as "WsDispatcher"
    participant Mod as "Feature WsHandler"

    PC->>Ktor: "HTTPS GET /api/ping (TLS Pinning + Bearer)"
    Ktor->>Auth: "Verify token & WireGuard-only rule"
    Auth-->>PC: "200 OK {status, device}"

    PC->>Ktor: "WSS /ws"
    Ktor->>WS: "Register ConnectedPeer"
    PC->>WS: "WsEnvelope(type='clipboard.push')"
    WS->>Mod: "onMessage(envelope)"
    Mod-->>PC: "WsEnvelope(type='clipboard.ack')"

    PC->>Ktor: "PROPFIND / PUT / GET /dav/Download/..."
    Ktor->>DAV: "Validate canonical path & stream file"
    DAV-->>PC: "207 Multi-Status / 206 Partial Content"
```

---

## 5. Дизайн-система и UX (Samsung Galaxy S24 / Android 16)

### 5.1. Визуальная концепция — «Calm Precision Instrument»

Приложение проектируется не как «свалка утилит», а как **спокойный, точный системный инструмент**, ощущающийся родным на Galaxy S24:
- **Никакого визуального шума:** чистая геометрия карточек, крупная читаемая типографика, воздух (`16dp` внешние отступы, `12dp` зазор в сетке, `20–24dp` скругления контейнеров).
- **Информативность с первого взгляда (glanceability):** вместо пустых кнопок «Открыть Метро» каждая карточка сразу показывает живые данные (`14 поездок`, `Wi-Fi · 2 мс`, `78% · Balanced`).
- **Эргономика одной руки (6.2" S24):**
  - `LargeTopAppBar` с `exitUntilCollapsedScrollBehavior` сдвигает первый ряд карточек в комфортную зону большого пальца;
  - частые действия (обновить карту, включить мост, показать QR) — в **1 тап** прямо с карточки или через `ModalBottomSheet` внизу экрана;
  - полная поддержка **Edge-to-Edge** и **Predictive Back** (Android 16).

### 5.2. Цветовая система и тёмная AMOLED-тема

1. **Базовая палитра — Material 3 Dynamic Color (Material You):**
   - по умолчанию подхватывает системную палитру обоев S24 (`dynamicDarkColorScheme` / `dynamicLightColorScheme`);
   - в настройках доступны 3 режима темы: **Системная**, **Светлая**, **Тёмная** + тумблер **«AMOLED чёрный»** (`surface = #000000`, карточки `surfaceContainerLow = #111318`, `surfaceContainer = #181B22` с деликатной обводкой `1dp` `outlineVariant` с альфой `0.28`, без тяжёлых теней);
   - запасная фирменная палитра (если отключён Dynamic Color): холодный графит + глубокий кобальт (`#4C8DFF`).

2. **Фиксированные семантические токены статусов** *(через `CompositionLocalProvider(LocalStatusColors)` — не искажаются от цвета обоев)*:

| Токен | Светлая тема | Тёмная тема | Использование |
| :--- | :--- | :--- | :--- |
| `active` / `activeContainer` | `#137333` / `#DDF4E4` | `#6DD58C` / `#133320` | Мост активен, USB/Wi-Fi, достаточный остаток поездок |
| `warning` / `warningContainer` | `#B06000` / `#FEF0D7` | `#FFB74D` / `#3B280D` | WireGuard fallback, `≤ 3` поездок, оффлайн-кэш |
| `error` / `errorContainer` | `#C5221F` / `#FDE2E1` | `#F28B82` / `#3F1717` | Нет доступа/разрешения, ошибка сети |
| `info` / `infoContainer` | `#1967D2` / `#DCEBFF` | `#7CACF8` / `#162A4A` | Активный обмен, синхронизация, уведомления |

### 5.3. Типографика и числа

- Основной шрифт: системный `SansSerif` / Variable Font Android 16 (согласуется с One UI).
- **Табличные цифры (`fontFeatureSettings = "tnum"`):** обязательны для счётчика поездок, пинга (`2 ms`), батареи (`84%`), скорости передачи (`48.2 МБ/с`), времени обновления (`08:40`) — цифры не «прыгают» при обновлении.
- **Моноширинный шрифт (`FontFamily.Monospace`):** номера карт метро группами `1234 5678 1234 5678`, локальные IP (`10.42.0.14:8443`), SHA-256 fingerprint блоками по 4 символа (`A3F9 10C4 ...`).

### 5.4. Компоненты `:core:ui` (переиспользуемый конструктор экранов)

Все модули собираются из единого набора компонентов:
- `AllInOneScaffold` — единый каркас с `LargeTopAppBar`, `WindowInsets`, SnackbarHost.
- `BentoToolCard` — стандартная карточка хаба (компактная 1×1 или широкая 2×1): тонированный бейдж иконки `40dp`, точка статуса, заголовок, крупный KPI (`titleLarge`/`headlineSmall` + `tnum`), подпись свежести и опциональная кнопка быстрого действия.
- `LiveBridgeHeroBanner` — верхняя живая карточка моста на хабе (переходит плавно через `AnimatedContent` между состояниями *Выкл*, *Ожидание*, *Подключён*).
- `StatusPill` — компактный чип (`● Wi-Fi · 2 мс`, `● Кэш · 08:40`, `● Только WG`).
- `SectionCard` + `SettingsRow` — сгруппированные карточки настроек в духе One UI / Material 3 Expressive (`20dp` скругление внешней группы, тонкие разделители внутри).
- `AllInOneBottomSheet` — единый `ModalBottomSheet` для форм (добавление карты, QR-код, выбор папки).
- `HapticHelper` — обёртка над `LocalHapticFeedback` (лёгкий отклик на тумблерах, `Confirm` при успешном обновлении/копировании, `Reject` при ошибке).

### 5.5. Проработка ключевых экранов (Wireframes)

#### Экран 1 — Хаб «Инструменты» (главный экран)
```text
┌─────────────────────────────────────┐
│  AllInOne                      [⚙]  │  ← LargeTopAppBar (сворачивается при скролле)
│  Galaxy S24 · Всё в норме           │
├─────────────────────────────────────┤
│ ┌─────────────────────────────────┐ │
│ │ ● Мост активен        [ Выкл ]  │ │  ← LiveBridgeHeroBanner (full-width)
│ │   Wi-Fi · 10.42.0.14 · WebDAV   │ │    тап по баннеру → экран «Мост»
│ └─────────────────────────────────┘ │
│                                     │
│ ┌───────────────┐ ┌───────────────┐ │  ← Адаптивная Bento-сетка (2 колонки)
│ │ [🚇]      [↻] │ │ [📋]     [↗]  │ │    правый верх — quick action в 1 тап
│ │ Метро         │ │ Буфер обмена  │ │
│ │ 14 поездок    │ │ Готов к синку │ │
│ │ до 24.01·08:40│ │ Fedora онлайн │ │
│ └───────────────┘ └───────────────┘ │
│ ┌───────────────┐ ┌───────────────┐ │
│ │ [📤]          │ │ [🎛]          │ │
│ │ Отправка      │ │ Пульт ПК      │ │
│ │ Share / QR    │ │ Слайды · Звук │ │
│ └───────────────┘ └───────────────┘ │
│ ┌─────────────────────────────────┐ │  ← Широкая карточка (WIDE)
│ │ [💻] Статус ноутбука   78% · 54°│ │    (после Модуля 8)
│ │   Balanced · Hybrid · VPS 14д   │ │
│ └─────────────────────────────────┘ │
└─────────────────────────────────────┘
```
*Навигация:* без перегруженного `NavigationBar` снизу — все инструменты доступны с одного экрана хаба, порядок карточек настраивается в `Настройки → Макет хаба` (включая скрытие ещё не используемых модулей).

#### Экран 2 — Модуль 1 «Минское метро» (`:feature:metro`)
```text
┌─────────────────────────────────────┐
│ ←  Проездной метро          [+] [⋮] │
├─────────────────────────────────────┤
│ ┌─────────────────────────────────┐ │  ← HorizontalPager (если карт > 1)
│ │  ОСНОВНАЯ КАРТА        [● Сеть] │ │    стилизованная транспортная карта
│ │                                 │ │    с мягким градиентом из primaryContainer
│ │  14 поездок                     │ │  ← displaySmall + tnum
│ │  Действует до 24.01.2027        │ │
│ │                                 │ │
│ │  1234 5678 1234 5678            │ │  ← monospace
│ │  Обновлено сегодня в 08:40  [↻] │ │
│ └─────────────────────────────────┘ │
│                                     │
│ ┌─────────────────────────────────┐ │  ← Если нет сети / мешает VPN:
│ │ ⚠ Показан кэш от 08:40          │ │    мягкий warningContainer-баннер
│ │   metropoliten.by недоступен    │ │
│ └─────────────────────────────────┘ │
│                                     │
│  ДЕТАЛИ ПО КАРТЕ                    │
│ ┌─────────────────────────────────┐ │  ← Отформатированные строки ответа
│ │ • Тип билета: На поездки        │ │    из блока container-items
│ │ • Срок действия: ...            │ │
│ └─────────────────────────────────┘ │
│                                     │
│  ФОН И УВЕДОМЛЕНИЯ                  │
│ ┌─────────────────────────────────┐ │
│ │ Автообновление     Каждые 6 ч ▸ │ │
│ │ Напоминать при     ≤ 3 поездок▸ │ │
│ │ Язык ответа         Рус / Бел   │ │
│ └─────────────────────────────────┘ │
└─────────────────────────────────────┘
```
*Glance-виджеты для рабочего стола S24:*
- **Компактный `2×1`:** иконка метро + `14 поездок` + `08:40` (тап открывает модуль).
- **Стандартный `4×1`:** название карты + крупный остаток + срок действия + кнопка `[↻]` ручного обновления прямо на виджете (при `≤ 3` поездок акцент плавно меняется на `warning`).

#### Экран 3 — Модуль 2 «Мост и сетевой диск» (`:feature:bridge`)
```text
┌─────────────────────────────────────┐
│ ←  Мост и диск               [QR]   │
├─────────────────────────────────────┤
│ ┌─────────────────────────────────┐ │
│ │  Сетевой мост          ( ====●) │ │  ← Крупный главный Switch + Haptic
│ │  ● Работает · 1 клиент (Fedora) │ │
│ │  Порт 8443 · TLS 1.3            │ │
│ └─────────────────────────────────┘ │
│                                     │
│  СЕТЕВЫЕ АДРЕСА                     │
│ ┌─────────────────────────────────┐ │
│ │ Wi-Fi (wlan0)   192.168.1.42 [⎘]│ │
│ │ WireGuard       10.8.0.2     [⎘]│ │
│ │ mDNS            _allinone._tcp  │ │
│ └─────────────────────────────────┘ │
│                                     │
│  СЕТЕВОЙ ДИСК (WEBDAV)              │
│ ┌─────────────────────────────────┐ │
│ │ Включить WebDAV        ( ====●) │ │
│ │ Корневая папка  Вся память   ▸  │ │
│ │ Фильтр macOS    .DS_Store / ._* │ │
│ └─────────────────────────────────┘ │
│                                     │
│  БЕЗОПАСНОСТЬ                       │
│ ┌─────────────────────────────────┐ │
│ │ Режим доступа  LAN + WireGuard▸ │ │  ← переключатель «Только WireGuard»
│ │ Спаривание ПК  Показать QR   ▸  │ │  ← открывает BottomSheet с QR на белом фоне
│ │ Отпечаток TLS  A3F9 10C4 ... ▸  │ │
│ └─────────────────────────────────┘ │
└─────────────────────────────────────┘
```
*Важная деталь QR-экрана:* сам QR-код всегда рендерится внутри контрастной **белой рамки с quiet-zone `16dp`** даже в AMOLED-тёмной теме, чтобы камера MacBook / скриншот / считыватель распознавали его мгновенно.

#### Экран 4 — Настройки и «Здоровье системы»
- Внешний вид (Тема, Dynamic Color, AMOLED чёрный, порядок карточек на хабе).
- Чеклист системных разрешений с живыми индикаторами (`Выдано` / `Требуется`):
  - Уведомления (`POST_NOTIFICATIONS`);
  - Доступ ко всем файлам (`MANAGE_EXTERNAL_STORAGE` — для WebDAV);
  - Исключение из оптимизации батареи One UI (чтобы мост не «засыпал»);
  - Доступ к «Не беспокоить» и чтению уведомлений (подключается на этапе Модуля 7).

---

## 6. Пошаговый план реализации

### Этап 0 — Фундамент, Multi-Module и Design System *(~1–2 вечера)*
- [x] Настроить многомодульную структуру в `android/settings.gradle.kts`: `:app`, `:core:model`, `:core:common`, `:core:data`, `:core:ui`, `:core:bridge-api`.
- [x] Обновить `android/gradle/libs.versions.toml`: добавить Koin 4, Navigation Compose, `kotlinx-serialization`, DataStore, Coroutines/Turbine.
- [x] Почистить `android/app/src/main/AndroidManifest.xml`: убрать ошибочные разрешения локации, добавить `INTERNET`, `ACCESS_NETWORK_STATE`, `ACCESS_WIFI_STATE`, `POST_NOTIFICATIONS`, `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_DATA_SYNC`.
- [x] Реализовать `:core:ui` (`AllInOneTheme` с Dynamic Color + AMOLED Dark + `LocalStatusColors`, `BentoToolCard`, `StatusPill`, `AllInOneScaffold`, `SectionCard`).
- [x] Реализовать `FeaturePlugin` registry, `HubScreen` (Bento-сетка), `SettingsScreen` (тема + чеклист разрешений) и подключить Koin в `AllInOneApp`.
- **DoD:** приложение собирается (`./gradlew testDebugUnitTest assembleDebug`), запускается на S24, отображает хаб, переключает светлую/тёмную/AMOLED темы.

### Этап 1 — Модуль 1: Минский метрополитен (`:feature:metro`) *(~1–2 вечера)*
- [x] Портировать логику `check_card.py` на Kotlin: клиент `metropoliten.by` (OkHttp, `POST` с `FILTER[UF_NUMBER]=%<16 цифр>%` и `language=ru|by`) + чистый HTML-парсер блока `container-items` (без строки «По состоянию на ...») + структурированный разбор остатка поездок и даты действия.
- [x] Покрыть HTML-парсер JVM unit-тестами (нормальный ответ на поездках, проездной на дни, карта не найдена, пустой/битый HTML, RU и BY ответы).
- [x] Сделать `DataStore`-репозиторий для списка карт (название, 16 цифр, кэш последнего ответа + timestamp).
- [x] Реализовать `MetroFeaturePlugin`, `MetroScreen` (карточка с `HorizontalPager`, оффлайн-баннер, добавление/редактирование/удаление карт через `ModalBottomSheet`, быстрое обновление прямо с хаба).
- [x] Добавить **Glance-виджет** (с кнопкой обновления) и **`WorkManager`** для фоновых обновлений + уведомления при малом остатке (`≤ 3` поездок).
- **DoD:** реальная карта проверяется на S24, кэш работает в авиарежиме, виджет обновляется с рабочего стола, unit-тесты парсера и ViewModel зелёные.

### Этап 2 — Ядро Моста (`:core:bridge-api` + `:feature:bridge`: TLS, API, WS, Service) *(~2–3 вечера)*
- [x] Зафиксировать формальный контракт в [PROTOCOL.md](./PROTOCOL.md) (схемы `/api/ping`, `/api/endpoints`, `/api/status`, `WsEnvelope`, JSON QR-спаривания) для синхронной работы с `gnome/` и будущим `macos/`.
- [x] Реализовать `TlsIdentityManager`: генерация ECDSA P-256 сертификата (BouncyCastle), хранение в защищённом PKCS12 (ключ в Android Keystore), расчёт `cert_sha256`, генерация/ротация Bearer-токена.
- [x] Поднять встроенный сервер `Ktor Netty` на `0.0.0.0:8443` с TLS 1.3 *(выбран Netty, т.к. Ktor CIO не поддерживает `sslConnector`)*, Bearer-аутентификацией и политикой доступа («LAN + WireGuard» vs «Только WireGuard»).
- [x] Реализовать базовые эндпоинты `/api/ping`, `/api/endpoints` (перебор `NetworkInterface`: `wlan0`, `swlan0`/`ap0`, `rndis0`, `tun*`), `/api/status` (заряд, зарядка, WebDAV) и `WSS /ws` с `WsDispatcher` поверх `Set<BridgeWsHandler>`.
- [x] Реализовать `BridgeForegroundService` (`dataSync`), `NsdManager` (`_allinone._tcp`), `BridgeTileService` (Quick Settings Tile в шторке S24), `BridgeScreen` и `ModalBottomSheet` с QR-кодом спаривания.
- **DoD:** сервер запускается с хаба и из шторки One UI; `curl --cacert/--pinnedpubkey` и `websocat` с Fedora успешно проходят `/api/ping`, `/api/endpoints` и `/ws` по Wi-Fi, хотспоту, USB (`adb forward`) и WireGuard.

### Этап 3 — Сетевой диск WebDAV (`:feature:bridge`) *(~2–3 вечера)*
- [x] Добавить разрешение `MANAGE_EXTERNAL_STORAGE` (с удобным переходом в настройки прямо из экрана «Мост» / «Разрешения») и выбор расшариваемого корня.
- [x] Реализовать потоковый `WebDavEngine` (`/dav/*`): `OPTIONS`, `PROPFIND` (`Depth: 0/1`), `PROPPATCH`, `MKCOL`, `GET` (с `Range` / `206 Partial Content`), `HEAD`, потоковый `PUT`, `DELETE`, `MOVE`, `COPY`.
- [x] Добавить in-memory `LOCK` / `UNLOCK` и виртуальный фильтр `.DS_Store` / `._*` / `.Spotlight-V100` (для бесшовной работы будущего macOS Finder).
- [x] Покрыть `WebDavEngine` JVM-тестами: path traversal, кириллица и пробелы в именах, `Range`-запросы, `LOCK`/`UNLOCK`, фильтрация AppleDouble, `PROPFIND` XML.
- **DoD:** диск монтируется в Fedora GNOME Files (`gio mount`) и `rclone mount`, видео воспроизводится с перемоткой, крупные файлы (1+ ГБ) копируются в обе стороны без роста RAM.

### Этап 4 — Инкрементальное расширение (Модули 3–9) *(по одному модулю, каждый как независимый `:feature:*`)*
После Этапов 0–3 инфраструктура полностью готова — новые модули добавляются изолированно по шаблону из раздела 3.5:
1. - [x] **`:feature:clipboard` (Модуль 4)** — минимальный тест-драйв `BridgeWsHandler` (двусторонний буфер обмена поверх `WSS /ws`: `clipboard.push`/`ack`/`request`, anti-loop, флаг `sensitive`/2FA, история до 30 записей, quick action `SEND` с хаба).
2. - [x] **`:feature:share` (Модуль 3)** — `ShareActivity` (`ACTION_SEND` / `ACTION_SEND_MULTIPLE`), конвертация `HEIC → JPG` через `ImageDecoder`, временная веб-страница загрузки/выгрузки `/share/{token}` через `BridgeRouteContributor` и `ShareWsHandler`.
3. - [x] **`:feature:notifications` (Модуль 7)** — `AllInOneNotificationListenerService` + `TelephonyCallback` (входящие звонки, `OtpCodeExtractor` для 2FA SMS, двусторонний DND через `DndWsHandler` с `source_device` + `timestamp` + дебаунс 2 с).
4. - [x] **`:feature:remote` (Модуль 6)** — пульт слайдов/медиа/блокировки ПК + `RemoteRouteContributor` для `/api/ring` и `RemoteWsHandler` для `remote.ring` («Найти телефон» поверх беззвучного режима).
5. - [x] **`:feature:status` (Модуль 8)** — приём телеметрии ноутбука по `/ws` (`StatusWsHandler`), белый список команд `asusctl`/`supergfxctl`, гистерезис батареи ±5%, статус VPS (`OkHttpVpsApiClient`), Glance-виджет «Статус» и Quick Settings Tile.
6. - [ ] **`:feature:scan` (Модуль 5)** — быстрая съёмка документа (CameraX / ML Kit Document Scanner) → отправка PDF/JPG на ПК.
7. - [ ] **`:feature:drivesync` (Модуль 9)** — собственный аналог `DriveSync` / `FolderSync` (автономный, не зависит от моста ПК): Google OAuth 2.0 (PKCE) + Google Drive API v3 (`changes.list` по `pageToken`, `md5Checksum`, `resumable upload`), пары папок с glob-фильтрами под Obsidian (`/storage/emulated/0/Documents/...` через `MANAGE_EXTERNAL_STORAGE`), сохранение конфликтов без затирания, `WorkManager` + `FileObserver` с дебаунсом, Dry-run, журнал и QS Tile / Glance-виджет.

---

## 7. Стратегия тестирования и контроля качества

| Уровень | Что проверяем | Инструменты |
| :--- | :--- | :--- |
| **JVM Unit (быстрые)** | HTML-парсер метро, path traversal и XML в WebDAV, `WsDispatcher`, постоянное сравнение токенов, ViewModel state transitions | `junit4`, `kotlinx-coroutines-test`, `turbine` |
| **Server Integration** | Полный HTTP/WebDAV/WS цикл без поднятия Android-эмулятора | `ktor-server-test-host` |
| **Real Device (Galaxy S24)** | Сборка APK, виджет Glance, QS Tile, блокировка экрана + Doze/One UI battery, роуминг USB → Wi-Fi → хотспот → WireGuard, потоковый `PUT`/`GET` 2 ГБ файла | Реальный S24 + Fedora ноутбук |
| **Протокол** | Совместимость JSON-схем между `android/` и `gnome/` | Единый `docs/PROTOCOL.md` + sample JSON fixtures в тестах |
