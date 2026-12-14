# Yearbook — архитектура

Рабочее название: **Yearbook**, пакет `app.yearbook`. Это персональный мульти-трекер цифровой активности, медиа и привычек с годовыми итогами. Работает на Windows, Linux и Android (телефон и планшет).

## 1. Цели и ограничения

| Требование | Как обеспечивается |
|---|---|
| Без Electron/Tauri/WebView/JS | Kotlin Multiplatform + Compose Multiplatform; на Android — нативный Jetpack Compose |
| Минимум RAM/CPU в фоне | Фоновый коллектор на десктопе — **отдельный процесс на Kotlin/Native** (без JVM и без Compose). UI-процесс запускается только по требованию |
| Local-first | Каждое устройство хранит полную БД SQLite (WAL) и работает автономно |
| Синхронизация без конфликтов | Append-only журнал изменений + векторы версий + HLC (LWW) + **детерминированные id** для облачных данных |
| Расширяемость источников | Интерфейс `ActivityCollector` и единый конвейер загрузки (ingest pipeline) |
| Адаптивный UI | `WindowSizeClass` → NavigationSuite (Bar / Rail / Drawer) + List-Detail |

### Честная оговорка про «чистый натив» на десктопе

Compose Multiplatform на Windows и Linux работает **только на JVM** (Skia через Skiko, рендер на GPU). Нативного бинаря Compose для десктопа нет. Поэтому архитектура разделяет десктоп на два процесса:

- **`yearbook-daemon`** — Kotlin/Native (`mingwX64`, `linuxX64`). Трей, опрос процессов, коллекторы API, сервер синхронизации. Целевой RSS ≤ 25 МБ, в среднем < 0,1 % CPU.
- **`yearbook-ui`** — JVM + Compose Desktop. Запускается из трея и **полностью завершается** при закрытии окна. Так память возвращается ОС, а закрытое окно в живой JVM её не освобождает. Ожидаемо 150–250 МБ, пока окно открыто. Тюнинг: `-XX:+UseSerialGC`, `-XX:MaxRAMPercentage`, AppCDS для быстрого старта.

Запасной вариант на случай, если на этапе 3 Kotlin/Native упрётся в библиотеки: демон на JVM (jlink-рантайм, SerialGC, около 40–60 МБ). Код коллекторов лежит в `commonMain`, поэтому меняется только точка входа.

## 2. Gradle-модули

```
yearbook/
├── gradle/libs.versions.toml
├── shared/                       # :shared — домен, БД, коллекторы API, аналитика, синхронизация
├── composeApp/                   # :composeApp — весь UI (Android + Desktop JVM)
├── androidApp/                   # :androidApp — Android-приложение: манифест, сервисы, WorkManager
├── desktopDaemon/                # :desktopDaemon — Kotlin/Native: трей, процессы, окна, хост коллекторов
└── relayServer/                  # :relayServer — опциональный self-hosted relay (JVM, Ktor Server)
```

| Модуль | Таргеты | Зависит от | Ключевые библиотеки |
|---|---|---|---|
| `:shared` | `androidTarget`, `jvm("desktop")`, `mingwX64`, `linuxX64` | — | SQLDelight 2 (android/sqlite/native драйверы), Ktor Client (OkHttp / WinHttp / Curl), kotlinx.serialization, kotlinx.datetime, kotlinx.coroutines, Okio |
| `:composeApp` | `androidTarget` (library), `jvm("desktop")` | `:shared` | Compose Multiplatform, material3, material3-adaptive (+ navigation-suite), Navigation Compose, lifecycle-viewmodel |
| `:androidApp` | Android application | `:composeApp`, `:shared` | WorkManager, core-ktx |
| `:desktopDaemon` | `mingwX64`, `linuxX64` (executable) | `:shared` | cinterop: Win32 (`windows.h`, `tlhelp32.h`, `shellapi.h`), Linux (`xcb`, `libdbus-1`); Ktor Server CIO |
| `:relayServer` | `jvm` | `:shared` (только `sync.protocol`) | Ktor Server |

`:androidApp` отделён от KMP-модуля `:composeApp`, как требует AGP 9: KMP-модуль подключается плагином `com.android.kotlin.multiplatform.library`.

DI делается вручную, через composition root (`AppGraph`) на каждой платформе: без рефлексии, одинаково для JVM и Native, без затрат на старте.

### Пакеты `:shared`

