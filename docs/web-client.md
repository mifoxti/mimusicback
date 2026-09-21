# Веб-клиент MiMusic

После запуска Ktor клиент доступен на `http://localhost:8080/` и `/web/`.
HTML, CSS и JS входят в ресурсы backend: отдельный npm build не нужен.
После изменения ресурсов перезапустите backend или пересоберите серверный артефакт.
Клиент использует API на том же origin. Ссылок на админку в публичном клиенте нет.
Админка остаётся по прямому адресу `/admin/` и защищена прежней авторизацией.

Работают: каталог, поиск, регистрация/вход/выход, избранное, личные и публичные
плейлисты, создание/редактирование плейлиста, добавление/удаление треков из него,
загрузка собственного аудио, очередь, перемотка, повтор, случайный порядок,
громкость и Media Session в поддерживающих браузерах. Переходы между разделами
не пересоздают аудиоплеер. Нет polling; обновление позиции меняет только прогресс.

Веб-клиент поддерживает открытые комнаты совместного прослушивания, список друзей,
профиль, полноэкранный плеер и палитру от обложки. Offline-кеш и импорт аудио
из внешних сервисов пока не реализованы. Токен хранится только в sessionStorage:
вход сохраняется при обновлении текущей вкладки, но не после её закрытия. Пароль
не сохраняется. Кнопка выхода отзывает текущую серверную сессию; остальные
устройства остаются в аккаунте.

## Проверка без рабочей БД

`node tools/web-preview.mjs` поднимает одноразовый тестовый API на
`http://127.0.0.1:8766`. Это тестовые названия, обложки и беззвучный WAV,
а не пользовательская библиотека. Сервер слушает только loopback, хранит изменения
в памяти и не включён в production-ресурсы. Остановить: Ctrl+C.

Backend-регрессии:

```powershell
$env:JAVA_HOME = 'D:\AmazonCoretto'
.\gradlew.bat test --tests com.example.ApplicationTest --tests com.example.auth.BrowserSessionRoutingTest --tests com.example.utils.TrackAudioRangeTest --tests com.example.utils.StreamLimitsTest --no-daemon
```

## Android по USB к этому же серверу

Включить отладку по USB и подтвердить доступ компьютеру на телефоне.
Запустить PostgreSQL с параметрами из `.env`, затем backend:

```powershell
cd D:\Programming\MiMusic\mimusicback-master
$env:JAVA_HOME = 'D:\AmazonCoretto'
.\gradlew.bat run
```

В другом PowerShell:

```powershell
cd D:\Programming\MiMusic\MiMusic
adb devices
adb reverse tcp:8080 tcp:8080
D:\dev\flutter\bin\flutter.bat run --profile --dart-define=API_BASE_URL=http://127.0.0.1:8080
```

При нескольких устройствах укажите `adb -s SERIAL reverse ...` и
`flutter run -d SERIAL ...`. После переподключения USB повторите reverse.
Если adb отсутствует в PATH, используйте `D:\AndroidSDK\platform-tools\adb.exe`.
Profile-сборка разрешает HTTP к loopback и адресу эмулятора. Release-политика
не менялась. Для hot reload замените `--profile` на `--debug`; плавность проверяйте
в profile на физическом устройстве, не в debug.
