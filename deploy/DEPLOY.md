# Деплой MiMusic Backend и админка

## Что заливать на сервер

| Что | Куда | Как |
|-----|------|-----|
| **Код бэкенда** | `/opt/mimusic/mimusicback-master/` (или свой путь) | `git clone` / `git pull` на VPS |
| **Секреты** | `.env` в корне бэка (не в git) | Скопировать с ПК: `scp .env user@server:/opt/mimusic/mimusicback-master/.env` |
| **Схема БД** | PostgreSQL | Один раз: `psql ... -f db/schema/pgsql_starter_code.sql` |
| **Музыка** | `music_storage/` | SFTP / rsync; в git не хранится |
| **Картинки, OTA** | `file_storage/` | SFTP (аватары, обложки, `releases/android/latest.apk`) |
| **JAR** | собирается на сервере или локально | `./gradlew buildFatJar` → `build/libs/*-all.jar` |

Клиент Flutter (**MiMusic/**) на VPS **не нужен** — только APK у пользователей и URL API в приложении.

---

## Переменные `.env` (обязательно)

```env
DB_HOST=localhost
DB_PORT=5432
DB_NAME=music_app
DB_USER=mimusic
DB_PASSWORD=...

MUSIC_STORAGE_DIR=/opt/mimusic/data/music_storage
FILE_STORAGE_ROOT=/opt/mimusic/data/file_storage

ADMIN_PANEL_PASSWORD=длинный-секрет-для-веб-админки

REQUIRE_INVITE_KEY=true
```

После старта сервер выставит **`mifoxti` → `is_admin=true`** (если такой пользователь есть в БД).

---

## Запуск

```bash
cd /opt/mimusic/mimusicback-master
./gradlew buildFatJar
java -jar build/libs/mimusicback-master-0.0.1-all.jar
```

Или systemd + nginx proxy на `https://api.ваш-домен.ru` → `127.0.0.1:8080`.

Установить на сервере: **Java 20+**, **PostgreSQL**, **ffmpeg** (`apt install ffmpeg`).

---

## Веб-модерация (вместо «редактора БД»)

Открой в браузере:

```text
https://api.ваш-домен.ru/admin/
```

Пароль = значение `ADMIN_PANEL_PASSWORD` из `.env`.

- **Треки** — метаданные, исполнители (через запятую), смена загрузившего, замена обложки и аудио, удаление;
- **Очередь** — треки после удаления автора (`moderation_pending`);
- **Пользователи** — ник, admin; при удалении треки **не** удаляются, уходят в очередь;
- **Мысли** — правка текста и вложений, удаление;
- **Уведомления** — рассылка в приложение (тип `admin_message`).

Картинки грузятся с тех же URL, что и приложение (`/tracks/{id}/cover`, `/users/{id}/avatar`).

Альтернатива с тем же паролем: запросы к API с заголовком `X-Admin-Key: ваш-пароль`, либо вход в приложении под пользователем с `is_admin=true` и `Authorization: Bearer <token>`.

---

## FileZilla (SFTP)

Подключение: хост VPS, пользователь SSH, протокол **SFTP**.

| Локально | На сервере |
|----------|------------|
| `app-release.apk` | `file_storage/releases/android/latest.apk` |
| правка версии | `file_storage/releases/android/manifest.json` |
| редко — файлы вручную | `music_storage/...`, `file_storage/avatars/`, `file_storage/covers/tracks/` |

После смены APK обнови `manifest.json` (`versionCode` больше, чем в приложении) и перезапусти Ktor (или только замени APK — хеш пересчитается).

---

## Чего не открывать в интернет

- PostgreSQL `5432`
- Adminer/pgAdmin без пароля и VPN

---

## Обновление версии

1. `git pull` в `mimusicback-master`
2. `./gradlew buildFatJar` + перезапуск сервиса
3. При необходимости — новый APK + `manifest.json` через SFTP