```
app.yearbook
├── core            # Uuid7/Uuid5, Hlc, Clock, DeviceIdentity, Result-типы
├── db              # сгенерированный SQLDelight + адаптеры колонок + DriverFactory (expect/actual)
├── domain          # enum'ы и модели: SessionKind, SessionSource, Provider, GamePlatform…
├── repo            # репозитории; ВСЕ записи идут через SyncWriter
├── collector
│   ├── api         # ActivityCollector, CollectorHost, CollectorEvent, Schedule, LeaseManager
│   ├── steam       # Steam Web API + Store API
│   ├── spotify     # OAuth PKCE, currently-playing, recently-played, обогащение артистов
│   ├── mal         # OAuth PKCE, animelist / mangalist
│   ├── process     # ОБЩАЯ логика распознавания: правила, пресеты эмуляторов, сессионизатор
│   └── metadata    # IGDB / RAWG / Steam Store, кэш
├── ingest          # конвейер: normalize → resolve identity → persist
├── sync
│   ├── protocol    # DTO, версии, батчи (общие с relayServer)
│   ├── engine      # обмен векторами, применение батчей, компактизация
│   └── transport   # Ktor client/server, mDNS/UDP-обнаружение, relay
├── analytics       # агрегаты, объединение интервалов, корреляции, Wrapped
└── funfacts        # движок «эквивалентов» по JSON-конфигу
```

## 3. Процессы и рантайм по платформам

### Desktop (Windows / Linux)

```mermaid
flowchart LR
    subgraph Daemon["yearbook-daemon (Kotlin/Native)"]
        Tray[Tray + меню]
        PW[ProcessWatcher\nпроцессы / окно / idle]
        CH[CollectorHost\nSteam · Spotify · MAL]
        SS[Sync server\nKtor CIO + discovery]
    end
    subgraph UI["yearbook-ui (JVM, по требованию)"]
        CMP[Compose Desktop]
    end
    DB[(SQLite WAL\nyearbook.db)]
    PW --> DB
    CH --> DB
    SS <--> DB
    CMP <--> DB
    Tray -- "запуск процесса" --> UI
    UI -- "команды: sync now, reload rules\n(loopback + токен)" --> Daemon
```

- **Одна БД, два процесса.** SQLite в режиме WAL допускает параллельных читателей и одного писателя. Каждая запись идёт в транзакции `BEGIN IMMEDIATE` с `busy_timeout = 5000`, поэтому счётчик `origin_seq` безопасен и при двух процессах-писателях.
- **Живое обновление UI без IPC.** UI раз в секунду читает отметки журнала в `local_state` (`next_seq`, `last_hlc`, курсоры сервера). Если они изменились, коммитил другой процесс, и UI инвалидирует Flow-запросы SQLDelight. Это дёшево и не требует сокетов.
- **IPC — только команды.** Демон слушает `127.0.0.1:<случайный порт>` (Ktor CIO), порт и токен лежат в `daemon.lock` (права 0600). Через этот API UI запрашивает вход OAuth, синхронизацию, сопряжение и **секреты**: хранилище ключей есть только у демона. Lock-файл одновременно гарантирует единственный экземпляр, `ui.pid` — единственное окно.
- **Трей.** Windows: `Shell_NotifyIconW` + скрытое окно сообщений, контекстное меню (открыть, синхронизировать, пауза, стоп таймеров, выход). Linux: StatusNotifierItem через libdbus (KDE, XFCE, Cinnamon, waybar; в GNOME — с расширением AppIndicator). Левый клик — окно, средний — пауза; меню dbusmenu не реализовано, остальные действия — в окне.
- **Автозапуск.** Windows: `HKCU\Software\Microsoft\Windows\CurrentVersion\Run`. Linux: `~/.config/autostart/yearbook.desktop` (XDG).
- **Каталог данных.** `%LOCALAPPDATA%\Yearbook` или `$XDG_DATA_HOME/yearbook`.

### Android

Один процесс приложения, без постоянного фонового сервиса:

| Задача | Механизм |
|---|---|
| Steam, MAL | `PeriodicWorkRequest` раз в 1–3 ч (только если этот телефон держит lease или ПК не в сети) |
| Spotify | `recently-played` раз в 30–60 мин. API отдаёт последние 50 треков (≈ 2,5 ч музыки), поэтому окно с запасом |
| Мобильные игры и читалки | `UsageStatsManager.queryEvents` (ACTIVITY_RESUMED / PAUSED) по белому списку раз в 1 ч. Система хранит события несколько дней, так что пропусков не будет. Нужно спецразрешение `PACKAGE_USAGE_STATS` |
| Таймер привычки | Состояние — строка `activity_session` с `ended_at IS NULL`, поэтому таймер нельзя «сбросить». Показ — `ForegroundService` (тип `specialUse`) с уведомлением-хронометром (`setUsesChronometer`) и кнопками «Пауза/Стоп». Сервис только отображает и сам ничего не считает |
| Синхронизация | При открытии приложения, раз в 5 минут на экране (кроме энергосбережения), после выхода при неотправленных изменениях + ежечасный Worker; сервер синхронизации поднимается только при открытом приложении или во время Worker'а |

