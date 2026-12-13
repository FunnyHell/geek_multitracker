# Replaces the files of an installed Yearbook after it has quit, then starts it again.
# Run by Updater.kt. ASCII only: Windows PowerShell 5.1 reads scripts without BOM in the ANSI code page.
param(
    [string]$Mode,      # folder | msi
    [string]$Root,      # folder of the installed application
    [string]$Work,      # folder mode: <Root>\.update with "new" inside; "old" is created here
    [string]$Package,   # msi mode: path of the installer
    [string]$Result     # file with the outcome; the window reads it at the next start
)
$ErrorActionPreference = 'Stop'
$prefix = $Root.TrimEnd('\') + '\'
function Save-Result([string]$text) { [IO.File]::WriteAllText($Result, $text) }
function Get-Running { @(Get-Process | Where-Object { $_.Path -and $_.Path.StartsWith($prefix, [StringComparison]::OrdinalIgnoreCase) }) }
function Move-Retry([string]$from, [string]$to) {
    # An antivirus or the indexer may hold a file for a moment.
    for ($i = 1; ; $i++) {
        try { Move-Item -LiteralPath $from -Destination $to; return }
        catch { if ($i -ge 20) { throw }; Start-Sleep -Milliseconds 500 }
    }
}

try {
    $deadline = (Get-Date).AddSeconds(60)
    while ((Get-Running).Count -gt 0 -and (Get-Date) -lt $deadline) { Start-Sleep -Milliseconds 300 }
    if ((Get-Running).Count -gt 0) { Save-Result 'busy' }
    elseif ($Mode -eq 'msi') {
        $p = Start-Process msiexec.exe -ArgumentList '/i', "`"$Package`"", '/passive', '/norestart' -Wait -PassThru
        if ($p.ExitCode -in 0, 3010, 1641) { Save-Result 'ok' } else { Save-Result "installer $($p.ExitCode)" }
    }
    else {
        $new = Join-Path $Work 'new'; $old = Join-Path $Work 'old'
        New-Item -ItemType Directory -Path $old | Out-Null
        $moved = @(); $placed = @()
        try {
            # Only the entries of the new version are replaced: other files in the folder stay.
            foreach ($name in (Get-ChildItem -LiteralPath $new -Force | ForEach-Object { $_.Name })) {
                $target = Join-Path $Root $name
                if (Test-Path -LiteralPath $target) { Move-Retry $target (Join-Path $old $name); $moved += $name }
                Move-Retry (Join-Path $new $name) $target; $placed += $name
            }
            Save-Result 'ok'
        }
        catch {
            $reason = $_.Exception.Message
            foreach ($name in $placed) { Move-Retry (Join-Path $Root $name) (Join-Path $new $name) }
            foreach ($name in $moved) { Move-Retry (Join-Path $old $name) (Join-Path $Root $name) }
            Save-Result "files $reason"
        }
    }
}
catch { Save-Result "files $($_.Exception.Message)" }

# The daemon opens the window itself; if it is still running, it just shows the window.
$daemon = Join-Path $Root 'app\resources\yearbook-daemon.exe'
if (Test-Path -LiteralPath $daemon) { Start-Process -FilePath $daemon -WorkingDirectory $Root }
