# Accesso remoto (da fuori casa) via Cloudflare Tunnel

Questa guida spiega come rendere il backend Python raggiungibile da Internet tramite un **tunnel Cloudflare** (gratis, HTTPS automatico, niente port forwarding sul router), protetto da una **chiave API segreta**. Solo chi ha la chiave può usare il backend.

---

## 0. Prerequisiti

- Il backend Python funziona già in LAN (hai verificato `http://<IP-PC>:8000/` dal telefono a casa).
- Il PC deve restare **acceso** mentre vuoi usare l'app da remoto.

---

## 1. Scegli una chiave API segreta

Genera una chiave casuale, ad esempio con Python:

```bash
python -c "import secrets; print(secrets.token_urlsafe(24))"
```

Annota la chiave (es. `k7x2P9qR...`). Deve essere **identica** nel backend e nell'app.

---

## 2. Avvia il backend con la chiave

Avvia `main.py` impostando la variabile d'ambiente `SPOTIFY_API_KEY`:

**Windows — PowerShell:**
```powershell
$env:SPOTIFY_API_KEY="la-tua-chiave-segreta"
python main.py
```

**Windows — Prompt dei comandi (cmd):**
```cmd
set SPOTIFY_API_KEY=la-tua-chiave-segreta
python main.py
```

**Linux / macOS:**
```bash
SPOTIFY_API_KEY=la-tua-chiave-segreta python main.py
```

> Se la variabile non è impostata, l'autenticazione è **disattivata** (va bene in LAN, sconsigliato su un tunnel pubblico).

Verifica: aprendo `http://127.0.0.1:8000/` vedi `{"status":"online", ...}` (la root resta pubblica). Le rotte `/api/*` ora richiedono la chiave.

---

## 3. Crea il tunnel con Cloudflare

### Opzione A — Quick Tunnel (URL casuale, il più veloce)

1. Scarica `cloudflared` dal sito ufficiale:
   https://developers.cloudflare.com/cloudflare-one/connections/connect-networks/downloads/
   Su Windows: scarica `cloudflared.exe` e mettilo in una cartella (es. `C:\cloudflared\`).
2. Avvia il tunnel verso la porta 8000:
   ```bash
   cloudflared tunnel --url http://localhost:8000
   ```
3. Nel output apparirà una riga tipo:
   ```
   https://random-words-123.trycloudflare.com
   ```
   **Questo è il tuo URL pubblico.** Copialo.
4. Verifica dal browser del telefono **sotto rete mobile** (non Wi-Fi di casa):
   apri `https://random-words-123.trycloudflare.com/` → devi vedere `{"status":"online", ...}`.

> ⚠️ L'URL del quick tunnel **cambia a ogni riavvio** di cloudflared. Va benissimo per testare; per un URL permanente usa l'Opzione B.

### Opzione B — Named Tunnel (URL permanente, consigliato a lungo termine)

Richiede un account Cloudflare gratuito:

1. Crea un account su https://dash.cloudflare.com (gratis).
2. Esegui il login da terminale:
   ```bash
   cloudflared tunnel login
   ```
   Si apre il browser: autorizza.
3. Crea il tunnel:
   ```bash
   cloudflared tunnel create spotify-clone
   ```
4. Configura il DNS (su un sottodominio di un dominio tuo registrato su Cloudflare):
   ```bash
   cloudflared tunnel route dns spotify-clone app.tuodominio.com
   ```
5. Crea il file `~/.cloudflared/config.yml`:
   ```yaml
   tunnel: <id-tunnel-restituito-da-create>
   credentials-file: C:\Users\<tu>.cloudflared\<id-tunnel>.json

   ingress:
     - hostname: app.tuodominio.com
       service: http://localhost:8000
     - service: http_status:404
   ```
6. Avvia il tunnel:
   ```bash
   cloudflared tunnel run spotify-clone
   ```
7. Ora `https://app.tuodominio.com/` punta in modo permanente al tuo backend.

---

## 4. Configura l'app Android

Apri `app/src/main/java/com/example/spotifyclone/network/YTMusicApiService.kt` e imposta:

```kotlin
// 1) La CHIAVE API (identica a quella del backend)
const val API_KEY: String = "la-tua-chiave-segreta"

// 2) L'URL pubblico del tunnel (con https:// e slash finale)
const val REMOTE_BACKEND_URL: String = "https://random-words-123.trycloudflare.com/"
```

L'app proverà gli endpoint in questo ordine, fermandosi al primo che risponde:
1. **Remoto** (tunnel Cloudflare) — funziona da qualsiasi rete
2. LAN (se configurata)
3. Emulatore (`10.0.2.2`)
4. Locale (`127.0.0.1`)

Ricompila e reinstalla l'app: ora funziona anche con il telefono sotto rete mobile.

---

## 5. Condividere con amici/famiglia

Per ogni persona fidata devi fornire:
1. **L'APK** dell'app (generato da Android Studio: *Build → Build APK*), con `API_KEY` e `REMOTE_BACKEND_URL` già compilati.
2. (La chiave API è già "infilata" dentro l'APK, quindi non serve comunicarla a parte.)

> Nota di sicurezza: la chiave è contenuta nell'APK, quindi in teoria estraibile. Va bene per "poche persone fidate", non per una pubblicazione pubblica su Play Store. Per un uso pubblico andrebbe spostata l'autenticazione lato server con account utente.

---

## 6. Se la chiave viene compromessa

Cambia la chiave:
1. Genera una nuova chiave (punto 1).
2. Riavvia il backend con la nuova `SPOTIFY_API_KEY`.
3. Ricompila l'APK con la nuova `API_KEY` e ridistribuiscila.

(Con l'Opzione B "named tunnel" l'URL non cambia, solo la chiave.)