## 4. Коллекторы

### Контракт

```kotlin
interface ActivityCollector {
    val id: CollectorId                       // "steam", "spotify", "mal", "process", "android-usage"
    val kind: CollectorKind                   // CLOUD_POLL — нужен lease; LOCAL_OBSERVE — только это устройство
    fun leaseScopes(): List<String>           // "steam:<steamid>" …; пусто для LOCAL_OBSERVE
    fun schedule(state: HostState): Schedule  // адаптивный интервал: в игре / в фоне / на батарее
    suspend fun collect(ctx: CollectContext): CollectResult
}

sealed interface CollectorEvent {
    data class SessionStarted(...)  : CollectorEvent
    data class SessionHeartbeat(...): CollectorEvent
    data class SessionEnded(...)    : CollectorEvent
    data class Observation(...)     : CollectorEvent   // снимок Steam, наблюдение MAL, прослушивание Spotify
    data class CatalogUpsert(...)   : CollectorEvent   // игра, трек, артист, тайтл
}
```

`CollectorHost` (свой для каждой платформы) запускает коллекторы по расписанию, берёт или продлевает lease для `CLOUD_POLL`, передаёт события в `IngestPipeline`, считает backoff на ошибки и уважает `Retry-After`/429.

```mermaid
flowchart LR
    C[Collectors] --> N[Normalize] --> R[Resolve identity\nигра / трек / тайтл] --> P[Persist\nSyncWriter: строка + change_log] --> DB[(SQLite)]
    R --> M[Metadata enrich\nIGDB · RAWG · Store · artist genres]
```

### 4.1 Процессы и игры вне Steam (десктоп)

- **Windows.** `CreateToolhelp32Snapshot` (список процессов) + `QueryFullProcessImageNameW` (путь) + `GetForegroundWindow` / `GetWindowThreadProcessId` / `GetWindowTextW` (активное окно) + `GetLastInputInfo` (простой). Смена фокуса ловится событием через `SetWinEventHook(EVENT_SYSTEM_FOREGROUND)` в том же цикле сообщений, что и трей. Список процессов опрашивается раз в 10 с, а в игре — раз в 30 с.
- **Linux.** Процессы читаются из `/proc/<pid>/{exe,cmdline,comm}`, включая Wine/Proton: имя `.exe` и Windows-путь берутся из `cmdline`. Окна и фокус — через штатные утилиты окружения, один вызов за опрос: Hyprland (`hyprctl clients -j`), Sway (`swaymsg -t get_tree`), X11 и XWayland (`wmctrl -lp` + `xprop`), GNOME Wayland (расширение «Window Calls» через `gdbus`), KDE Wayland (`kdotool`). Простой: `xprintidle` (X11) или Mutter IdleMonitor (GNOME). Это сознательный отказ от cinterop с xcb: одна и та же схема покрывает X11 и все Wayland-композиторы без хрупкой линковки с системными библиотеками. Без подходящей утилиты работает режим «только процесс»: время запуска учитывается, фокус нет.
- **Распознавание.** Порядок: пользовательские правила `game_rule` по `priority` → встроенные пресеты (`resources/presets/games.json`: HoYoverse, Kuro, эмуляторы PCSX2 / RPCS3 / DuckStation / Ryujinx / yuzu-форки) → Steam-игры по пути `steamapps/common/<dir>` + `appmanifest_*.acf` → неизвестные процессы игнорируются. У эмуляторов название берётся из группы `title_regex` по заголовку окна. Платформа (PS2, PS3, Switch…) идёт из правила, при смене заголовка (сменилась игра) сессия разрезается.
- **Метрики сессии.** `started_at` / `ended_at` — процесс жив. `active_ms` — окно в фокусе и пользователь не в простое (порог 5 мин). Итоги показывают оба числа, по умолчанию «активное».
- **Надёжность.** Пульс пишется в `session_heartbeat` (local-only, без раздувания change_log). После падения или перезагрузки демон закрывает свои открытые сессии по `last_seen_at`.

