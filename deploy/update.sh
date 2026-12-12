#!/bin/sh
# Подтянуть новую версию сервера и перезапустить, если она есть. Запускается таймером раз в 10 минут.
cd "$(dirname "$0")" || exit 1
docker compose pull --quiet && docker compose up -d --remove-orphans && docker image prune -f >/dev/null
