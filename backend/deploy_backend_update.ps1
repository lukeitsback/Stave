param(
    [string]$PiAddress = "192.168.1.100"
)

$ErrorActionPreference = "Stop"
$piTarget = "luca@$PiAddress"

Write-Host "Aggiornamento Backend Sonora (Account, Auth & Licenze) sul Raspberry Pi ($PiAddress)..." -ForegroundColor Cyan
Write-Host "Copia dei file in corso..." -ForegroundColor Gray

& scp (Join-Path $PSScriptRoot "main.py") "${piTarget}:/tmp/main.py"
if ($LASTEXITCODE -ne 0) {
    throw "Copia del file main.py su $piTarget fallita."
}

& scp (Join-Path $PSScriptRoot "licenses.py") "${piTarget}:/tmp/licenses.py"
if ($LASTEXITCODE -ne 0) {
    throw "Copia del file licenses.py su $piTarget fallita."
}

$apkRelease = Join-Path $PSScriptRoot "..\app\build\outputs\apk\release\app-release.apk"
$apkDebug = Join-Path $PSScriptRoot "..\app\build\outputs\apk\debug\app-debug.apk"
$apkSource = if (Test-Path $apkRelease) { $apkRelease } else { $apkDebug }
if (Test-Path $apkSource) {
    Write-Host "Copia dell'APK più recente per gli aggiornamenti in-app ($apkSource)..." -ForegroundColor Gray
    & scp $apkSource "${piTarget}:/tmp/sonora-latest.apk"
}

Write-Host "Installazione e riavvio del servizio sul Raspberry..." -ForegroundColor Yellow
Write-Host "Se richiesta, inserisci la password del tuo utente luca sul Raspberry:" -ForegroundColor DarkYellow

& ssh -t $piTarget "sudo mkdir -p /opt/spotify-backend/downloads && ([ -f /tmp/sonora-latest.apk ] && sudo cp /tmp/sonora-latest.apk /opt/spotify-backend/downloads/sonora-latest.apk || true) && sudo install -m 644 /tmp/main.py /opt/spotify-backend/main.py && sudo install -m 644 /tmp/licenses.py /opt/spotify-backend/licenses.py && sudo systemctl restart spotify-backend && sudo systemctl is-active spotify-backend"
if ($LASTEXITCODE -ne 0) {
    throw "Riavvio del servizio spotify-backend fallito."
}

Write-Host ""
Write-Host "Backend aggiornato. Riepilogo configurazione produzione (/etc/spotify-backend.env):" -ForegroundColor Cyan
Write-Host "  [D1] SONORA_API_KEY / SONORA_API_KEYS (rotazione graceful con grace-period)" -ForegroundColor Gray
Write-Host "  [D3] SONORA_AUTH_TOKEN_SECRET         (segreto persistente per token JWT)" -ForegroundColor Gray
Write-Host "  [D4] SONORA_ADMIN_KEY                 (chiave X-Admin-Key per licenze e metriche)" -ForegroundColor Gray
Write-Host "  [D5] SMTP_DEV_MODE=false              (con RESEND_API_KEY o credenziali SMTP reali)" -ForegroundColor Gray
Write-Host "  [D5] PARTY_GUEST_REQUIRE_ENTITLEMENT=true" -ForegroundColor Gray
Write-Host ""
Write-Host "Per rigenerare o verificare le chiavi sul server:" -ForegroundColor Yellow
Write-Host "  python backend/generate_prod_env.py --update-local-properties" -ForegroundColor Yellow
Write-Host ""
Write-Host "Backend Sonora aggiornato con successo! 🚀" -ForegroundColor Green
Read-Host "Premi Invio per chiudere"