### 4.2 Steam

- `GetOwnedGames` → снимок `playtime_forever` раз в день и при выходе из игры. Храним **абсолютные** значения, дельты считаем через `LAG()`.
- `GetPlayerSummaries` → поле `gameid` раз в 60 с, пока lease у устройства. Появление `gameid` открывает сессию `source = STEAM_PRESENCE`, исчезновение закрывает. Работает, только если «игровая информация» в профиле публичная — UI проверит и подскажет.
- `GetRecentlyPlayedGames` → быстрое обнаружение новых игр.
- Store API (`appdetails`) → жанры, теги, обложки; кэш в `metadata_cache`.
- Ключ Web API вводит пользователь. Хранится в `credential` (шифрование средствами ОС).

### 4.3 Spotify

- OAuth2 PKCE, scopes `user-read-recently-played user-read-currently-playing user-read-playback-state`.
- **Ограничения Development Mode (с февраля 2026):** нужен Spotify Premium, один Client ID на разработчика, до 5 пользователей. Пакетный `GET /artists?ids=` удалён — жанры артистов берём по одному через `GET /artists/{id}` (кэш, лимит запросов в минуту, `genres_fetched_at`). Сейчас Spotify отдаёт их пустыми, поэтому жанры добирает `MusicGenreCollector` из MusicBrainz и Deezer. У артистов и треков больше нет `popularity` и `followers`. `currently-playing` и `recently-played` по-прежнему доступны.
- **Десктоп.** Детектор окна Spotify: при воспроизведении заголовок — «Артист – Трек», на паузе — просто «Spotify». API дёргается только при смене заголовка. Это даёт мгновенное начало и паузу при почти нулевом расходе квоты, и пишутся provisional-прослушивания.
- **Источник истины — `recently-played`.** id = `UUIDv5(play:<account>:<played_at>)`. Provisional-строки сопоставляются по треку и окну времени, после чего гасятся.

### 4.4 MyAnimeList

- OAuth2 PKCE (MAL поддерживает только метод `plain`, это учитывается в `OAuthPkce`).
- `/users/@me/animelist` и `/users/@me/mangalist` с `fields=list_status,genres,num_episodes,num_chapters,num_volumes,average_episode_duration`, с пагинацией. Инкрементально: сравниваем `list_status.updated_at` с сохранённым.
- **Вход в MAL не обязателен.** Без него список ведётся под `Ids.malLocalAccount` (`MalListService`, каталог — по Client ID). После входа
  `MalMerge` сам сводит совпавшие тайтлы и те, что в MAL с тех пор не менялись; остальное ждёт выбора на экране `MalMergeScreen`, без
  которого в MAL ничего не пишется. Истории двух списков статистика сводит в одну ленту (`AnalyticsRepository.mixedMal`), серии не задваиваются.
- Каждое изменение записывается как **наблюдение** `mal_progress_observation` с абсолютными значениями. Дневные дельты (серии, главы, тома) считаются в запросе. Оценка времени просмотра: Δсерий × `average_episode_sec`.

### 4.5 Ручной трекер

- `habit` (категория, единица: TIME / COUNT / PAGES), сессии `kind = HABIT` с `source = TIMER | MANUAL`, теги, заметки, `quantity` для количественных привычек.
- Таймер, запущенный на телефоне, после синхронизации виден на ПК и останавливается откуда угодно (LWW по `updated_at`).
- Ввод задним числом — та же таблица, `source = MANUAL`.

## 5. Идентичность и дедупликация

Главный принцип: **дубли должны схлопываться сами, а не через координацию.**

1. **Детерминированные id** для всего, что приходит из облака: `UUIDv5(namespace, "<тип>:<естественный ключ>")`. Два устройства, независимо загрузившие одно и то же, создают одну и ту же строку, и синхронизация её просто перезаписывает.
2. **Наблюдения, а не дельты.** Steam-снимки и MAL-наблюдения хранят абсолютные значения. Дельты вычисляются в запросах, поэтому результат сходится независимо от того, кто и когда опрашивал API.
3. **Объединение интервалов в аналитике.** Сессии `PROCESS` и `STEAM_PRESENCE` (и с двух ПК одновременно) хранятся как есть. Время игры = длина **объединения** интервалов по каноническому `game_id`. Двойной учёт невозможен по построению, а сырые данные остаются для отладки.
4. **Слияние игр.** Если «Genshin Impact» появилась на ноутбуке по exe, а на ПК — по IGDB, лишняя запись получает `merged_into_id`. Запросы берут `COALESCE(merged_into_id, id)`. Слияние — обычное LWW-изменение, оно синхронизируется.
5. **Неатрибутированное время Steam.** Дельта `playtime_forever` за день минус объединённые сессии этой игры = игра на устройстве без коллектора (Steam Deck). Показывается отдельной категорией.
6. **`sync_lease` — экономия квоты, а не корректность.** Lease держит устройство с наибольшим `device.lease_priority` (ПК > ноутбук > телефон), TTL 10 мин, продление каждые 3 мин. При расколе сети оба устройства опрашивают API, и п. 1–3 убирают последствия.

