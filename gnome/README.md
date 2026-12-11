# AllInOne — Fedora / GNOME Companion

Десктопный фоновый демон (`allinone-daemon`), CLI (`allinone`) и нативное **GTK4 + Libadwaita** приложение (`allinone-gui`) для связки ноутбука на **Fedora Linux / GNOME (Wayland)** с Android-приложением `AllInOne` (`../android/`).

Реализует контракт [../docs/PROTOCOL.md](../docs/PROTOCOL.md) и план [../docs/INTEGRATION_GNOME.md](../docs/INTEGRATION_GNOME.md):
- **TLS 1.3 + TOFU SHA-256 Certificate Pinning** (без `sudo`, без `davfs2` и без правки системных CA);
- хранение токена и отпечатка сертификата в **GNOME Keyring** (`libsecret`);
- приоритетный каскад маршрутов (`<500 мс`): **USB (`adb forward`) → Wi-Fi / Хотспот (Default Gateway + Avahi `_allinone._tcp` + `/api/endpoints`) → WireGuard**;
- потоковый локальный loopback-прокси WebDAV (`http://127.0.0.1:18080/dav/`) + нативное монтирование в **GNOME Files (Nautilus)** через `gio mount` (и опциональный `rclone mount`);
- постоянный канал **`WSS /ws`** (с проверкой SHA-256 до HTTP Upgrade):
  - **Модуль 3 (Share / «AirDrop»):** приём ссылок (`xdg-open` / копирование), текста и потоковое скачивание файлов в `~/Downloads/AllInOne` с уведомлениями GNOME;
  - **Модуль 4 (Общий буфер обмена):** двусторонний синк Wayland (`wl-copy` / `wl-paste --watch`) с защитой от петель;
  - **Модуль 6 (Пульт и «Найти телефон»):** слайды (`xdg-desktop-portal` RemoteDesktop), медиа (MPRIS D-Bus), громкость (`wpctl`), блокировка экрана (`loginctl`) и `allinone ring`;
  - **Модуль 7 (Звонки, 2FA, DND):** критические уведомления о звонках + автопауза MPRIS, автокопирование 2FA OTP-кодов, двусторонняя синхронизация DND (`gsettings show-banners`);
  - **Модуль 8 (Статус ASUS ROG):** телеметрия (`BAT1`, `coretemp`, `asus` fan RPM, `asusctl`, `supergfxctl`) и удалённое переключение профиля/лимита заряда/GPU по белому списку.

---

## Установка (Fedora 44 / Python 3.12+)

```bash
cd gnome
pip install --user --no-build-isolation -e .
```

## Быстрый старт

1. **Спаривание с Galaxy S24** (скопируй JSON из экрана *«Мост и диск»* на телефоне):
   ```bash
   allinone pair
   # или:
   allinone pair --json '{"v":1,"device":"Galaxy S24",...}'
   ```

2. **Установка и запуск фонового демона (`systemd --user`):**
   ```bash
   allinone install-service
   ```
   *(Для отладки в терминале можно запустить вручную: `allinone daemon -v`.)*

3. **Проверка статуса и маршрутов:**
   ```bash
   allinone status
   allinone routes
   ```

4. **Монтирование диска S24 в GNOME Files (Nautilus):**
   ```bash
   allinone mount --open    # монтирует GVfs + создаёт симлинк ~/GalaxyS24 и открывает Nautilus
   allinone umount          # аккуратно размонтирует и удаляет симлинк
   ```
   Резервный FUSE-режим (для `git` / IDE):
   ```bash
   allinone mount --rclone
   allinone umount --rclone
   ```

5. **Повседневные CLI-команды поверх `WSS /ws`:**
   ```bash
   allinone clip "текст"           # отправить текст на S24 (или без аргумента — из буфера Wayland)
   allinone clip --pull            # запросить буфер с S24
   allinone shares                 # список полученных ссылок и файлов
   allinone ring                   # «Найти телефон» (звонок поверх беззвучного; --stop чтобы выключить)
   allinone telemetry              # датчики и профили ASUS ROG (--push отправить на S24)
   ```

6. **Нативное десктопное приложение (GTK4 + Libadwaita):**
   ```bash
   allinone install-desktop        # добавляет иконку и ярлык AllInOne в меню приложений GNOME
   allinone gui                    # или просто `allinone-gui` / запуск из меню GNOME
   ```

7. **Опционально — автопереключение на USB при подключении кабеля (`udev`):**
   ```bash
   sudo cp packaging/99-allinone-samsung.rules /etc/udev/rules.d/
   sudo udevadm control --reload-rules
   ```

## Тесты

```bash
cd gnome
python3 -m pytest -v
```
