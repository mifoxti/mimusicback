# Push-уведомления (FCM) при закрытом приложении

## Backend (.env)

```env
# Service account JSON из Firebase Console → Project settings → Service accounts → Generate new private key
FCM_SERVICE_ACCOUNT_FILE=secrets/firebase-service-account.json

# Публичный URL API (для картинок в push и рассылках)
PUBLIC_BASE_URL=https://api.mifoxti.ru
```

Файл `secrets/firebase-service-account.json` **не коммитить** — только на ПК и VPS (`chmod 600`).

Устаревший вариант (если есть Legacy Server key):

```env
FCM_SERVER_KEY=AAAA...
```

После изменения `.env` перезапустите Ktor.

На VPS скопируйте JSON, например:

```bash
scp secrets/firebase-service-account.json user@server:/opt/mimusic/mimusicback-master/secrets/
```

## Flutter (Android / iOS)

Файлы уже в репозитории:

- `MiMusic/android/app/google-services.json`
- `MiMusic/ios/Runner/GoogleService-Info.plist`

Пересоберите приложение. При входе токен регистрируется на `POST /push/register`.

**iOS:** в Firebase → Cloud Messaging → Apple загрузите APNs key (.p8), иначе push на iPhone не придёт.

## Проверка

1. Войти на двух устройствах под разными пользователями.
2. С хоста отправить приглашение в colisten — гостю уведомление в шторку **при закрытом приложении**.
3. В логах сервера нет `FCM v1 HTTP 4xx`.

## Сборка релиза

```bash
flutter build apk --dart-define=API_BASE_URL=https://api.mifoxti.ru
```

Remote Config **не нужен**.