## 6. Синхронизация

### Данные

- Синхронизируемые таблицы: `id`, `device_id`, `created_at`, `updated_at` (**HLC**: `(ms << 16) | counter`), `is_deleted`.
- Local-only: `change_log`, `local_state`, `sync_peer`, `credential`, `metadata_cache`, `session_heartbeat`.
- **`SyncWriter`** — единственный путь записи. В одной транзакции он делает upsert строки и добавляет в `change_log` полную строку в бинарном формате `RowCodec` с `(origin_device_id, origin_seq, hlc)`.

### Протокол

```mermaid
sequenceDiagram
    participant A as Устройство A
    participant B as Устройство B
    A->>B: HELLO {device_id, protocol_version, versionVector}
    B->>A: HELLO {device_id, protocol_version, versionVector}
    A->>B: BATCH изменения, где origin_seq > vector_B[origin]
    B->>A: BATCH изменения, где origin_seq > vector_A[origin]
    Note over A,B: применение: сортировка по HLC, SAVEPOINT на строку,<br/>строка обновляется, только если входящий HLC > текущего updated_at
    A->>B: ACK {applied vector}
```

- Изменения пересылаются транзитивно (у change_log есть `origin_device_id`), поэтому телефон, синхронизированный с ПК, передаст ноутбуку и данные ПК.
- **Обнаружение в LAN:** UDP broadcast на порту 47811 (анонс `YEARBOOK1|device|port|name` раз в 30 с). mDNS отложен: его режут роутеры, а на Android нужен NsdManager.
- **Сопряжение:** ссылка `yearbook://pair?d=…&h=…&p=…&s=…` с полным 256-битным секретом. Её показывают на одном устройстве и вставляют на другом; на Android она открывается как deep link. QR-код — следующий шаг.
- **Рукопожатие и шифрование:** взаимная проверка знания общего секрета (HMAC-SHA256 от обоих nonce). Ключи направлений выводятся через HKDF, кадры шифруются ChaCha20-Poly1305 со счётчиком в nonce. Всё на чистом Kotlin, проверено векторами RFC 8439, 5869, 4231. Транспорт — WebSocket (Ktor). Отправка и приём идут параллельно, чтобы большая первая синхронизация не упёрлась в буферы.
- **Relay:** `:relayServer` — «слепой» упорядоченный журнал блобов по пространствам. Каждое устройство выкладывает **только изменения своего происхождения**, зашифрованные ключом пространства (ChaCha20-Poly1305), и читает чужие по курсору. Ключ передаётся ссылкой `yearbook://relay?u=…&k=…`, идентификатор пространства выводится из ключа, поэтому сервер ключа не знает. Сервер хранит блобы 120 дней.
- **Компактизация:** записи `change_log`, перекрытые более новым изменением той же сущности, удаляются. Это безопасно: LWW всё равно оставил бы новое значение.
- **Версия протокола** в HELLO. При несовпадении мажорной версии синхронизация отклоняется с понятной ошибкой в UI.

## 7. Схема БД

Файлы: `shared/src/commonMain/sqldelight/app/yearbook/db/*.sq`. Диалект — `sqlite-3-25-dialect` (UPSERT + оконные функции).

| Файл | Таблицы |
|---|---|
| `Sync.sq` | `change_log`ᴸ, `local_state`ᴸ, `sync_peer`ᴸ, `sync_lease`, `device` |
| `Account.sq` | `integration_account`, `credential`ᴸ |
| `Catalog.sq` | `game`, `genre`, `game_genre`, `game_rule`, `tracked_app`, `metadata_cache`ᴸ |
| `Activity.sq` | `habit`, `activity_session`, `tag`, `session_tag`, `session_heartbeat`ᴸ |
| `Steam.sq` | `steam_playtime_snapshot` |
| `Spotify.sq` | `artist`, `artist_genre`, `album`, `track`, `track_artist`, `playback_context`, `spotify_play` |
| `Mal.sq` | `mal_media`, `mal_media_genre`, `mal_list_entry`, `mal_progress_observation` |

