#!/usr/bin/env bash
# Установка сервера Yearbook одной командой (Linux Mint / Ubuntu): bash setup.sh [домен или публичный IP]
# Ключи уже лежат в .env. Повторный запуск безопасен: данные сервера остаются в томе yearbook-data.
set -euo pipefail
cd "$(dirname "$0")"

[ -f .env ] || { echo "Нет файла .env — он должен лежать рядом (его присылает владелец)."; exit 1; }

if ! command -v docker >/dev/null || ! docker compose version >/dev/null 2>&1; then
  echo "== Ставлю Docker (понадобится пароль от компьютера)"
  sudo apt-get update
  if command -v docker >/dev/null; then
    sudo apt-get install -y docker-compose-v2
  else
    sudo apt-get install -y docker.io docker-compose-v2
  fi
  sudo systemctl enable --now docker
  sudo usermod -aG docker "$USER"
fi
DOCKER="docker"
docker info >/dev/null 2>&1 || DOCKER="sudo docker"

get() { sed -n "s/^$1=//p" .env | tail -n 1; }
# Записать ПЕРЕМЕННАЯ=значение в .env, заменив прежнее.
put() {
  if grep -q "^$1=" .env; then sed -i "s|^$1=.*|$1=$2|" .env; else printf '%s=%s\n' "$1" "$2" >> .env; fi
}

domain="$(get YEARBOOK_DOMAIN)"
public_ip="$(get YEARBOOK_IP)"
if [[ "${1:-}" =~ ^[0-9]+(\.[0-9]+){3}$ ]]; then domain=""; public_ip="$1"
elif [ -n "${1:-}" ]; then domain="$1"; public_ip=""
fi
put YEARBOOK_DOMAIN "$domain"
put YEARBOOK_IP "$public_ip"
put DEPLOY_DIR "$(pwd)"
if [ -n "$public_ip" ]; then
  put COMPOSE_PROFILES ip-tls
  put YEARBOOK_BIND 127.0.0.1   # наружу смотрит только nginx
elif [ -n "$domain" ]; then
  put COMPOSE_PROFILES tls
  put YEARBOOK_BIND 127.0.0.1   # наружу смотрит только Caddy
else
  put COMPOSE_PROFILES ""
  put YEARBOOK_BIND 0.0.0.0
fi
chmod 600 .env

echo "== Скачиваю и запускаю"
$DOCKER compose pull
$DOCKER compose up -d --remove-orphans

echo "== Жду ответа сервера"
ok=""
for _ in $(seq 30); do
  if $DOCKER compose exec -T yearbook curl -fsS http://127.0.0.1:8090/health >/dev/null 2>&1; then ok=1; break; fi
  sleep 2
done
if [ -z "$ok" ]; then
  echo "Сервер не ответил. Последние строки лога:"
  $DOCKER compose logs --tail 40 yearbook
  exit 1
fi

port="$(get YEARBOOK_PORT)"
port="${port:-8090}"
echo "Готово: сервер работает, запускается вместе с компьютером и обновляется сам."
if [ -n "$public_ip" ]; then
  https="$(get YEARBOOK_HTTPS_PORT)"
  https="${https:-443}"
  echo "Адрес для приложения: https://$public_ip$([ "$https" = 443 ] || echo ":$https")"
  echo "Снаружи должны быть проброшены порты 80 (проверка Let's Encrypt) и $https. Сертификат: docker compose logs certbot"
elif [ -n "$domain" ]; then
  echo "Адрес для приложения: https://$domain"
  echo "Домен должен указывать на этот сервер, порты 80 и 443 — быть открыты снаружи."
else
  ip="$(hostname -I 2>/dev/null | awk '{print $1}' || true)"
  echo "Адрес в локальной сети: http://${ip:-IP-этого-компьютера}:$port"
  echo "Для доступа из интернета: белый IP и проброс порта $port на роутере, либо домен: bash setup.sh ваш.домен"
fi
