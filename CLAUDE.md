# Yearbook — заметки для Claude

Персональный трекер активности: игры, музыка, аниме и манга, фильмы, привычки. Итоги года, друзья.
Kotlin Multiplatform + Compose Multiplatform. Подробно: [README.md](README.md), [ARCHITECTURE.md](ARCHITECTURE.md),
сервер: [docs/SERVER.md](docs/SERVER.md), план и статус: [docs/ROADMAP.md](docs/ROADMAP.md).

Пользователь пишет по-русски. UI, комментарии, KDoc и документация — на русском. Коммиты — на английском.

## Модули

- `:shared` — домен, SQLDelight-схема (`shared/src/commonMain/sqldelight`), синхронизация, коллекторы, аналитика
  (`analytics/Stats.kt`, `PeriodStats`), аккаунт (`account/Account.kt`), друзья (`social/Social.kt`). Граф зависимостей — `AppGraph.kt`.
- `:composeApp` — UI (общий для ПК и Android) + десктопная точка входа `desktopMain/.../ui/desktop/Main.kt`.
- `:androidApp` — Android-оболочка: WorkManager, таймер, виджеты.
- `:desktopDaemon` — Kotlin/Native (mingwX64, linuxX64): трей, сбор процессов, синхронизация, хранилище секретов,
  локальный HTTP API для UI (порт и токен в `daemon.lock`). UI без демона не может читать секреты (`DaemonVault`).
- `:relayServer` — Ktor CIO на JVM 21: аккаунты, E2E-синхронизация, друзья и профили (`Social.kt`), раздача ключей.

## Как устроен UI

- Разделы — `enum Destination` в `ui/App.kt`. Порядок и видимость разделов, нижняя панель телефона и плитки обзора — `ui/Layout.kt`
  (`LayoutItem`, хранится в настройках устройства `ui.*`; неизвестные и новые пункты `decode` переживает). Меню и аватар — `ui/Shell.kt`.
  Профиль (аккаунт, вход) — `ProfileScreen`: внизу слева, на телефоне вверху справа; в настройках его нет.
- Время без удвоения — `analytics/TimeSplit.kt` (`TimeState`: сумма состояний = реальное время;
  музыка выделяется только у игр, на графиках — штриховкой `CategoryColors.hatch`, у остальных занятий фоновая музыка не считается).
  Категории по отдельности (`totalsByCategory`) пересекаются, складывать их нельзя.
- Фильтр по жанру и источнику — `ActivityData.narrow(ActivityFilter)` (`analytics/Narrow.kt`), в интерфейсе `rememberNarrowed` и `ui/Filters.kt`.
  Страница жанра — `Entity.Genre`. Жанры артистов даёт `MusicGenreCollector` (MusicBrainz, Deezer), не Spotify.
- Крутки — `collector/hoyo/Gacha.kt`. Silver Palace там нет: ссылка на историю одноразовая (её тратит сама игра, подпись — секретом игры),
  а ответы на диск не попадают. Добавлять, только если найдётся способ без вмешательства в игру.
- Статус игры — `GameStatus`, лежит в `user_rating` с видом `GAME_STATUS`.
- Страницы сущностей (игра, артист, друг, поиск…) — `sealed interface Entity` в `ui/Navigation.kt`,
  маршрутизация в `ui/screens/EntityPages.kt` через `EntityScaffold`. Открыть: `vm.nav.open(Entity.X(...))`.
- Игры на ПК узнаёт `Presets` (имя exe; путь у игр с античитом Windows не отдаёт). Список «Приложения» — `InstalledAppsScanner`:
  у игры со своим лаунчером ищет в его папке саму игру (`findGame`), плюс запущенные программы с окном. Общий `launcher.exe` не отслеживается.
- Виджеты Android — `androidApp/.../widget`: вид каждого (`WidgetStyle`) лежит в его состоянии Glance, настройка — `WidgetConfigActivity`
  (долгое нажатие → «Настроить»), превью рисует сам виджет через `runComposition`. В одной колонке Glance не больше 10 элементов.
- Иконки — свои векторы в `ui/Icons.kt` (`AppIcons`), без material-icons.
- Общие элементы: `SectionCard`, `EmptyHint`, `StatusMessage`, `RankList` (charts), `Fmt` (часы, даты, падежи: `Fmt.plural`),
  `CategoryColors.of(...)`, `NumberStyle`.
- Состояние и действия — `AppViewModel` (`graph`, `platform`, `compute(PeriodChoice)`, `io { }`).
- Аниме и манга работают без входа в MAL: локальный список — аккаунт `Ids.malLocalAccount`, сведение после входа — `MalMerge`
  (`collector/mal/MalList.kt`). `graph.malList()` есть всегда, вход проверяет `graph.malConnected`.