ᴸ — local-only, не синхронизируется.

```mermaid
erDiagram
    game ||--o{ activity_session : "game_id"
    habit ||--o{ activity_session : "habit_id"
    tracked_app ||--o{ activity_session : "app_id"
    tracked_app }o--o| game : "game_id"
    game_rule }o--o| game : "game_id"
    game ||--o{ game_genre : ""
    genre ||--o{ game_genre : ""
    game ||--o{ steam_playtime_snapshot : ""
    integration_account ||--o{ steam_playtime_snapshot : ""
    integration_account ||--o{ spotify_play : ""
    integration_account ||--|| credential : "local-only"
    track ||--o{ spotify_play : ""
    playback_context ||--o{ spotify_play : ""
    album ||--o{ track : ""
    track ||--o{ track_artist : ""
    artist ||--o{ track_artist : ""
    artist ||--o{ artist_genre : ""
    genre ||--o{ artist_genre : ""
    mal_media ||--o{ mal_list_entry : ""
    mal_media ||--o{ mal_progress_observation : ""
    mal_media ||--o{ mal_media_genre : ""
    genre ||--o{ mal_media_genre : ""
    activity_session ||--o{ session_tag : ""
    tag ||--o{ session_tag : ""
```

Решения по схеме:

- **id как TEXT** (36 символов): объёмы порядка 10⁵ строк в год, зато БД читается в любом браузере SQLite, а payload синхронизации прозрачен.
- **Время** — `INTEGER` epoch ms UTC, **плюс `utc_offset_min`** в сессиях и прослушиваниях. Тепловая карта «по часам суток» должна строиться по местному времени *в момент активности*: при поездке или смене часового пояса время не сползёт.
- **`activity_session` — одна таблица** для игр, приложений и привычек, с типизированными nullable FK и `CHECK`. Это даёт распределение по категориям и тепловую карту одним запросом.
- **Enum'ы** хранятся как `TEXT AS <Enum>` (`EnumColumnAdapter`), булевы — `INTEGER AS Boolean`.
- **minSdk 30** (Android 11, SQLite 3.28) — минимум для UPSERT и оконных функций во встроенном SQLite. Десктоп-JVM использует sqlite-jdbc, Native — статически слинкованный SQLite (одинаковая версия на Windows и Linux).
- **PRAGMA при открытии:** `journal_mode=WAL`, `synchronous=NORMAL`, `busy_timeout=5000`, `temp_store=MEMORY`. **`foreign_keys` намеренно не включается.** При синхронизации ребёнок может прийти раньше родителя (компактизация, границы батчей), а запросы аналитики используют JOIN и временно не видят «сирот». FK в `.sq` остаются документацией связей, и тест проверяет, что реестр синхронизации упорядочен «родители раньше детей».
- **Миграции:** `.sqm`-файлы SQLDelight с `verifyMigrations = true`. Схема в payload синхронизации версионируется: новые поля опциональны, неизвестные игнорируются.

## 8. Адаптивный UI

```mermaid
flowchart TB
    W[currentWindowAdaptiveInfo] --> C{WindowWidthSizeClass}
    C -->|Compact < 600dp| P[NavigationBar снизу\nодна панель, карточки, свайпы]
    C -->|Medium 600–840dp| T[NavigationRail\nList-Detail: одна панель или две в ландшафте]
    C -->|Expanded ≥ 840dp| D[NavigationRail\nдве панели List | Detail]
    C -->|Large ≥ 1200dp| L[PermanentNavigationDrawer\nдве панели + многоколоночный дашборд]
```

- **Каркас:** `NavigationSuiteScaffold` с собственным `NavigationSuiteType` по классу ширины (Large → `NavigationDrawer`).
- **Списки и детали:** `ListDetailPaneScaffold` (material3-adaptive) для «Игр», «Музыки», «Аниме/манги», «Привычек». На Compact деталь открывается поверх списка с predictive back. На Expanded обе панели видны сразу, выбор сохраняется при повороте и изменении размера окна.
- **Дашборд:** `LazyVerticalGrid(GridCells.Adaptive(minSize = 320.dp))` — 1 колонка на телефоне, 2–3 на планшете, 3–4 на широком окне. Каждая карточка-график измеряет свою ширину и выбирает плотность подписей.
- **Wrapped:** на телефоне — полноэкранные вертикальные истории со свайпами и тапами по краям. На планшете и десктопе — карточка по центру с превью соседних, управление стрелками клавиатуры и колесом мыши.
- **Десктоп:** то же дерево Compose. Размер окна сохраняется, есть горячие клавиши (`Ctrl+1..5` — разделы, `Space` — старт/стоп таймера), правый клик — контекстные меню.
- **Состояние:** `ViewModel` (lifecycle KMP) + `StateFlow`; запросы SQLDelight как `Flow` через `asFlow().mapToList(Dispatchers.IO)`.

