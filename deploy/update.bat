@echo off
rem Подтянуть новую версию сервера и перезапустить, если она есть. Запускается планировщиком раз в 10 минут.
cd /d "%~dp0"
docker compose pull --quiet && docker compose up -d --remove-orphans && docker image prune -f >nul