- YouTube Music: что играет, даёт медиаплеер системы (`NativeHost.mediaSessions`: Windows — `smtc.def`, Linux — MPRIS, `mpris.def`; Android — `MediaListener`),
  запасной путь — заголовок окна; сводит их `BrowserPlayback`. Запись — `yt_watch`, какой это трек — `yt_match` (`YtMusicMatcher`, `TrackMatching.kt`:
  своя история → Deezer; сомнительное не склеивать, выбор вручную — `Entity.YtMatch`). Трек не из Spotify: `spotify_id = "deezer:<id>"`, в ссылки Spotify не подставлять (`realSpotifyId`).
  Прослушивания обоих сервисов — представление `music_play`; `spotify_play` напрямую читает только сборщик Spotify.
- Сеть: `Http.client()`, путь к хосту выбирает `ProxyRules` (системный прокси, запасной путь напрямую, свой сервер сначала напрямую).
  Окно — `SystemProxy`, Windows-демон — `WindowsProxy` (WinHTTP сама прокси Windows не берёт). Клиентов мимо `Http.client()` для интернета не создавать.
- Об изменении данных экраны узнают по `change_log`: сигнал даёт `SqlDelightPort.transaction` (свой процесс) и
  `CrossProcessChangeWatcher` (демон → окно на ПК).
  Наблюдатель раз в секунду читает отметки в `local_state`; `PRAGMA data_version` не годится: JDBC открывает соединение на каждый запрос.
  Экраны со своими запросами перечитывают их по `vm.dataVersion`.
- Автосинхронизация — `SyncCoordinator.autoSync`: демон раз в 5 минут и при открытии окна (`POST /sync/auto`); Android — при открытии,
  раз в 5 минут на экране (не в энергосбережении), после выхода при неотправленном (`SyncWorker`) и раз в час в фоне (`CollectWorker`).
- Регулярки в общем коде: экранировать и закрывающую `\}` — на JVM одиночная `}` проходит, а на Android приложение падает (`AndroidRegexTest`).
- Журнал работы — `log/Log.kt`: `<данные>/logs/<процесс>.log` (`ui`, `daemon`, `android`), 2 МБ и 3 старых файла, запись в фоне,
  падение — `Log.fatal`. Значения параметров адресов и токены вычищает `Log.clean`; секреты и имена ключей хранилища не писать.
  Подробный режим (запросы, сборы) — настройка `log.verbose`, демон перечитывает её сам. Просмотр и отправка — `LogCard` в настройках.
- «Нужно войти заново»: `AuthRequiredException` в коллекторе → `AuthAlerts` → уведомление (трей, Android) и плашка `AuthProblemBanner`.
- Обновление приложения: `AppUpdates` (shared) читает последний релиз GitHub, `UpdateModel`/`UpdateCard` — интерфейс, `Updater` (ПК) качает файл,
  сверяет SHA-256 и запускает `update.ps1`/`update.sh` (desktopMain/resources): замена файлов, откат при ошибке, запуск новой версии.
  Имена файлов релиза (`-windows-x64-portable.zip`, `-windows-x64.msi`, `-linux-x64.*`, `-android.apk`) менять нельзя: по ним ищут установленные версии.
  Версия сборки — `BuiltInKeys.appVersion` из `-Pyearbook.versionName`; без параметра обновления не предлагаются, поэтому `installDesktop` запускать с ним.
  Проверка: `YEARBOOK_DATA_DIR` + `YEARBOOK_UPDATE_URL` (JSON в формате GitHub).
- «Сейчас» у друзей: `NowPublisher` (`social/Now.kt`) шлёт состояние из демона, сервер держит его в памяти 3 минуты (`relay/Now.kt`, `/v1/now`).
  Выключено по умолчанию. Состав менять вместе с текстом `NowSwitches` (`FriendsNow.kt`) и docs/SERVER.md.
- Настройки устройства — `graph.settings[key]` (таблица `local_state`, ключи `setting:*`). Секреты — только в `CredentialVault`.
  Новый ключ или вход добавлять в `ConnectionSync.GROUPS`, чтобы он переносился на другие устройства; удалять — через `vm.disconnect`/`saveSecret(key, null)`.

## Сборка и проверки (Windows, PowerShell или Git Bash)

```bash
./gradlew :shared:desktopTest                      # ядро: JVM + настоящий SQLite
./gradlew :shared:mingwX64Test                     # те же тесты нативно; живой прокси: YEARBOOK_PROXY_TEST=1
./gradlew :relayServer:test                        # API сервера (ktor testApplication)
./gradlew :composeApp:compileKotlinDesktop         # быстрая проверка UI
./gradlew :androidApp:assembleDebug
./gradlew :composeApp:createDistributable          # → composeApp/build/compose/out/main/app/yearbook-ui
./gradlew :composeApp:installDesktop               # ставит в %LOCALAPPDATA%\Programs\Yearbook (закрывает демон)
```

