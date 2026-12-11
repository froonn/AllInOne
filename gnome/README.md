# AllInOne — Fedora / GNOME Companion

Десктопный фоновый демон (`allinone-daemon`) и CLI (`allinone`) для связки ноутбука на **Fedora Linux / GNOME (Wayland)** с Android-приложением `AllInOne` (`../android/`).

Реализует контракт [../docs/PROTOCOL.md](../docs/PROTOCOL.md) и план [../docs/INTEGRATION_GNOME.md](../docs/INTEGRATION_GNOME.md):
- **TLS 1.3 + TOFU SHA-256 Certificate Pinning** (без `sudo`, без `davfs2` и без правки системных CA);
- хранение токена и отпечатка сертификата в **GNOME Keyring** (`libsecret`);
- приоритетный каскад маршрутов (`<500 мс`): **USB (`adb forward`) → Wi-Fi / Хотспот (Default Gateway + Avahi `_allinone._tcp` + `/api/endpoints`) → WireGuard**;
- потоковый локальный loopback-прокси WebDAV (`http://127.0.0.1:18080/dav/`) + нативное монтирование в **GNOME Files (Nautilus)** через `gio mount` (и опциональный `rclone mount`).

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

5. **Опционально — автопереключение на USB при подключении кабеля (`udev`):**
   ```bash
   sudo cp packaging/99-allinone-samsung.rules /etc/udev/rules.d/
   sudo udevadm control --reload-rules
   ```

## Тесты

```bash
cd gnome
python3 -m pytest -v
```
