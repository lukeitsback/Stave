# 🌐 Sonora Web — Guida al Deploy Gratuito su Cloudflare Pages

Questa cartella (`website/`) contiene il sito statico ufficiale di **Sonora** pronto per essere ospitato gratuitamente al 100% su **Cloudflare Pages** con CDN globale ultra-veloce, certificato HTTPS automatico e dominio personalizzabile `*.pages.dev`.

---

## 🚀 Metodo 1: Drag & Drop nel Browser (Consigliato, 60 Secondi)

Zero installazioni, zero configurazioni da riga di comando.

1. Accedi alla dashboard di Cloudflare:
   👉 **[dash.cloudflare.com](https://dash.cloudflare.com/)** (se non hai un account, la registrazione è gratuita).
2. Nel menu a sinistra, clicca su **Compute (Workers & Pages)** ➔ **Pages**.
3. Clicca su **"Create application"** (Crea applicazione) ➔ seleziona la scheda **"Pages"** ➔ **"Upload assets"** (Carica risorse).
4. Assegna un nome al progetto (es. `sonora-music` o `sonoramusic`).
5. Trascina direttamente l'intera cartella `website` all'interno del riquadro oppure clicca su *"Select from computer"* e seleziona la cartella `<repo-root>\website`.
6. Clicca su **"Deploy site"** (Distribuisci sito).

🎉 **Fatto!** Il tuo sito sarà immediatamente online a livello globale su un indirizzo tipo:
`https://sonora-music.pages.dev`

---

## 💻 Metodo 2: Da Riga di Comando con Wrangler (Opzionale)

Se hai Node.js installato e preferisci aggiornare il sito da terminale:

```powershell
# Esegui dalla root del progetto (<repo-root>)
npx wrangler pages deploy website --project-name=sonora-music
```

Alla prima esecuzione ti chiederà di fare il login nel browser con Cloudflare, e poi caricherà automaticamente il sito in pochi secondi.

---

---

## 🎯 Architettura & Target di Deploy

### 1. Target Produzione Ufficiale: Oracle Cloud VPS con Caddy
* **Server**: Oracle Cloud Always Free ARM VPS (`203.0.113.10`, `https://api.example.com`).
* **Reverse Proxy Caddy**: Gestisce HTTPS automatico e inietta l'header `X-API-Key: {env.SONORA_API_KEY}` per le richieste interne verso FastAPI su `127.0.0.1:8000`.
* **Configurazione**: La variabile d'ambiente `SONORA_API_KEY` deve essere impostata nel systemd service / env di Caddy. Il web player servito dallo stesso dominio non necessita di chiavi hardcodate.

### 2. Target CDN Statico: Cloudflare Pages
* **Dominio**: `https://sonora-music.pages.dev`.
* **Iniezione API Key**: Poiché Cloudflare Pages serve asset statici senza reverse proxy, il client web legge la chiave tramite:
  1. `<meta name="sonora-api-key" content="...">` iniettato a livello di build/deployment in `player.html`.
  2. Variabile runtime `globalThis.SONORA_API_KEY`.
* Gli endpoint sensibili del backend applicano rate limiting industriale multi-categoria (TokenBucket e sliding window) per prevenire abusi anche da client senza chiave.

---

## 📦 Cosa include questo sito:
- **Design Obsidian Glass**: Perfettamente coordinato con l'identità grafica dell'app Sonora Android (`DESIGN.md`).
- **Download Diretto APK**: Pulsanti di download che puntano a `/api/app/download` per distribuire `sonora-latest.apk`.
- **Dual-Engine Web Player (`player.html`)**: HTML5 Audio DSP primario (EQ 5 bande, Bass Boost, Spline Canvas) con fallback YouTube IFrame lazy on-demand.
- **Sonora Party Client (`js/party.js`)**: Sincronizzazione in tempo reale multi-dispositivo con allineamento clock NTP.
- **PWA Service Worker v7 (`sw.js`)**: Cache offline dell'app shell, isolamento stream audio e supporto installazione.
