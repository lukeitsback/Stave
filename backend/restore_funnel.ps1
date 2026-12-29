$ErrorActionPreference = "Stop"
$piTarget = "luca@192.168.1.66"
$statusFile = Join-Path $PSScriptRoot "funnel-restore-status.txt"
Set-Content -LiteralPath $statusFile -Value "RUNNING"

Write-Host "Ripristino del collegamento remoto Sonora..." -ForegroundColor Cyan
Write-Host "Inserisci la password del Raspberry quando viene richiesta." -ForegroundColor Yellow
& ssh -t $piTarget "sudo tailscale funnel reset && sudo tailscale funnel --bg 8000 && sudo tailscale funnel status"
if ($LASTEXITCODE -ne 0) {
    throw "Ripristino Tailscale Funnel non riuscito."
}

Set-Content -LiteralPath $statusFile -Value "SUCCESS"
Write-Host "Collegamento remoto ripristinato." -ForegroundColor Green
Read-Host "Premi Invio per chiudere"
