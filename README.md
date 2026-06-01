# 🎧 MiMusic Backend — сервер для музыкальной платформы

![Platform](https://img.shields.io/badge/platform-JVM%20%7C%20Windows%20%7C%20Linux-orange)
![Kotlin](https://img.shields.io/badge/Kotlin-2.1+-7F52FF?logo=kotlin&logoColor=white)
![Ktor](https://img.shields.io/badge/Ktor-3.1-087CFA?logo=ktor&logoColor=white)
![PostgreSQL](https://img.shields.io/badge/PostgreSQL-4169E1?logo=postgresql&logoColor=white)
![Status](https://img.shields.io/badge/status-active-brightgreen)

**MiMusic Backend** — REST и WebSocket API для клиента MiMusic: каталог треков, социальные функции, совместное прослушивание, студия загрузок и OTA-обновления Android.

> Обновления и инструкции по клиенту — в [Telegram-канале](https://t.me/evtumi).

---

## ✨ Возможности

| Область | Что делает сервер |
|--------|-------------------|
| **Каталог** | Треки, исполнители, поиск, чарты, рекомендации по жанрам, история прослушивания |
| **Медиа** | Стрим AAC с **HTTP Range**, обложки и аватары по URL, транскод через **ffmpeg** |
| **Аккаунты** | Регистрация с инвайт-ключом, вход, профиль `GET/PUT /me`, публичные профили |
| **Социальное** | Лайки, друзья, мысли и комментарии, уведомления |
| **Colisten** | Комнаты совместного прослушивания: REST + WebSocket, права хоста и гостей |
| **Студия** | Multipart-загрузка треков, обложек, альбомов и плейлистов; статистика прослушиваний |
| **OTA** | Манифест Android-сборок и раздача APK из `file_storage/releases/` |

---

## 🛠 Технологии

- **Kotlin 2.1** + **Ktor 3** (CIO, Auth, CORS, WebSockets, kotlinx.serialization)
- **Exposed** + **HikariCP** — PostgreSQL (H2 для тестов)
- **mp3agic** + **ffmpeg/ffprobe** — метаданные и конвертация в AAC (M4A)
- **Logback** — логирование

---

## 📦 Структура проекта

```
mimusicback-master/
├── src/main/kotlin/
│   ├── features/             # REST-маршруты: tracks, upload, friends, …
│   ├── colisten/             # Комнаты и WebSocket
│   ├── database/             # Exposed-таблицы и bootstrap
│   ├── services/             # Транскод, сканер, рекомендации
│   └── Application.kt
├── db/schema/                # SQL-схема PostgreSQL
├── music_storage/            # Аудиофайлы (не в git)
├── file_storage/             # Аватары, обложки, OTA (не в git)
├── load-tests/               # Нагрузочные сценарии k6
├── .env.example
└── README.md
```

---

## 🚀 Быстрый старт

### 1. База данных

Примени схему к PostgreSQL:

```bash
psql -U postgres -d music_app -f db/schema/pgsql_starter_code.sql
```

### 2. Конфигурация

Скопируй `.env.example` → `.env` и задай подключение к БД:

```env
DB_HOST=localhost
DB_PORT=5432
DB_NAME=music_app
DB_USER=postgres
DB_PASSWORD=...

MUSIC_STORAGE_DIR=music_storage
FILE_STORAGE_ROOT=file_storage
```

При `gradlew run` переменные из `.env` подхватываются автоматически, если их нет в системе.

### 3. FFmpeg (для загрузки треков в студии)

```powershell
winget install Gyan.FFmpeg
```

Если бинарники не в PATH:

```env
FFMPEG_BIN_DIR=C:\path\to\ffmpeg\bin
```

### 4. Запуск

```powershell
.\gradlew.bat run
```

Проверка: `GET http://127.0.0.1:8080/`

| Сценарий | Команда |
|----------|---------|
| **Windows (скрипт)** | `.\run-dev.ps1 run` |
| **Тесты** | `.\gradlew.bat test` |
| **Fat JAR** | `.\gradlew.bat buildFatJar` |

При старте сидируются жанры, тестовый инвайт-ключ `TESTK-EYDEV-BUILD` и служебные пользователи для сканера и инвайтов.

---

## 📊 О проекте

- **~108** Kotlin-файлов в `src/`, **~8k** строк кода
- Единая медиатека: любой авторизованный пользователь может слушать любой трек и лайкать его
- Аудио хранится в `music_storage/`, изображения — в `file_storage/`; в БД только ключи путей

---

## 📚 Ссылки

- [Документация Ktor](https://ktor.io/docs/home.html)
- [Клиент MiMusic (Flutter)](https://github.com/mifoxti/MiMusic2) — отдельный репозиторий
- [Канал обновлений в Telegram](https://t.me/evtumi)

---

*Сервер, на котором музыка становится общей — от соло до colisten.* 🎶
