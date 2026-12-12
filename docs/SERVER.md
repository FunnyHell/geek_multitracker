# Сервер Yearbook

Один небольшой сервер на всех друзей: аккаунты (ник + пароль), синхронизация между устройствами,
друзья с открытыми профилями и раздача API-ключей. Данные синхронизации шифруются на устройствах — сервер хранит
только шифротекст. Профиль для друзей — единственное, что сервер видит открытым, и он публикуется только по согласию.

## Что умеет

| Путь | Что делает |
|---|---|
| `POST /v1/auth/register`, `POST /v1/auth/login` | аккаунт по нику; пароль на сервер **не** приходит (см. ниже) |
| `POST /v1/devices`, `GET /v1/devices` | привязка устройства: «новое» или «заменяет …» (переустановка ОС) |
| `GET/PUT /v1/account/key` | зашифрованный ключ синхронизации (расшифровать может только знающий пароль) |
| `POST/GET /v1/spaces/{space}/blobs` | журнал зашифрованных изменений (relay) |
| `GET /v1/me` | свой ник и когда опубликован профиль |
| `GET /v1/friends`, `POST /v1/friends {nick}` | друзья и заявки (`friend`, `incoming`, `outgoing`); встречные заявки сразу делают друзьями |
| `POST /v1/friends/{nick}/accept`, `DELETE /v1/friends/{nick}` | принять заявку; удалить друга, отклонить или отозвать заявку |
| `PUT/DELETE /v1/profile`, `GET /v1/friends/{nick}/profile` | свой профиль для друзей (JSON до 512 КБ); чужой — только другу |
| `GET /v1/keys` | общие ключи для вошедших: TMDB, RAWG, Client ID Spotify и MAL — в приложение их можно не вшивать |
| `GET /health` | проверка |

Как устроен вход: клиент растягивает пароль (PBKDF2-SHA256, 100 000 итераций, соль — ник) и выводит два ключа.
`auth` уходит на сервер, тот хранит его Argon2id-хэш. `enc` шифрует ключ синхронизации, и на сервер попадает только
результат. Зная `auth`, сервер не получит `enc`, поэтому данные прочитать не может. Обратная сторона — пароль
нельзя восстановить: если его забыть, то данные на сервере пропадут (на устройствах они останутся, можно завести новый аккаунт).

Попытки входа ограничены: не больше 10 неудачных за 15 минут на ник.

## Комплект для сервера друга (проще всего)

Архив, в котором уже всё есть: `setup.sh`, compose и `.env` с общими ключами. Для Linux Mint / Ubuntu.

1. Владелец собирает: `python tools/make_server_kit.py` (с доменом: `--domain example.org`)
   → `build/yearbook-server-<дата>.tar.gz`. Ключи берутся из `local.properties`: `yearbook.tmdb.apiKey`, `yearbook.rawg.apiKey`,
   `yearbook.spotify.clientId`, `yearbook.mal.clientId`. Скрипт пишет, каких не хватает. Архив с ключами — не для публикации.
2. Друг распаковывает и запускает `bash setup.sh` (или `bash setup.sh домен`). Скрипт ставит Docker, если его нет, запускает сервер
   и печатает адрес. Новые версии раз в 5 минут ставит контейнер `updater`, cron и systemd не нужны.

Исходники комплекта — `deploy/kit/`. CI на каждой сборке устанавливает его на Ubuntu и проверяет автообновление.

## Запуск в Docker (рекомендуется)

Нужен VPS с 512 МБ памяти (Linux) или ПК с Docker Desktop (Windows). Для TLS — домен, A-запись которого смотрит на сервер.

```bash
git clone https://github.com/FunnyHell/geek_multitracker && cd geek_multitracker/deploy
./setup.sh          # Linux (под root — с systemd-таймером автообновления)
setup.bat           # Windows: двойной щелчок
```

Скрипт настройки:
1. Спрашивает домен, режим регистрации и **общие ключи**: TMDB, RAWG, Client ID Spotify и MyAnimeList.
   Сервер раздаёт их всем вошедшим, так что ни друзьям, ни сборке их вшивать не нужно. Личные ключи (Steam Web API,
   токены входа в Spotify/MAL) у каждого свои и на сервер не попадают.
