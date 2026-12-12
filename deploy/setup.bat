@echo off
rem Первичная настройка сервера Yearbook на Windows (Docker Desktop): спрашивает домен и общие ключи,
rem пишет .env, поднимает контейнеры и включает автообновление (планировщик заданий, раз в 10 минут).
rem Повторный запуск безопасен: текущие значения из .env предлагаются по умолчанию.
chcp 65001 >nul
setlocal EnableExtensions EnableDelayedExpansion
cd /d "%~dp0"

where docker >nul 2>nul || (echo Нужен Docker Desktop: https://www.docker.com/products/docker-desktop/ & pause & exit /b 1)
docker info >nul 2>nul || (echo Docker Desktop не запущен. Запустите его и повторите. & pause & exit /b 1)

rem Текущие значения из .env.
for %%V in (YEARBOOK_DOMAIN RELAY_REGISTRATION TMDB_API_KEY RAWG_API_KEY SPOTIFY_CLIENT_ID MAL_CLIENT_ID RELAY_RETENTION_DAYS RELAY_MAX_BLOB_MB) do set "%%V="
if exist .env for /f "usebackq eol=# tokens=1,* delims==" %%A in (".env") do set "%%A=%%B"
if not defined RELAY_REGISTRATION set "RELAY_REGISTRATION=open"
if not defined RELAY_RETENTION_DAYS set "RELAY_RETENTION_DAYS=120"
if not defined RELAY_MAX_BLOB_MB set "RELAY_MAX_BLOB_MB=8"

echo == Сервер Yearbook: настройка ==
echo Enter — оставить значение в скобках.
call :ask YEARBOOK_DOMAIN "Домен (A-запись на этот ПК; пусто — без TLS, по IP)"
call :ask RELAY_REGISTRATION "Регистрация: open или closed"
echo Общие ключи (их получат все вошедшие):
call :ask TMDB_API_KEY "  TMDB API Key (фильмы)" secret
call :ask RAWG_API_KEY "  RAWG API Key (игры)" secret
call :ask SPOTIFY_CLIENT_ID "  Spotify Client ID"
call :ask MAL_CLIENT_ID "  MyAnimeList Client ID"

if defined YEARBOOK_DOMAIN (set "PROFILES=tls" & set "BIND=127.0.0.1") else (set "PROFILES=" & set "BIND=0.0.0.0")
(
  echo YEARBOOK_DOMAIN=!YEARBOOK_DOMAIN!
  echo COMPOSE_PROFILES=!PROFILES!
  echo YEARBOOK_BIND=!BIND!
  echo RELAY_REGISTRATION=!RELAY_REGISTRATION!
  echo RELAY_RETENTION_DAYS=!RELAY_RETENTION_DAYS!
  echo RELAY_MAX_BLOB_MB=!RELAY_MAX_BLOB_MB!
  echo TMDB_API_KEY=!TMDB_API_KEY!
  echo RAWG_API_KEY=!RAWG_API_KEY!
  echo SPOTIFY_CLIENT_ID=!SPOTIFY_CLIENT_ID!
  echo MAL_CLIENT_ID=!MAL_CLIENT_ID!
) > .env
rem Файл с ключами — только текущему пользователю.
icacls .env /inheritance:r /grant:r "%USERNAME%:F" >nul
echo .env записан.

docker compose pull --quiet yearbook || (
  echo Образ не скачался ^(приватный пакет или нет сети^). Собираю из исходников...
  docker compose -f docker-compose.yml -f docker-compose.build.yml build || (pause & exit /b 1)
  echo YEARBOOK_IMAGE=yearbook-server:local>> .env
  set "LOCAL=1"
)
docker compose up -d --remove-orphans || (pause & exit /b 1)

if defined LOCAL (
  echo Образ собран локально: автообновление не включаю.
) else (
  schtasks /create /f /sc minute /mo 10 /tn "Yearbook server update" /tr "\"%~dp0update.bat\"" >nul && echo Автообновление: задание «Yearbook server update» раз в 10 минут.
)

timeout /t 5 >nul
curl -fsS http://127.0.0.1:8090/health >nul 2>nul && (echo Сервер работает.) || (echo Сервер ещё стартует: docker compose logs -f yearbook)
if defined YEARBOOK_DOMAIN (echo Адрес для приложения: https://!YEARBOOK_DOMAIN!) else (echo Адрес для приложения: http://^<IP этого ПК^>:8090 ^(откройте порт 8090 в брандмауэре^))
pause
exit /b 0

:ask
rem :ask VAR "вопрос" [secret] — показать текущее значение (секрет скрыт) и спросить новое.
set "_cur=!%~1!"
set "_show=!_cur!"
if "%~3"=="secret" if defined _cur set "_show=***"
set "_in="
rem Без скобок вокруг set /p: в тексте вопроса бывают «(» и «)».
if not defined _cur goto ask_plain
set /p "_in=%~2 [!_show!]: "
goto ask_done
:ask_plain
set /p "_in=%~2: "
:ask_done
if defined _in set "%~1=!_in!"
exit /b 0
