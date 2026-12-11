# AllInOne Bridge Protocol (`v1`)

> Единый сетевой контракт между Android-сервером (`android/feature/bridge`) и десктопными компаньонами (`gnome/`, будущий `macos/`).
> Все клиенты используют одинаковый транспорт, авторизацию, спаривание и схемы JSON.

---

## 1. Транспорт, безопасность и TOFU Pinning

- **Протокол:** HTTPS (TLS 1.3 / TLS 1.2 fallback при необходимости), порт по умолчанию **`8443`**, бинд `0.0.0.0:8443`.
- **Сертификат сервера:** self-signed **ECDSA P-256 (`SHA256withECDSA`)**, генерируется на Galaxy S24 один раз и хранится в защищённом PKCS12 (ключ шифрования — в Android Keystore).
- **Проверка подлинности (TOFU):** десктопный клиент **не доверяет** системному списку CA для этого соединения и не проверяет совпадение IP в SAN; вместо этого он сравнивает **SHA-256 отпечаток DER-кодированного сертификата** (64 hex-символа в нижнем регистре) с отпечатком, сохранённым при спаривании.
- **Авторизация:** заголовок `Authorization: Bearer <token>` обязателен для всех `/api/*`, `/dav/*` и `/ws` (сравнение на сервере — constant-time).
- **Политика доступа (переключается на S24):**
  - `LAN_AND_WIREGUARD` — принимаются подключения с любых локальных интерфейсов (`wlan0`, `swlan0`, `rndis0`, `127.0.0.1` через `adb forward`) и WireGuard (`tun*`).
  - `WIREGUARD_ONLY` — принимаются только подключения через loopback (`127.0.0.1` / `::1`, USB `adb forward`) или WireGuard-адрес телефона; локальные Wi-Fi запросы получают `403 Forbidden`.

---

## 2. Формат спаривания (QR-код / JSON)

На экране «Мост и диск» на S24 генерируется QR-код (и копируемая JSON-строка):

```json
{
  "v": 1,
  "device": "Galaxy S24",
  "port": 8443,
  "wg_ip": "10.8.0.2",
  "local_ips": ["192.168.1.42"],
  "token": "<64-char hex bearer token>",
  "cert_sha256": "<64-char lowercase hex sha256 of leaf X.509 DER>"
}
```

- Поле `wg_ip` может быть `null`, если WireGuard на S24 не активен в момент спаривания (можно задать вручную позже).
- При ротации токена или перегенерации сертификата на S24 все старые клиенты теряют доступ до повторного спаривания.

---

## 3. Автообнаружение и выбор маршрута

### mDNS / Bonjour
- Сервис: `_allinone._tcp.` на порту `8443` (регистрируется через Android `NsdManager`).
- TXT-записи (не содержат секретов):
  - `v=1`
  - `device=Galaxy S24`
  - `fp=<первые 16 hex-символов cert_sha256>` (быстрая фильтрация без раскрытия токена).

### Приоритетный каскад на стороне ПК (`< 500 мс`)
1. **USB (`adb forward tcp:18443 tcp:8443`)** → `https://127.0.0.1:18443/api/ping`.
2. **Локальный Wi-Fi / Хотспот ПК / Хотспот или USB-модем S24:** параллельный `GET /api/ping` (таймаут `400 мс`) по кандидатам из Default Gateway, mDNS (`_allinone._tcp`) и `GET https://<wg_ip>:8443/api/endpoints`.
3. **WireGuard VPS:** `https://<wg_ip>:8443`.

---

## 4. REST API (`/api/*`)

Все ответы в кодировке UTF-8, `Content-Type: application/json`. Заголовок `Authorization: Bearer <token>` обязателен.

### `GET /api/ping`
Быстрая проверка доступности маршрута и валидности токена.

```json
{
  "ok": true,
  "v": 1,
  "device": "Galaxy S24",
  "server_time_ms": 1733500000000
}
```

### `GET /api/endpoints`
Список актуальных сетевых интерфейсов телефона (для автоматического перехода с WireGuard на прямой Wi-Fi / хотспот).

```json
{
  "port": 8443,
  "wg_ip": "10.8.0.2",
  "local_ips": [
    { "interface": "wlan0", "address": "192.168.1.42", "kind": "wifi" },
    { "interface": "swlan0", "address": "10.42.0.1", "kind": "hotspot" }
  ],
  "webdav_enabled": true,
  "access_policy": "LAN_AND_WIREGUARD"
}
```

