$ErrorActionPreference = "Stop"
$piTarget = "luca@192.168.1.66"
$statusFile = Join-Path $PSScriptRoot "websocket-install-status.txt"
Set-Content -LiteralPath $statusFile -Value "RUNNING"

Write-Host "Installazione supporto WebSocket per Sonora Party..." -ForegroundColor Cyan
Write-Host "Inserisci la password del Raspberry quando viene richiesta." -ForegroundColor Yellow
& ssh -t $piTarget "sudo /opt/spotify-backend/venv/bin/pip install 'websockets>=12.0,<16.0' && sudo systemctl restart spotify-backend && sudo systemctl is-active spotify-backend"
if ($LASTEXITCODE -ne 0) {
    throw "Installazione del supporto WebSocket non riuscita."
}

Set-Content -LiteralPath $statusFile -Value "SUCCESS"
Write-Host "Supporto WebSocket installato." -ForegroundColor Green
Read-Host "Premi Invio per chiudere"
