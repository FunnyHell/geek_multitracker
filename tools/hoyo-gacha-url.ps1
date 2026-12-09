# Yearbook: ссылка на историю круток Genshin Impact / Honkai: Star Rail / Zenless Zone Zero.
# Ничего не скачивает и никуда не отправляет: читает лог и веб-кэш игры на этом ПК
# и кладёт найденную ссылку в буфер обмена. Перед запуском откройте в игре историю круток.
#
# Запуск:  powershell -ExecutionPolicy Bypass -File hoyo-gacha-url.ps1

$logs = @(
    "miHoYo\Genshin Impact\output_log.txt", "miHoYo\$([char]0x539F)$([char]0x795E)\output_log.txt",
    "Cognosphere\Star Rail\Player.log",
    "miHoYo\ZenlessZoneZero\Player.log"
) | ForEach-Object { Join-Path "$env:USERPROFILE\AppData\LocalLow" $_ } | Where-Object { Test-Path $_ }

$found = @()
foreach ($log in $logs) {
    $text = Get-Content -Raw -LiteralPath $log -ErrorAction SilentlyContinue
    $m = [regex]::Match($text, '([A-Za-z]:[\\/][^\r\n:]*?_Data)[\\/]')
    if (-not $m.Success) { continue }
    $data = $m.Groups[1].Value
    $cache = Get-ChildItem -Path (Join-Path $data "webCaches") -Directory -ErrorAction SilentlyContinue |
        ForEach-Object { Join-Path $_.FullName "Cache\Cache_Data\data_2" } | Where-Object { Test-Path $_ } |
        Sort-Object { (Get-Item $_).LastWriteTime } -Descending | Select-Object -First 1
    if (-not $cache) { continue }
    $tmp = Join-Path $env:TEMP "yearbook_data_2"
    Copy-Item -LiteralPath $cache -Destination $tmp -Force
    $blob = [System.Text.Encoding]::UTF8.GetString([System.IO.File]::ReadAllBytes($tmp))
    Remove-Item $tmp -Force
    $urls = [regex]::Matches($blob, 'https://[^\s"''<>\x00]+?/getGachaLog\?[^\s"''<>\x00]+') | Where-Object { $_.Value -match 'authkey=' }
    if ($urls.Count -gt 0) { $found += [pscustomobject]@{ Time = (Get-Item $cache).LastWriteTime; Url = $urls[$urls.Count - 1].Value } }
}

if ($found.Count -eq 0) {
    Write-Host "Ссылка не найдена. Откройте в игре историю круток (Молитвы/Прыжки/Сигналы -> История) и запустите снова." -ForegroundColor Yellow
    exit 1
}
$url = ($found | Sort-Object Time -Descending | Select-Object -First 1).Url
Set-Clipboard -Value $url
Write-Host "Ссылка скопирована в буфер обмена. Вставьте её в Yearbook -> Крутки." -ForegroundColor Green
