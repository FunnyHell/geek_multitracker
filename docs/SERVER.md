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
| `GET /v1/keys` | ключи TMDB/RAWG для вошедших — тогда в приложение их можно не вшивать |
| `GET /health` | проверка |

Как устроен вход: клиент растягивает пароль (PBKDF2-SHA256, 100 000 итераций, соль — ник) и выводит два ключа.
`auth` уходит на сервер, тот хранит его Argon2id-хэш. `enc` шифрует ключ синхронизации, и на сервер попадает только
результат. Зная `auth`, сервер не получит `enc`, поэтому данные прочитать не может. Обратная сторона — пароль
нельзя восстановить: если его забыть, то данные на сервере пропадут (на устройствах они останутся, можно завести новый аккаунт).

Попытки входа ограничены: не больше 10 неудачных за 15 минут на ник.

## Запуск в Docker (рекомендуется)

Нужен VPS с 512 МБ памяти, Docker с compose и домен, A-запись которого смотрит на сервер.

```bash
git clone <репозиторий> && cd geek_multitracker/deploy
cp .env.example .env && chmod 600 .env   # домен, регистрация, ключи TMDB/RAWG
docker compose up -d --build
```

Поднимутся два контейнера: `yearbook` (сам сервер, не от root, данные в томе `yearbook-data`) и `caddy`
(TLS от Let's Encrypt на 80/443). Порт 8090 открыт только на `127.0.0.1`. В приложении адрес сервера — `https://<домен>`.

- Обновить: `git pull && docker compose up -d --build`.
- Логи: `docker compose logs -f yearbook`.
- Без домена, для проверки: `docker compose up -d --build yearbook`, потом `curl http://localhost:8090/health`.
- Готовый образ: на каждый тег `vX.Y.Z` CI публикует `ghcr.io/funnyhell/yearbook-server:<версия>` и `:latest`.
  Чтобы не собирать на сервере, замените в compose `build:` на `image: ghcr.io/funnyhell/yearbook-server:latest`.
- Резервная копия: `docker run --rm -v deploy_yearbook-data:/data -v $PWD:/out alpine tar czf /out/yearbook-data.tgz -C /data .`
  (имя тома — `<папка>_yearbook-data`, см. `docker volume ls`).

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
- `TMDB_API_KEY`, `RAWG_API_KEY`: необязательные, их получат вошедшие пользователи.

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
итогов, разделы парами полос и общее в топах.

## Резервные копии сервера

Достаточно копировать папку `RELAY_DATA` (две SQLite-базы). Например, раз в сутки по cron: `sqlite3 relay.db ".backup relay.bak"`.

## Разработка

- `./gradlew :relayServer:test` — тесты API (заявки, права доступа к профилю, лимиты).
- Сквозная проверка клиента против запущенного сервера:
  `YEARBOOK_E2E_SERVER=http://127.0.0.1:8090 ./gradlew :shared:desktopTest --tests '*SocialClientTest*'`.

## Дальше

Общие «Итоги года» с друзьями (совместная открытка) и уведомления о новых заявках.
