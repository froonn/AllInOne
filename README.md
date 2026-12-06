# AllInOne

Личный набор утилит («швейцарский нож») для Samsung Galaxy S24 и его десктопные компаньоны с единым протоколом связи (HTTPS TLS 1.3 + SHA-256 pinning, WebDAV, WebSocket).

## Структура репозитория

- `android/` — Android-приложение (Kotlin, Jetpack Compose, встроенный Ktor-сервер). Открывать в Android Studio как корень проекта.
- `gnome/` — десктопный компаньон для Fedora Linux / GNOME (фоновый демон, CLI, в перспективе GTK4 + Libadwaita).
- `macos/` — *(планируется)* нативный компаньон для macOS (Swift / SwiftUI `MenuBarExtra`).
- `docs/` — общая документация и планы развития:
  - [docs/PLAN.md](./docs/PLAN.md) — общий план экосистемы, этапы и список модулей;
  - [docs/ANDROID_PLAN.md](./docs/ANDROID_PLAN.md) — детальная архитектура, масштабирование, дизайн-система и план реализации Android;
  - [docs/PROTOCOL.md](./docs/PROTOCOL.md) — формальный контракт протокола (`/api/*`, `WSS /ws`, `/dav/*`, QR-спаривание, TLS pinning);
  - [docs/INTEGRATION_GNOME.md](./docs/INTEGRATION_GNOME.md) — план интеграции с Fedora / GNOME;
  - [docs/INTEGRATION_MACOS.md](./docs/INTEGRATION_MACOS.md) — план интеграции с macOS.