Значения `kind`: `"wifi"`, `"hotspot"`, `"usb_tether"`, `"wireguard"`, `"other"`.

### `GET /api/status`
Состояние устройства и моста.

```json
{
  "device": "Galaxy S24",
  "battery_percent": 84,
  "is_charging": false,
  "webdav_enabled": true,
  "access_policy": "LAN_AND_WIREGUARD",
  "connected_peers": 1,
  "uptime_ms": 124500
}
```

---

## 5. Двусторонний канал реального времени (`WSS /ws`)

Подключение: `wss://<host>:8443/ws` с заголовком `Authorization: Bearer <token>`.
Опциональные заголовки клиента при подключении:
- `X-AllInOne-Peer-Id`: стабильный ID клиента (например, `fedora-laptop`);
- `X-AllInOne-Peer-Name`: отображаемое имя (например, `Fedora GNOME`);
- `X-AllInOne-Platform`: `linux` | `macos` | `android`.

### Формат сообщения (`WsEnvelope`)

```json
{
  "v": 1,
  "id": "550e8400-e29b-41d4-a716-446655440000",
  "type": "system.ping",
  "source": "fedora",
  "ts": 1733500000000,
  "payload": {}
}
```

### Системные типы событий (Этап 2)
- `system.hello` (сервер → клиент сразу после подключения): `{ "device": "Galaxy S24", "v": 1, "peer_id": "..." }`
- `system.ping` ↔ `system.pong`: проверка живости канала (keepalive `30 с`).

### Модуль 3 — Свой «AirDrop» и гостевой обмен (`share.*`, `/api/share/*`, `/share/{token}`)
- `share.url` (S24 → ПК): `{ "item_id": "...", "url": "https://...", "title": "...", "action": "open" | "copy" }`.
- `share.text` (S24 → ПК): `{ "item_id": "...", "text": "...", "title": "..." }`.
- `share.file_ready` (S24 → ПК): `{ "file_id": "...", "name": "IMG.jpg", "mime": "image/jpeg", "size": 12345, "download_path": "/api/share/files/<file_id>", "converted_from_heic": true }`; ПК скачивает файл потоково по авторизованному `GET /api/share/files/{fileId}` (Bearer token).
- `share.ack` (ПК → S24): `{ "file_id": "..." }` или `{ "item_id": "..." }` — подтверждает доставку/сохранение.
- Публичный гостевой режим (без Bearer-токена, собственный 128-битный одноразовый токен с TTL и constant-time проверкой):
  - `GET /share/{token}` — автономная HTML-страница скачивания и выгрузки файлов;
  - `GET /share/{token}/files/{fileId}` — потоковое скачивание файлов текущей гостевой сессии;
  - `POST /share/{token}/upload` (`X-File-Name` URL-encoded) — потоковая выгрузка файла с чужого ПК на S24.

### Модуль 4 — Общий буфер обмена (`clipboard.*`)
- `clipboard.push` (S24 ↔ ПК):
  - текст: `{ "text": "...", "mime": "text/plain", "sensitive": false }` (лимит 256 КБ UTF-16 символов; на Android 16 при `sensitive: true` выставляется `ClipDescription.EXTRA_IS_SENSITIVE`);
  - изображение / скриншот (S24 → ПК): `{ "mime": "image/png"|"image/jpeg"|"image/webp"|"image/gif", "image_base64": "...", "size": 420123, "sensitive": false }` (лимит 10 МБ; на Fedora GNOME кладётся в Wayland-буфер через `wl-copy --type <mime>`).
- `clipboard.ack` (ответ на `clipboard.push`): `{ "reply_to": "<envelope_id>", "applied": true }`.
- `clipboard.request` (ПК → S24): запрос последнего известного текста буфера (S24 отвечает `clipboard.push` с полем `reply_to`).

### Модуль 6 — Пульт ПК и «Найти телефон» (`remote.*`, `/api/ring`)
- `remote.command` (S24 → ПК): `{ "action": "<whitelisted_action>" }` — разрешённые действия: `slide_next`, `slide_prev`, `slide_start`, `slide_start_ctrl_f5`, `slide_escape`, `media_play_pause`, `media_next`, `media_prev`, `volume_up`, `volume_down`, `volume_mute`, `lock_screen`.
- `remote.ring` (ПК → S24): `{ "action": "start" | "stop", "duration_sec": 30 }` → ответ `remote.ring_ack`: `{ "reply_to": "<envelope_id>", "ringing": true | false }`.
- Авторизованный REST (`Authorization: Bearer <token>`):
  - `POST /api/ring?duration=30` (или `?action=stop`) → `{ "ok": true, "ringing": true, "duration_sec": 30 }`;
  - `DELETE /api/ring` → `{ "ok": true, "ringing": false }`.

