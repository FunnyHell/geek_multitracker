# Yearbook

Персональный мульти-трекер цифровой активности: игры (Steam, игры вне Steam, эмуляторы, мобильные), музыка (Spotify), аниме и манга (MyAnimeList), ручные привычки с таймером. Аналитика и «Итоги года» в духе Spotify Wrapped. Работает на Windows, Linux и Android, синхронизация между устройствами — local-first.

Архитектура и схема БД описаны в [ARCHITECTURE.md](ARCHITECTURE.md).

## Модули

| Модуль | Что внутри | Платформы |
|---|---|---|
| `:shared` | домен, SQLDelight-схема, синхронизация, коллекторы, аналитика, эквиваленты | Android, JVM, mingwX64, linuxX64 |
| `:composeApp` | UI на Compose Multiplatform | Android, JVM (десктоп) |
| `:androidApp` | Android-приложение: сервис таймера, WorkManager, UsageStats | Android 11+ |
| `:desktopDaemon` | фоновый сервис на Kotlin/Native: трей, процессы, синхронизация, локальный API | Windows x64, Linux x64 |
| `:relayServer` | self-hosted relay для синхронизации через интернет | JVM |

## Сборка

Требования: JDK 17+ (для relay-сервера Gradle сам скачает JDK 21), Android SDK с platform `android-37.1`
(путь — в `local.properties`: `sdk.dir=...`). Для Linux-демона нужны заголовки libdbus (`libdbus-1-dev` / `dbus-devel`).
Kotlin/Native-тулчейн Gradle скачивает сам при первой сборке демона.

```bash
./gradlew :shared:desktopTest                  # тесты ядра (JVM + настоящий SQLite)
./gradlew :composeApp:createDistributable      # UI + вшитый демон → composeApp/build/compose/binaries/main/app/yearbook-ui
./gradlew :composeApp:packageDistributionForCurrentOS   # установщик (MSI / DEB / RPM)
./gradlew :androidApp:assembleDebug            # APK → androidApp/build/outputs/apk/debug
./gradlew :relayServer:run                     # RELAY_PORT, RELAY_DATA, RELAY_RETENTION_DAYS
```

Запуск на ПК — `yearbook-ui(.exe)` из дистрибутива: он сам поднимает фоновый демон (лежит в `app/resources`),
демон прописывает себя в автозапуск и живёт в трее. Каталог данных: `%LOCALAPPDATA%\Yearbook` или `$XDG_DATA_HOME/yearbook`.
На Windows SQLite вкомпилирован в демон статически (амальгамация в `desktopDaemon/src/nativeInterop/sqlite`).

### Встроенные Client ID (чтобы пользователю оставалась кнопка «Войти»)

Spotify и MyAnimeList пускают только зарегистрированные приложения. Зарегистрируйте их один раз (шаги и Redirect URI
есть прямо в «Настройках») и впишите публичные Client ID в `local.properties` — они вшиваются в сборку:

```properties
yearbook.spotify.clientId=...
yearbook.mal.clientId=...
```

То же через переменные окружения `YEARBOOK_SPOTIFY_CLIENT_ID`, `YEARBOOK_MAL_CLIENT_ID`. Это не секреты (PKCE, без client secret).
Client ID, введённый в «Настройках», важнее встроенного.

## Настройка источников

| Источник | Что нужно |
|---|---|
| Steam | Профиль (кнопка «Найти в установленном Steam» или ссылка на профиль) и личный ключ Web API — кнопка «Получить ключ» |
| Spotify | Встроенный или свой Client ID, затем «Войти». Development Mode Spotify требует Premium |
| MyAnimeList | Встроенный или свой Client ID, затем «Войти» |
| IGDB / RAWG | Необязательно: жанры и обложки для игр вне Steam |
| Linux, окна и фокус | Одна из утилит: `hyprctl`, `swaymsg`, `wmctrl` + `xprop` (X11), расширение GNOME «Window Calls», `kdotool` (KDE Wayland). Для простоя на X11 — `xprintidle` |

Пользовательские эквиваленты для «Итогов»: файл `equivalents.json` в каталоге данных. Формат — как у встроенного в `DefaultFunFacts`, записи с тем же `id` заменяют встроенные.

## Синхронизация

- **LAN:** в настройках одного устройства «Показать ссылку», на другом вставить её и нажать «Сопрячь». Дальше устройства находят друг друга сами (UDP broadcast) и синхронизируются каждые 15 минут и по кнопке.
- **Интернет:** поднять `:relayServer` за обратным прокси с TLS, в настройках указать его адрес. Полученную ссылку `yearbook://relay?…` вставить на остальных устройствах. Сервер видит только шифротекст.
