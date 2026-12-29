param(
    [string]$PiAddress = "raspberrypi.local"
)

$ErrorActionPreference = "Stop"
$piTarget = "luca@$PiAddress"
$sourceFile = Join-Path $PSScriptRoot "main.py"
$cacheConfigFile = Join-Path $PSScriptRoot "spotify-backend-cache.conf"
$statusFile = Join-Path $PSScriptRoot "party-deploy-status.txt"
Set-Content -LiteralPath $statusFile -Value "RUNNING"

Write-Host "Aggiornamento Sonora Party sul Raspberry..." -ForegroundColor Cyan
Write-Host "Inserisci la password del Raspberry quando viene richiesta." -ForegroundColor Yellow

& scp $sourceFile $cacheConfigFile "${piTarget}:/tmp/"
if ($LASTEXITCODE -ne 0) {
    throw "Copia del backend non riuscita."
}

& ssh -t $piTarget "sudo install -m 644 /tmp/main.py /opt/spotify-backend/main.py && sudo install -d -m 755 /etc/systemd/system/spotify-backend.service.d && sudo install -m 644 /tmp/spotify-backend-cache.conf /etc/systemd/system/spotify-backend.service.d/cache.conf && sudo systemctl daemon-reload && sudo systemctl restart spotify-backend && sudo systemctl is-active spotify-backend"
if ($LASTEXITCODE -ne 0) {
    throw "Installazione o riavvio del backend non riusciti."
}

Write-Host "Backend Sonora Party aggiornato correttamente." -ForegroundColor Green
Set-Content -LiteralPath $statusFile -Value "SUCCESS"
Read-Host "Premi Invio per chiudere"