### Модуль 7 — Звонки, 2FA-коды и DND (`notify.*`, `dnd.*`)
- `notify.call` (S24 → ПК): `{ "state": "ringing" | "answered" | "ended", "caller": "Анна", "app": "Telegram", "pause_media": true }`.
- `notify.otp` (S24 → ПК): `{ "code": "482910", "sender": "Alfa-Bank", "package": "com.samsung.android.messaging", "snippet": "..." }`.
- `dnd.state` (S24 ↔ ПК): `{ "enabled": true, "source_device": "s24" | "fedora" | "macbook", "timestamp": 1733500000000 }` (дебаунс `2 с` и игнор собственного `source_device` против петель).
- `dnd.ack` (ответ на `dnd.state`): `{ "reply_to": "<envelope_id>", "applied": true, "enabled": true }`.

### Модуль 8 — Статус ноутбука, питание и VPS (`status.*`, `power.*`)
- `status.telemetry` (ПК → S24): `{ "host": "Fedora ROG", "platform": "linux", "battery_percent": 78, "is_charging": false, "cpu_temp_c": 54, "fan_rpm": 2400, "power_profile": "Balanced", "system_power_mode": "balanced", "gpu_mode": "Hybrid", "charge_limit_percent": 80, "uptime_sec": 14400 }`.
- `status.request` (S24 → ПК): запрос свежего снапшота телеметрии.
- `power.command` (S24 → ПК, белый список): `{ "kind": "profile", "value": "Quiet"|"Balanced"|"Performance", "sync_modes": true|false, "cmd_id": "..." }`, `{ "kind": "system_power_mode", "value": "power-saver"|"balanced"|"performance", "sync_modes": true|false, "cmd_id": "..." }`, `{ "kind": "charge_limit", "value": 60|80|100, "cmd_id": "..." }`, `{ "kind": "gpu_mode", "value": "Integrated"|"Hybrid", "cmd_id": "..." }` (опциональное `sync_modes`: при `true` оба режима `asusctl` и GNOME приводятся к соответствующей паре, при `false` второй режим гарантированно сохраняется без дрейфа; `cmd_id` возвращается в `power.ack` для строгой корреляции и отсечения устаревших быстрых нажатий).
- VPS HTTP API (поверх WireGuard): `GET <base>/status`, `POST <base>/restart` `{ "service": "<whitelisted>" }`.

### Зарезервированные префиксы для остальных модулей Этапа 4
- `scan.*` — Модуль 5 (сканы документов).

---

## 6. Сетевой диск WebDAV (`/dav/*`)

- Авторизация: обязательный `Authorization: Bearer <token>` и соблюдение политики доступа (`LAN_AND_WIREGUARD` / `WIREGUARD_ONLY`); если WebDAV выключен на S24 или не выдано разрешение `MANAGE_EXTERNAL_STORAGE`, возвращается `503 Service Unavailable`.
- Поддержка методов (`DAV: 1, 2`): `OPTIONS`, `PROPFIND` (`Depth: 0/1`; `Depth: infinity` → `403` с `<D:propfind-finite-depth/>`), `PROPPATCH`, `MKCOL`, `GET` (потоковый + `Accept-Ranges: bytes` / `206 Partial Content` / `416`), `HEAD`, потоковый атомарный `PUT` (чанки 64 КБ без буферизации в RAM), `DELETE`, `MOVE`, `COPY`, in-memory `LOCK` / `UNLOCK` (`opaquelocktoken:...` с TTL и refresh по заголовку `If`).
- Безопасность: каноническая проверка пути (`File.canonicalFile`) строго внутри выбранного корня (`/storage/emulated/0` или выбранная папка) с отклонением `..`, закодированных разделителей и symlink-выходов (`403 Forbidden`).
- Виртуализация служебного мусора macOS (настраивается): `.DS_Store` и `._*` хранятся в ограниченном LRU-кэше в памяти без записи на диск S24; `.Spotlight-V100`, `.Trashes`, `.fseventsd` отклоняются с `403 Forbidden`.