2. Пишет `.env` (только владельцу) и поднимает контейнеры: `yearbook` и, если есть домен, `caddy` (TLS от Let's Encrypt).
   Без домена сервер открыт по `http://<IP>:8090`.
3. Включает автообновление раз в 10 минут: systemd-таймер `yearbook-update.timer` (или cron) на Linux,
   задание «Yearbook server update» в планировщике на Windows. Оба запускают `update.sh` / `update.bat`:
   `docker compose pull` + `up -d` — контейнер перезапускается, только если вышла новая версия.

Повторный запуск скрипта безопасен: текущие значения подставляются по умолчанию.

### Откуда берутся новые версии

GitHub Actions (`.github/workflows/build.yml`, задача `server`) на каждый push в `main`, где менялся сервер, прогоняет
тесты, собирает образ и публикует `ghcr.io/funnyhell/yearbook-server:latest` (и `:sha-<коммит>`; на теги `vX.Y.Z` — ещё
`:<версия>`). Серверы друзей подтягивают `:latest` сами в течение 10 минут. Данные лежат в томе `yearbook-data`
и переживают обновления.

Пакет в GHCR публичный, токен для скачивания не нужен. С репозиторием его связывает метка `org.opencontainers.image.source`
в `relayServer/Dockerfile`: без неё GHCR отклоняет публикацию из Actions (`denied`).

- Логи: `docker compose logs -f yearbook`. Обновить руками: `./update.sh`.
- Собрать из исходников: `docker compose -f docker-compose.yml -f docker-compose.build.yml up -d --build`.
- Резервная копия: `docker run --rm -v yearbook_yearbook-data:/data -v $PWD:/out alpine tar czf /out/yearbook-data.tgz -C /data .`

## Запуск без Docker

Нужен любой VPS с 256 МБ памяти и домен (для TLS).

```bash
git clone <репозиторий> && cd geek_multitracker
./gradlew :relayServer:installDist        # Gradle сам скачает JDK 21 для сборки
# на сервере нужен JRE 21+
RELAY_PORT=8090 RELAY_DATA=/var/lib/yearbook \
TMDB_API_KEY=... RAWG_API_KEY=... \
relayServer/build/install/relayServer/bin/relayServer
```

Переменные окружения:

- `RELAY_PORT`: порт, по умолчанию 8090.
- `RELAY_DATA`: папка с `relay.db` и `accounts.db`.
- `RELAY_RETENTION_DAYS` (120): сколько хранить журнал изменений.
- `RELAY_MAX_BLOB_MB` (8).
- `RELAY_REGISTRATION`: `open` (по умолчанию) или `closed`. Когда все друзья зарегистрировались, закройте регистрацию.
- `TMDB_API_KEY`, `RAWG_API_KEY`, `SPOTIFY_CLIENT_ID`, `MAL_CLIENT_ID`: необязательные общие ключи, их получат вошедшие пользователи.
  Для Spotify и MAL в панели разработчика добавьте Redirect URI `http://127.0.0.1:43123/callback/spotify` и `.../callback/mal`;
  Spotify в Development mode пускает только пользователей, добавленных в Dashboard → User Management.

### systemd

```ini
# /etc/systemd/system/yearbook.service
[Unit]
Description=Yearbook server
After=network.target

[Service]
User=yearbook
Environment=RELAY_PORT=8090 RELAY_DATA=/var/lib/yearbook RELAY_REGISTRATION=open
EnvironmentFile=-/etc/yearbook.env
ExecStart=/opt/yearbook/bin/relayServer
Restart=on-failure

[Install]
WantedBy=multi-user.target
```

Ключи держите в `/etc/yearbook.env` (`chmod 600`), а не в unit-файле.

### TLS через Caddy

```
yearbook.example.com {
    reverse_proxy 127.0.0.1:8090
}
```

Caddy сам получит сертификат. Открывать порт 8090 наружу не нужно.

## В приложении

Настройки → «Аккаунт и синхронизация»: адрес сервера, ник, пароль → «Регистрация» или «Войти».
Затем выберите «Новое устройство» или старое устройство, которое это заменяет. Синхронизация идёт по кнопке
и в фоне. Ключи из `/v1/keys` используются, если у пользователя нет своих (Настройки → интеграции).

**Друзья** — отдельный раздел на ПК, на телефоне — кнопка «Друзья →» в карточке аккаунта. Заявка по нику,
друг подтверждает. Переключатель «Делиться статистикой с друзьями» (по умолчанию выключен) публикует профиль:
итоги текущего года и месяца — часы по разделам, топы игр, артистов, треков, аниме, манги, фильмов и сериалов,
плюс игры за всё время. Истории по дням и времени в нём нет. Профиль обновляется сам раз в полчаса, его видят
только подтверждённые друзья. Выключение переключателя удаляет профиль с сервера. На странице друга — сравнение
итогов, совместимость вкусов, «кто больше», ритм, общее и советы; позиции топов открывают страницы игр, артистов и тайтлов.
Кнопка «Сравнить компанию» сравнивает сразу всех друзей, которые делятся статистикой. В «Итогах» за текущий год или месяц
появляются истории про друзей: место в компании, самый близкий по вкусу друг и что вас объединяет.

Демо с тестовыми друзьями на локальном сервере — в ветке `demo`: `powershell -ExecutionPolicy Bypass -File tools\demo.ps1`.

## Резервные копии сервера

Достаточно копировать папку `RELAY_DATA` (две SQLite-базы). Например, раз в сутки по cron: `sqlite3 relay.db ".backup relay.bak"`.

## Разработка

- `./gradlew :relayServer:test` — тесты API (заявки, права доступа к профилю, лимиты).
- Сквозная проверка клиента против запущенного сервера:
  `YEARBOOK_E2E_SERVER=http://127.0.0.1:8090 ./gradlew :shared:desktopTest --tests '*SocialClientTest*'`.

## Дальше

Общие «Итоги года» с друзьями (совместная открытка) и уведомления о новых заявках.
