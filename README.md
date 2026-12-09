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

Требования: JDK 21, Android SDK (compileSdk 37.1). Для Linux-демона нужны заголовки libdbus (`libdbus-1-dev` / `dbus-devel`).

```bash
./gradlew :shared:allTests                     # тесты ядра
./gradlew :composeApp:run                      # десктопный UI (JVM)
./gradlew :composeApp:packageDistributionForCurrentOS
./gradlew :desktopDaemon:linkReleaseExecutableLinuxX64   # или ...MingwX64 на Windows
./gradlew :androidApp:assembleDebug
./gradlew :relayServer:run                     # RELAY_PORT, RELAY_DATA, RELAY_RETENTION_DAYS
```

Демон и UI ищут друг друга через каталог данных: `%LOCALAPPDATA%\Yearbook` или `$XDG_DATA_HOME/yearbook`. Исполняемый файл демона кладётся рядом с лаунчером UI (`yearbook-ui`). Можно и явно указать путь свойством `-Dyearbook.daemon=…`.

## Настройка источников

| Источник | Что нужно |
|---|---|
| Steam | SteamID64 и ключ Web API (steamcommunity.com/dev/apikey). Для точных сессий в приватности профиля открыть «Игровую информацию» |
| Spotify | Приложение на developer.spotify.com (Development Mode требует Premium). Redirect URI: `http://127.0.0.1:43123/callback/spotify` и `yearbook://oauth/spotify` |
| MyAnimeList | Client ID на myanimelist.net/apiconfig. Redirect URI: `http://127.0.0.1:43123/callback/mal` и `yearbook://oauth/mal` |
| IGDB / RAWG | Необязательно: жанры и обложки для игр вне Steam |
| Linux, окна и фокус | Одна из утилит: `hyprctl`, `swaymsg`, `wmctrl` + `xprop` (X11), расширение GNOME «Window Calls», `kdotool` (KDE Wayland). Для простоя на X11 — `xprintidle` |

Пользовательские эквиваленты для «Итогов»: файл `equivalents.json` в каталоге данных. Формат — как у встроенного в `DefaultFunFacts`, записи с тем же `id` заменяют встроенные.

## Синхронизация

- **LAN:** в настройках одного устройства «Показать ссылку», на другом вставить её и нажать «Сопрячь». Дальше устройства находят друг друга сами (UDP broadcast) и синхронизируются каждые 15 минут и по кнопке.
- **Интернет:** поднять `:relayServer` за обратным прокси с TLS, в настройках указать его адрес. Полученную ссылку `yearbook://relay?…` вставить на остальных устройствах. Сервер видит только шифротекст.