Разделы навигации: **Обзор** · **Игры** · **Музыка** · **Аниме** · **Манга** · **Кино** · **Крутки** · **Привычки** · **Итоги** · **Друзья**; порядок и видимость выбирает пользователь. Настройки и профиль — внизу меню, на телефоне профиль — вверху справа.

## 9. Аналитика, графики, Wrapped

- **Графики — свои, на `Canvas`:** stacked bar (категории по дням и месяцам), line/area (динамика), тепловая карта 7×24, donut (доли), горизонтальные топы с обложками, календарь-«GitHub-сетка» привычек. Анимации через `Animatable`, данные готовятся вне композиции.
- **Агрегация в SQL, объединение интервалов — в Kotlin** (`analytics.IntervalUnion`). Это O(n log n) по отсортированным сессиям за период, годовой объём укладывается в миллисекунды.
- **Кросс-корреляции:** «музыка во время игры» = пересечение интервалов `spotify_play` и объединённых игровых интервалов → топ артистов и жанров по каждой игре. Тот же механизм даёт «музыку во время учёбы».
- **Wrapped:** `WrappedBuilder(period)` собирает список `StoryCard` (общие часы, пиковый месяц и день, топ-5 по доменам, жанровый профиль, серия привычек, «саундтрек года для игры X», факты-эквиваленты). Кэш результатов — в памяти; пересчёт быстрый.

### Движок «эквивалентов»

`funfacts/equivalents.json` встроен в ресурсы. Пользователь может положить свой файл в каталог данных, и записи сольются по `id`.

```json
{
  "version": 1,
  "facts": [
    {
      "id": "moon_flight",
      "metric": "games.hours",
      "constant": { "name": "moon_trip_hours", "value": 72.0 },
      "formula": "metric / moon_trip_hours",
      "minValue": 1,
      "template": { "ru": "За это время можно {value|round1} раз долететь до Луны", "en": "..." }
    },
    {
      "id": "war_and_peace",
      "metric": "habits.reading.hours",
      "constant": { "name": "wnp_hours", "value": 50.0 },
      "formula": "metric / wnp_hours",
      "template": { "ru": "Это {value|round1} × «Война и мир»" }
    }
  ]
}
```

Формулы вычисляет маленький собственный парсер выражений (`+ - * / ( )`, переменные, `min`, `max`, `round`) без рефлексии и скриптовых движков. Метрики приходят из реестра `MetricRegistry`, где каждая метрика — функция `(Period) -> Double`.

## 10. Безопасность и приватность

- Все данные локальные. Наружу уходят только запросы к API сервисов и синхронизация между своими устройствами.
- Токены и ключи не попадают в базу и журнал изменений. На другие устройства аккаунта их переносит `ConnectionSync`
  (`account/Connections.kt`): одна запись на сервере, зашифрованная ключом из ключа синхронизации, сведение по каждому пункту, в `local_state` —
  только отпечатки. Удаление передаётся лишь явным «Отключить»: пропавший из хранилища ключ восстанавливается с сервера.
  `TokenManager` сверяется с записью до и после обновления входа, потому что refresh_token у Spotify одноразовый.
- Ключи, токены и nonce — из `SecureRandom` (случайность ОС), не из `Random.Default`.
- На устройстве токены и ключи хранятся в `CredentialVault`: Windows — файлы, зашифрованные DPAPI; Android — AES-GCM ключом AndroidKeyStore; Linux — файлы с правами 0600 (как `~/.netrc`; libsecret — следующий шаг). Таблица `credential` зарезервирована и пока не используется.
- Relay видит только зашифрованные батчи и id устройств-получателей.
- IPC демона слушает только loopback и требует токен из lock-файла.

## 11. Бюджеты производительности

| Компонент | Цель |
|---|---|
| Демон, простой | RSS ≤ 25 МБ, CPU < 0,1 % |
| Демон, опрос процессов | ≤ 2 мс на цикл |
| UI-процесс: холодный старт | ≤ 1,5 с до первого кадра (AppCDS) |
| Экран Wrapped за год | ≤ 300 мс на подготовку данных |
| Android-фон | только WorkManager; без постоянного сервиса, кроме активного таймера |
| Сеть | adaptive polling; 429/`Retry-After` уважаются; Spotify-API на десктопе вызывается только по событию окна |

