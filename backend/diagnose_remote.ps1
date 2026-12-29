$ErrorActionPreference = "Continue"
$piTarget = "luca@192.168.1.66"
$outputFile = Join-Path $PSScriptRoot "remote-status.txt"

Write-Host "Controllo accesso remoto Sonora..." -ForegroundColor Cyan
Write-Host "Inserisci la password del Raspberry quando viene richiesta." -ForegroundColor Yellow
& ssh -t $piTarget "sudo systemctl is-active tailscaled; sudo tailscale status; sudo tailscale funnel status" 2>&1 | Tee-Object -LiteralPath $outputFile
Write-Host "Controllo terminato." -ForegroundColor Green
Read-Host "Premi Invio per chiudere"