- **Прокси.** В окружении `HTTPS_PROXY=http://127.0.0.1:10809`, а JVM Gradle его сам не берёт: скачивание зависимостей
  виснет по таймауту. Добавляйте `-Dhttps.proxyHost=127.0.0.1 -Dhttps.proxyPort=10809 "-Dhttp.nonProxyHosts=localhost|127.0.0.1"`.
- Системная Java — 17. Серверу нужна 21: `~/.gradle/jdks/jetbrains_s_r_o_-21-amd64-windows.2/bin/java.exe`.
  Запуск без скриптов: `java -cp "relayServer/build/install/relayServer/lib/*" app.yearbook.relay.RelayServerKt`
  (`RELAY_PORT`, `RELAY_DATA`). `relayServer.bat` с JAVA_HOME из Git Bash не работает.
- Сквозной тест клиента против живого сервера:
  `YEARBOOK_E2E_SERVER=http://127.0.0.1:8091 ./gradlew :shared:desktopTest --tests '*SocialClientTest*'`.
- Docker: `docker build -f relayServer/Dockerfile .` (из корня). `deploy/`: compose (готовый образ из GHCR, Caddy в профиле `tls`),
  `setup.sh`/`setup.bat` (первичная настройка, общие ключи, автообновление), `update.sh`/`update.bat`.
  Docker Desktop обычно выключен. Пути внутри контейнера в Git Bash: `MSYS_NO_PATHCONV=1`.
- Комплект для сервера друга (Linux): `python tools/make_server_kit.py` → `build/yearbook-server-<дата>.tar.gz` с `.env` и ключами
  из `local.properties` (не коммитить). Шаблон — `deploy/kit/`, установку и автообновление проверяет CI (задача `server`).
- Демо друзей — в ветке `demo` (`tools/demo.ps1`, `DemoSeed`), в `main` его нет.
- Демон на Windows: значок, манифест (UTF-8 для путей с русскими буквами) и VERSIONINFO вшиваются задачей `compileWinResources` (windres из тулчейна Kotlin/Native).
- CI: `.github/workflows/build.yml` — Android APK, Windows MSI и zip, Linux deb/rpm/tar.gz, сервер (тесты, образ).
  Push в main с изменениями сервера → образ `ghcr.io/funnyhell/yearbook-server:latest`, серверы друзей подтягивают его сами.
  Push в main с изменениями клиента (`shared`, `composeApp`, `androidApp`, `desktopDaemon`, сборка) сам выпускает релиз:
  последний тег + 1 к Z (задача `version`, тег ставит задача `release`). Только сервер или документы — без релиза; пропустить —
  `[skip release]` в сообщении последнего коммита. Свой номер (новый X/Y, микропатч `vX.Y.Z.N`) — тегом вручную.
  Номера для Android и MSI выводятся из версии, N, Z и Y до 99. Поэтому слияние `dev` → `main` = релиз пользователям: только по просьбе.

## Правила

- **Не трогать рабочую установку пользователя.** Установленное приложение живёт в `%LOCALAPPDATA%\Programs\Yearbook`,
  данные — в `%LOCALAPPDATA%\Yearbook`, демон в трее работает постоянно. Не останавливать и не перезапускать его без
  явной просьбы. `installDesktop` закрывает демон — только когда попросили.
- **Проверка сборки и демо — в отдельной копии:** `YEARBOOK_DATA_DIR=<папка>`. UI и демон тогда берут данные оттуда,
  демон не трогает автозапуск в реестре, не открывает порт синхронизации и не объявляет себя в сети.
  Копию базы снимать через SQLite backup (только чтение), папку `vault` не копировать.
- **Репозиторий публичный** (github.com/FunnyHell/geek_multitracker). Не коммитить `local.properties`, `keystore/`,
  `deploy/.env` и ключи. Не выводить значения секретов в лог (пароль подписи лежит в `local.properties`).
  Секреты CI: `YEARBOOK_KEYSTORE_BASE64`, `YEARBOOK_SIGNING_PASSWORD`, `YEARBOOK_SPOTIFY_CLIENT_ID`, `YEARBOOK_MAL_CLIENT_ID`.
- Встроенные Client ID попадают в сборку через `generateBuiltInKeys` (из `local.properties` или переменных окружения).
- Новая работа — в ветке `dev`, в `main` она попадает после обкатки. Слияние и push — только когда пользователь попросил.
- Новые поля профиля для друзей — `ProfilePeriod` в `shared/.../social/Social.kt`. Старые клиенты должны читать новые
  профили: у новых полей нужны значения по умолчанию, JSON парсится мягко. Что уходит друзьям, перечислено в тексте
  переключателя «Делиться» (`FriendsScreen.kt`) и в docs/SERVER.md. При изменении состава обновлять оба места.
