# Демо друзей: локальный сервер, отдельная копия приложения (YEARBOOK_DATA_DIR) и тестовые друзья.
# Рабочая установка и её данные не затрагиваются: база копируется только на чтение, токены не копируются.
#
#   powershell -ExecutionPolicy Bypass -File tools\demo.ps1            # собрать и запустить
#   powershell -ExecutionPolicy Bypass -File tools\demo.ps1 -Stop      # остановить демо
#
# Вход в демо: demo / demo-demo-demo. Друзья kira и max_ow, входящая заявка от lena, исходящая к oleg.
param(
    [string]$Dir = "$env:TEMP\yearbook-demo",
    [int]$Port = 8091,
    [switch]$Stop,
    [switch]$NoBuild,
    [switch]$Fresh   # не копировать свою базу: пустая статистика
)
$ErrorActionPreference = 'Stop'
$root = Split-Path $PSScriptRoot -Parent

function Stop-Demo {
    Get-Process yearbook-ui, yearbook-daemon, java -ErrorAction SilentlyContinue |
        Where-Object { $_.Path -like "$Dir*" -or ($_.ProcessName -eq 'java' -and (Get-CimInstance Win32_Process -Filter "ProcessId=$($_.Id)").CommandLine -like "*RelayServerKt*") } |
        ForEach-Object { Write-Host "стоп $($_.ProcessName) $($_.Id)"; Stop-Process -Id $_.Id -Force }
    Remove-Item "$Dir\app\daemon.lock", "$Dir\app\ui.pid" -ErrorAction SilentlyContinue
}
if ($Stop) { Stop-Demo; exit }

# Прокси из окружения JVM Gradle сам не берёт.
$gradleArgs = @('--console=plain')
if ($env:HTTPS_PROXY -match '^https?://([^:/]+):(\d+)') {
    $gradleArgs += "-Dhttps.proxyHost=$($Matches[1])", "-Dhttps.proxyPort=$($Matches[2])", '-Dhttp.nonProxyHosts=localhost|127.0.0.1'
}
Push-Location $root
try {
    if (-not $NoBuild) {
        & .\gradlew.bat :relayServer:installDist :composeApp:createDistributable @gradleArgs
        if ($LASTEXITCODE) { throw 'сборка не удалась' }
    }
    Stop-Demo
    New-Item -ItemType Directory -Force "$Dir\app", "$Dir\server" | Out-Null
    if (Test-Path "$Dir\bin") { Remove-Item -Recurse -Force "$Dir\bin" }
    Copy-Item -Recurse "$root\composeApp\build\compose\out\main\app\yearbook-ui" "$Dir\bin"

    # Копия своей базы (SQLite backup, только чтение) без устройств, аккаунта и токенов.
    $db = "$Dir\app\yearbook.db"
    if (-not (Test-Path $db) -and -not $Fresh -and (Test-Path "$env:LOCALAPPDATA\Yearbook\yearbook.db")) {
        $py = @'
import sqlite3, sys
src = sqlite3.connect('file:' + sys.argv[1] + '?mode=ro', uri=True)
dst = sqlite3.connect(sys.argv[2]); src.backup(dst); src.close()
dst.execute("delete from local_state where key in ('device_id','setting:backup.list') or key like 'setting:account.%' or key like 'setting:social.%' or key like 'setting:relay.%'")
for t in ('sync_peer', 'credential'): dst.execute('delete from ' + t)
dst.execute("insert into local_state(key,value) values('setting:device.name','Демо') on conflict(key) do update set value=excluded.value")
dst.commit(); dst.close()
'@
        $py | python -I - "$env:LOCALAPPDATA\Yearbook\yearbook.db" $db
    }

    # Сервер: JDK 21 из тулчейнов Gradle.
    $java = Get-ChildItem "$env:USERPROFILE\.gradle\jdks" -Recurse -Filter java.exe -ErrorAction SilentlyContinue |
        Where-Object { $_.FullName -match '21' -and $_.FullName -match '\\bin\\java.exe$' } | Select-Object -First 1
    if (-not $java) { throw 'нет JDK 21: соберите сервер хотя бы раз (./gradlew :relayServer:installDist)' }
    $env:RELAY_PORT = "$Port"; $env:RELAY_DATA = "$Dir\server"
    Start-Process $java.FullName -ArgumentList '-Xmx128m', '-cp', "`"$root\relayServer\build\install\relayServer\lib\*`"", 'app.yearbook.relay.RelayServerKt' -WindowStyle Hidden
    for ($i = 0; $i -lt 40; $i++) { try { if ((Invoke-WebRequest -UseBasicParsing "http://127.0.0.1:$Port/health" -TimeoutSec 1).Content -eq 'ok') { break } } catch { }; Start-Sleep -Milliseconds 500 }

    # Демон демо-копии, потом сид (он сохраняет токен через хранилище демона), потом окно.
    $env:YEARBOOK_DATA_DIR = "$Dir\app"
    Start-Process "$Dir\bin\app\resources\yearbook-daemon.exe" -ArgumentList '--background'
    for ($i = 0; $i -lt 40 -and -not (Test-Path "$Dir\app\daemon.lock"); $i++) { Start-Sleep -Milliseconds 500 }
    $env:YEARBOOK_DEMO_SERVER = "http://127.0.0.1:$Port"; $env:YEARBOOK_DEMO_DIR = "$Dir\app"
    & .\gradlew.bat :shared:desktopTest --tests '*DemoSeed*' --rerun @gradleArgs
    if ($LASTEXITCODE) { throw 'сид не удался' }
    Start-Process "$Dir\bin\yearbook-ui.exe"
    Write-Host "Демо запущено: окно «Yearbook · app», сервер http://127.0.0.1:$Port, данные $Dir. Остановить: tools\demo.ps1 -Stop"
} finally { Pop-Location }
