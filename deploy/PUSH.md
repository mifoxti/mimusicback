# Push-уведомления (FCM) при закрытом приложении

## Backend (.env)

```env
# Ключ Firebase Cloud Messaging (Legacy) — Project settings → Cloud Messaging → Server key
FCM_SERVER_KEY=AAAA...

# Публичный URL API (для картинок в push и рассылках)
PUBLIC_BASE_URL=https://your-domain.example:8080
```

После изменения `.env` перезапустите Ktor.

## Flutter (Android / iOS)

1. Создайте проект в [Firebase Console](https://console.firebase.google.com/).
2. Добавьте Android-приложение с package `com.example.mimusic`.
3. Скачайте `google-services.json` → `MiMusic/android/app/google-services.json`.
4. Для iOS: `GoogleService-Info.plist` в `MiMusic/ios/Runner/`.
5. Пересоберите приложение: `flutter run`.

При входе в аккаунт токен регистрируется на `POST /push/register`.

## Проверка

1. Войти на двух устройствах под разными пользователями.
2. С хоста отправить приглашение в colisten — гостю должно прийти уведомление в шторку **даже при закрытом приложении**.
3. В логах сервера не должно быть ошибок `FCM HTTP`.

## Картинки в шторке

- Admin-рассылка: загружайте фото в админке; в push уходит абсолютный URL (`PUBLIC_BASE_URL` + `/notifications/images/...`).
- Заявки в друзья / colisten: аватар актора (`/users/{id}/avatar`).
