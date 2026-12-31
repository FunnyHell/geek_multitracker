# Yearbook

Персональный трекер цифровой жизни: игры, музыка, аниме и манга, фильмы и сериалы, привычки.
Считает время, показывает статистику и собирает «Итоги года» в духе Spotify Wrapped. Есть друзья:
у них можно открыть профиль и сравнить итоги. Работает на Windows, Linux и Android. Данные хранятся у вас (local-first),
а синхронизация между устройствами идёт через свой сервер со сквозным шифрованием.

> **English.** Yearbook is a personal activity tracker (games, music, anime & manga, movies, habits) with yearly recaps
> and friends, for Windows, Linux and Android, with an optional self-hosted end-to-end encrypted sync server.
> The app interface is Russian only for now. **All of the code was written by an AI (Claude Code)**; see below.

## Код написан ИИ

Весь код в этом репозитории — клиент, демон, сервер, тесты, скрипты сборки и CI — написан
[Claude Code](https://claude.com/claude-code). Вручную автор не писал ни строчки кода. От автора — идея,
постановка задач (промпты), решения по устройству и интерфейсу, ручное тестирование на своих устройствах и ревью
результата. Документация тоже написана ИИ по ходу работы.

Проект — эксперимент: сколько настоящего, многоплатформенного приложения можно построить так и как его потом поддерживать.
Код стоит читать с этим в голове.

## Что умеет

| Раздел | Откуда данные |
|---|---|
| Игры | Steam (время, достижения), игры вне Steam и эмуляторы по запущенным процессам, Android по статистике использования; обложки и жанры из Steam, IGDB, RAWG |
| Крутки | Genshin Impact, Honkai: Star Rail, Zenless Zone Zero, Wuthering Waves: история из кэша игры |
| Музыка | Spotify (в том числе импорт всей истории из выгрузки), YouTube Music через медиаплеер системы; жанры из MusicBrainz и Deezer, тексты из LRCLIB |
| Аниме и манга | MyAnimeList или локальный список без входа |
| Фильмы и сериалы | каталог TMDB, свой список |
| Привычки | ручной учёт, таймер, серии |

Ещё: время без удвоения (игра под музыку не считается дважды), страницы игр, исполнителей, жанров, общий поиск,
«Итоги года», факты и сравнения, виджеты Android, друзья с профилями по согласию и «Сейчас играет».

## Скачать

Готовые сборки — в [Releases](https://github.com/FunnyHell/geek_multitracker/releases): Windows (MSI и переносной zip),
Linux (deb, rpm, tar.gz), Android (APK). Приложение само предлагает обновиться, когда выходит новая версия.

Без сервера всё работает на одном устройстве. Сервер нужен для синхронизации между своими устройствами и для друзей.
**Готового общего сервера нет:** каждый поднимает свой (см. ниже), адрес вводится в приложении при входе.

## Поднять всё у себя

Всё, что нужно, есть в репозитории: сервер, сборка клиентов, CI. Порядок такой.

### 1. Ключи сервисов (по желанию)

Без них приложение работает, но часть источников будет недоступна. Все ключи бесплатные.

| Ключ | Где взять | Зачем |
|---|---|---|
| Spotify Client ID | [developer.spotify.com/dashboard](https://developer.spotify.com/dashboard), Redirect URI `http://127.0.0.1:43123/callback/spotify` | вход в Spotify. В режиме разработчика пускает только добавленных в User Management (до 25 человек) |
| MyAnimeList Client ID | [myanimelist.net/apiconfig](https://myanimelist.net/apiconfig), тип *other*, Redirect URI `http://127.0.0.1:43123/callback/mal` | вход в MAL (без него работает локальный список) |
| TMDB API Key | [themoviedb.org/settings/api](https://www.themoviedb.org/settings/api) | фильмы и сериалы |
| RAWG API Key | [rawg.io/apidocs](https://rawg.io/apidocs) | обложки и жанры игр вне Steam |
| Steam Web API Key | у каждого пользователя свой, кнопка «Получить ключ» в приложении | статистика Steam |

Client ID Spotify и MAL — не секреты (вход по PKCE, без client secret). Их можно вшить в сборку или раздавать с сервера.

### 2. Сервер

Нужен VPS или домашний ПК с Docker, для TLS — домен или белый IP. Коротко:

```bash
git clone https://github.com/FunnyHell/geek_multitracker && cd geek_multitracker/deploy
./setup.sh          # Linux; на Windows — setup.bat
```

Скрипт спросит домен, режим регистрации и общие ключи (TMDB, RAWG, Client ID), запишет `.env` и поднимет контейнеры:
сервер и Caddy с сертификатом Let's Encrypt. Сервер хранит только зашифрованные данные; пароль на него не уходит.

По умолчанию `deploy/docker-compose.yml` берёт готовый образ `ghcr.io/funnyhell/yearbook-server` и обновляет его сам.
Если не хотите зависеть от чужих сборок, собирайте образ из своей копии:

```bash
docker compose -f docker-compose.yml -f docker-compose.build.yml up -d --build
```

или задайте в `.env` свой `YEARBOOK_IMAGE`. Когда все ваши друзья заведут аккаунты, закройте регистрацию:
`RELAY_REGISTRATION=closed`. Подробно, в том числе без Docker и под systemd: [docs/SERVER.md](docs/SERVER.md).

### 3. Клиенты

Требования: JDK 17+ (для сервера Gradle сам скачает JDK 21), Android SDK с platform `android-37.1`
(путь — `sdk.dir=...` в `local.properties`). Для Linux-демона нужны заголовки libdbus (`libdbus-1-dev` / `dbus-devel`).
Тулчейн Kotlin/Native Gradle скачивает сам.

Ключи для сборки кладутся в `local.properties` (файл в `.gitignore`) или в переменные окружения:

```properties
yearbook.spotify.clientId=...     # YEARBOOK_SPOTIFY_CLIENT_ID
yearbook.mal.clientId=...         # YEARBOOK_MAL_CLIENT_ID
yearbook.tmdb.apiKey=...          # YEARBOOK_TMDB_API_KEY, необязательно: сервер раздаёт его сам
yearbook.rawg.apiKey=...          # YEARBOOK_RAWG_API_KEY, то же
```

```bash
./gradlew :shared:desktopTest                           # тесты ядра (JVM + настоящий SQLite)
./gradlew :composeApp:createDistributable               # ПК: UI + вшитый демон
./gradlew :composeApp:packageDistributionForCurrentOS   # установщик (MSI / DEB / RPM)
./gradlew :androidApp:assembleDebug                     # APK → androidApp/build/outputs/apk/debug
./gradlew :relayServer:run                              # сервер локально: RELAY_PORT, RELAY_DATA
```

Чтобы приложение предлагало обновления, собирайте с номером версии: `-Pyearbook.versionName=1.2.3`.
Обновления ищутся в релизах этого репозитория (`AppUpdates`); в своём форке поменяйте адрес там.

Запуск на ПК — `yearbook-ui(.exe)`: он поднимает фоновый демон, демон прописывается в автозапуск и живёт в трее.
Данные — в `%LOCALAPPDATA%\Yearbook` или `$XDG_DATA_HOME/yearbook`. Отдельная копия для проверок: переменная `YEARBOOK_DATA_DIR`.

### 4. CI и релизы в своём форке

`.github/workflows/build.yml` собирает всё на push в `main` и на pull request. Push в `main` с изменениями клиента
выпускает релиз сам: последний тег `vX.Y.Z` + 1 к Z (пропустить — `[skip release]` в сообщении коммита);
свою версию задаёт тег `vX.Y.Z`, поставленный вручную. Для этого в репозитории должен быть хотя бы один тег `vX.Y.Z`.
Секреты репозитория: `YEARBOOK_KEYSTORE_BASE64` и `YEARBOOK_SIGNING_PASSWORD` (подпись APK; без них
релизный APK останется без вашей подписи), `YEARBOOK_SPOTIFY_CLIENT_ID`, `YEARBOOK_MAL_CLIENT_ID`.

## Как подключить источники

| Источник | Что нужно |
|---|---|
| Steam | профиль (кнопка «Найти в установленном Steam» или ссылка) и личный ключ Web API |
| Spotify | Client ID (встроенный, с сервера или свой), затем «Войти». Прошлую историю — выгрузкой со spotify.com/account/privacy: «Настройки» → «История Spotify за прошлое» |
| MyAnimeList | Client ID, затем «Войти» |
| YouTube Music | на ПК — само, через медиаплеер системы; на Android — доступ к уведомлениям; прошлое — Google Takeout |
| Linux, окна и фокус | одна из утилит: `hyprctl`, `swaymsg`, `wmctrl` + `xprop` (X11), расширение GNOME «Window Calls», `kdotool` (KDE Wayland). Простой на X11 — `xprintidle` |

Свои эквиваленты для «Итогов» — файл `equivalents.json` в каталоге данных (формат — как у `DefaultFunFacts`, записи с тем же `id` заменяют встроенные).

## Устройство

| Модуль | Что внутри | Платформы |
|---|---|---|
| `:shared` | домен, схема SQLDelight, синхронизация, сборщики, аналитика | Android, JVM, mingwX64, linuxX64 |
| `:composeApp` | интерфейс на Compose Multiplatform | Android, JVM (ПК) |
| `:androidApp` | Android: таймер, WorkManager, UsageStats, виджеты | Android 11+ |
| `:desktopDaemon` | фоновый сервис на Kotlin/Native: трей, процессы, синхронизация, хранилище секретов, локальный API | Windows x64, Linux x64 |
| `:relayServer` | сервер: аккаунты, E2E-синхронизация, друзья, раздача ключей | JVM 21 |

Подробно: [ARCHITECTURE.md](ARCHITECTURE.md), сервер — [docs/SERVER.md](docs/SERVER.md), план — [docs/ROADMAP.md](docs/ROADMAP.md).

## Приватность

- Всё собранное лежит в локальной базе SQLite. На сервер уходит только шифротекст: ключ синхронизации выводится из пароля,
  сервер его не знает.
- Друзья видят только профиль, который вы сами опубликовали (переключатель «Делиться»), и «Сейчас играет», если вы его включили.
- Токены и ключи хранит демон в зашифрованном виде (на Windows — DPAPI), в журнал работы они не пишутся.
- Приложение никуда не отправляет данные, кроме вашего сервера и API самих сервисов (Steam, Spotify, MAL, TMDB и других).

## Лицензия

[GPL-3.0](LICENSE). Пользоваться, изменять и распространять можно свободно, но изменённые версии, которые вы распространяете,
тоже должны выходить под GPL-3.0 с открытым кодом.