## 12. Риски и открытые вопросы

| Риск | Митигация |
|---|---|
| Wayland не даёт активное окно | Адаптеры KWin/Hyprland/Sway/GNOME, деградированный режим «только процесс» |
| Трей в GNOME | Подсказка про расширение AppIndicator; демон работает и без трея |
| Ограничения Spotify Dev Mode | Свой Client ID у пользователя (личное использование, ≤ 5 человек); жанры кэшируются |
| Steam-профиль приватный | `STEAM_PRESENCE` недоступен → остаются процесс-детектор и дневные снимки |
| Kotlin/Native: cinterop для D-Bus/xcb | Запасной вариант — демон на JVM (код коллекторов общий) |
| Часы устройств расходятся | HLC вместо wall-clock в `updated_at`; предупреждение при расхождении > 1 мин |

## 13. Этапы

1. **Архитектура и схема** — этот документ и `*.sq`. ✅
2. **Каркас:** Gradle (`build-logic`, version catalog), SQLDelight + драйверы, `SyncWriter`, `Hlc`, `Uuid7/5`; навигация NavigationSuite + ListDetail; демон с треем и IPC, автозапуск.
3. **Привычки + таймер** (ForegroundService / трей), детектор процессов Windows и Linux, правила и пресеты, IGDB/RAWG.
4. **Steam, Spotify, MAL** + дедупликация (объединение интервалов, merge игр, provisional → confirmed).
5. **Синхронизация** (LAN + relay), графики, Wrapped, движок эквивалентов.

## 14. Решения, принятые при реализации

- **Наблюдения вместо дельт** распространены на MAL: `mal_progress_observation.is_baseline` помечает первый импорт аккаунта. Без этого всё досмотренное до установки приложения попало бы в итоги текущего года. Для Steam игра, появившаяся после базового снимка, получает нулевую точку «за вчера», иначе первый день игры выпал бы из дельт.
- **Теги — детерминированные id** (`UUIDv5("tag:<имя>")`): одинаковый тег, созданный на двух устройствах, иначе нарушил бы `UNIQUE(name)` при применении изменений.
- **HLC между процессами.** UI и демон пишут в одну БД, поэтому последний HLC хранится в `local_state` и подтягивается в начале каждой транзакции записи. Транзакция начинается с `UPDATE`, чтобы сразу взять блокировку на запись (иначе в WAL возможен `SQLITE_BUSY_SNAPSHOT` без ожидания).
- **Порядок выдачи изменений** — k-way слияние источников по HLC с сохранением порядка seq внутри источника. Иначе вектор пира перепрыгнул бы через пропущенную запись.
- **`SqlPort`** — узкий интерфейс к SQLite для синхронизации (обобщённый upsert по реестру `SyncSchema`) и аналитики. В приложении он работает поверх `SqlDriver` SQLDelight, в тестах поверх JDBC. Типизированные запросы `.sq` остаются для UI и CRUD.
- **Свой бинарный кодек строк** (`RowCodec`) для payload и протокола: без рефлексии, одинаково на JVM, Android и Kotlin/Native, переносит соседние версии схемы.
- **Пресеты игр — в коде**, а не в ресурсах: на Kotlin/Native не нужен загрузчик ресурсов.
- **Встроенные эквиваленты** — JSON-строка в коде, разбирается собственным `MiniJson`. Пользовательский `equivalents.json` в каталоге данных заменяет записи по `id`.
- **Иконки** — собственный набор `ImageVector`: артефакт material-icons для Compose Multiplatform больше не развивается.
- **Без `build-logic`**: пять модулей, version catalog покрывает общие версии.

## 15. Статус

| Этап | Состояние |
|---|---|
| 1. Архитектура, схема | ✅ |
| 2. Каркас Gradle, SQLDelight, навигация, трей | ✅ код; сборка Gradle не запускалась (см. отчёт) |
| 3. Привычки и таймер, процессы Windows/Linux | ✅ логика покрыта тестами; Win32/Linux-код не компилировался |
| 4. Steam, Spotify, MAL, дедупликация | ✅ логика покрыта тестами; HTTP-клиенты не запускались |
| 5. Синхронизация, графики, Wrapped, эквиваленты | ✅ протокол, relay, аналитика покрыты тестами; UI не запускался |
