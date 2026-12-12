#!/bin/sh
# Первичная настройка сервера Yearbook на Linux: спрашивает домен и общие ключи, пишет .env,
# поднимает контейнеры и включает автообновление (systemd-таймер или cron, раз в 10 минут).
# Повторный запуск безопасен: текущие значения из .env предлагаются по умолчанию.
#   cd deploy && ./setup.sh
set -e
cd "$(dirname "$0")"
DIR=$(pwd)

command -v docker >/dev/null || { echo "Нужен Docker: https://docs.docker.com/engine/install/"; exit 1; }
docker compose version >/dev/null 2>&1 || { echo "Нужен плагин docker compose"; exit 1; }

cur() { [ -f .env ] && sed -n "s/^$1=//p" .env | tail -1; }
ask() { # ask VAR "вопрос" [секрет]
    def=$(cur "$1"); [ -z "$def" ] && def="$3"
    if [ -n "$def" ]; then printf '%s [%s]: ' "$2" "$( [ "$4" = secret ] && echo '***' || echo "$def")"; else printf '%s: ' "$2"; fi
    read -r val; [ -z "$val" ] && val="$def"; eval "$1=\$val"
}

echo "== Сервер Yearbook: настройка =="
ask YEARBOOK_DOMAIN "Домен (A-запись на этот сервер; пусто — без TLS, по IP)"
ask RELAY_REGISTRATION "Регистрация: open или closed" open
echo "Общие ключи (Enter — пропустить или оставить как есть):"
ask TMDB_API_KEY "  TMDB API Key (фильмы)" "" secret
ask RAWG_API_KEY "  RAWG API Key (игры)" "" secret
ask SPOTIFY_CLIENT_ID "  Spotify Client ID"
ask MAL_CLIENT_ID "  MyAnimeList Client ID"

if [ -n "$YEARBOOK_DOMAIN" ]; then PROFILES=tls; BIND=127.0.0.1; else PROFILES=; BIND=0.0.0.0; fi
umask 077
cat > .env <<EOF
YEARBOOK_DOMAIN=$YEARBOOK_DOMAIN
COMPOSE_PROFILES=$PROFILES
YEARBOOK_BIND=$BIND
RELAY_REGISTRATION=$RELAY_REGISTRATION
RELAY_RETENTION_DAYS=$(cur RELAY_RETENTION_DAYS | grep . || echo 120)
RELAY_MAX_BLOB_MB=$(cur RELAY_MAX_BLOB_MB | grep . || echo 8)
TMDB_API_KEY=$TMDB_API_KEY
RAWG_API_KEY=$RAWG_API_KEY
SPOTIFY_CLIENT_ID=$SPOTIFY_CLIENT_ID
MAL_CLIENT_ID=$MAL_CLIENT_ID
EOF
chmod 600 .env
echo ".env записан."

# Образ в ghcr.io публичный; если владелец сделал его приватным — нужен токен с read:packages.
if ! docker compose pull --quiet yearbook 2>/dev/null; then
    printf 'Образ не скачался. Токен GitHub (read:packages) для ghcr.io, пусто — собрать из исходников: '
    read -r TOKEN
    if [ -n "$TOKEN" ]; then
        printf 'Логин GitHub: '; read -r GHUSER
        echo "$TOKEN" | docker login ghcr.io -u "$GHUSER" --password-stdin
        docker compose pull --quiet yearbook
    else
        docker compose -f docker-compose.yml -f docker-compose.build.yml build
        echo "YEARBOOK_IMAGE=yearbook-server:local" >> .env
    fi
fi
docker compose up -d --remove-orphans

# Автообновление.
chmod +x update.sh
if grep -q '^YEARBOOK_IMAGE=yearbook-server:local' .env; then
    echo "Образ собран локально: автообновление не включаю (обновление — git pull и повторный setup)."
elif [ "$(id -u)" = 0 ] && command -v systemctl >/dev/null; then
    cat > /etc/systemd/system/yearbook-update.service <<EOF
[Unit]
Description=Yearbook server: pull and restart if a new image is out
After=docker.service
[Service]
Type=oneshot
ExecStart=$DIR/update.sh
EOF
    cat > /etc/systemd/system/yearbook-update.timer <<EOF
[Unit]
Description=Yearbook server update check every 10 minutes
[Timer]
OnBootSec=2min
OnUnitActiveSec=10min
[Install]
WantedBy=timers.target
EOF
    systemctl daemon-reload && systemctl enable --now yearbook-update.timer
    echo "Автообновление: systemd-таймер yearbook-update.timer."
else
    ( crontab -l 2>/dev/null | grep -v 'deploy/update.sh\|yearbook.*update.sh'; echo "*/10 * * * * $DIR/update.sh >/dev/null 2>&1" ) | crontab -
    echo "Автообновление: cron раз в 10 минут."
fi

sleep 5
if curl -fsS http://127.0.0.1:8090/health >/dev/null 2>&1; then echo "Сервер работает."; else echo "Сервер ещё стартует: docker compose logs -f yearbook"; fi
if [ -n "$YEARBOOK_DOMAIN" ]; then echo "Адрес для приложения: https://$YEARBOOK_DOMAIN"
else echo "Адрес для приложения: http://<IP этого сервера>:8090 (без TLS: пароль защищён, но лучше завести домен)"; fi
