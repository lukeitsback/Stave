#!/usr/bin/env python3
"""
Sonora Production Environment Generator (D1-D5)
Genera chiavi crittografiche CSPRNG (256-bit hex) conformi alla sintassi di systemd EnvironmentFile
e produce il file di configurazione di produzione /etc/spotify-backend.env.

Funzionalita':
- Genera chiavi ad alta entropia usando esclusivamente esadecimale [0-9a-f] (zero caratteri speciali,
  pienamente compatibile con systemd EnvironmentFile senza escaping).
- Supporta il grace-period per la rotazione di SONORA_API_KEY (mantiene la vecchia chiave attiva
  fino al rollout completo dei nuovi client).
- Aggiorna facoltativamente local.properties dell'app Android (--update-local-properties).
- Fornisce le istruzioni di deploy, ownership (chown) e permessi (chmod 600) per il server.
"""

import argparse
import os
import re
import secrets
import sys
from pathlib import Path


def generate_hex_token(bytes_len: int = 32) -> str:
    """Genera una stringa esadecimale a 256-bit (64 caratteri [0-9a-f])."""
    return secrets.token_hex(bytes_len)


def build_env_content(
    new_api_key: str,
    auth_secret: str,
    admin_key: str,
    stream_hmac_secret: str,
    worker_secret: str,
    legacy_api_key: str = "",
    public_base_url: str = "https://api.example.com",
    resend_api_key: str = "",
    smtp_host: str = "",
    smtp_user: str = "",
    smtp_password: str = "",
    smtp_from: str = "Sonora Music <noreply@sonora.app>",
    smtp_port: int = 587,
    party_require_entitlement: bool = True,
    smtp_dev_mode: bool = False,
) -> str:
    """Costruisce il contenuto del file /etc/spotify-backend.env."""
    
    # Se specificata una chiave legacy per la rotazione con grace-period:
    if legacy_api_key:
        api_keys_entry = f"SONORA_API_KEYS={new_api_key},{legacy_api_key}"
    else:
        api_keys_entry = f"SONORA_API_KEY={new_api_key}"

    mailer_lines = []
    if resend_api_key:
        mailer_lines.append(f"RESEND_API_KEY={resend_api_key}")
        mailer_lines.append(f"RESEND_FROM={smtp_from}")
    elif smtp_host and smtp_user:
        mailer_lines.append(f"SMTP_HOST={smtp_host}")
        mailer_lines.append(f"SMTP_PORT={smtp_port}")
        mailer_lines.append(f"SMTP_USER={smtp_user}")
        mailer_lines.append(f"SMTP_PASSWORD={smtp_password}")
        mailer_lines.append(f"SMTP_FROM={smtp_from}")
        mailer_lines.append("SMTP_USE_TLS=true")
    else:
        mailer_lines.append("# --- CONFIGURAZIONE MAILER (D5) ---")
        mailer_lines.append("# Scegliere una delle due opzioni (Resend o SMTP):")
        mailer_lines.append("# Opzione A: Resend API (Consigliata)")
        mailer_lines.append("# RESEND_API_KEY=re_xxxxxxxxxxxxxxxxxxxxxxxxxxxx")
        mailer_lines.append("# RESEND_FROM=Sonora Music <onboarding@resend.dev>")
        mailer_lines.append("# Opzione B: SMTP Dedicato")
        mailer_lines.append("# SMTP_HOST=smtp.sendgrid.net")
        mailer_lines.append("# SMTP_PORT=587")
        mailer_lines.append("# SMTP_USER=apikey")
        mailer_lines.append("# SMTP_PASSWORD=SG.xxxxxxxxxxxxxxxxxxxxxx")
        mailer_lines.append(f"# SMTP_FROM={smtp_from}")
        mailer_lines.append("# SMTP_USE_TLS=true")

    mailer_block = "\n".join(mailer_lines)
    dev_mode_val = "true" if smtp_dev_mode else "false"
    party_gate_val = "true" if party_require_entitlement else "false"

    return f"""# =============================================================================
# SONORA MUSIC — Configurazione di Produzione Backend (/etc/spotify-backend.env)
# Generato in conformità con i requisiti di sicurezza e deploy (Audit D1-D5)
# Permessi raccomandati: chmod 600, chown <user>:<group> (es. ubuntu:ubuntu)
# =============================================================================

# [D1] API Key per autenticazione chiamate client (/api/*)
# Supporta rotazione graceful: se valorizzato SONORA_API_KEYS (separate da virgola),
# sia la nuova chiave che la vecchia sono accettate simultaneamente.
{api_keys_entry}
SONORA_API_KEY={new_api_key}

# [D3] Segreto persistente per firma token JWT (Access 24h / Refresh 30gg)
# CRITICO: Non deve mai cambiare tra i riavvii per evitare la disconnessione degli utenti.
SONORA_AUTH_TOKEN_SECRET={auth_secret}

# [D4] Chiave amministrativa per endpoint /api/admin/* e telemetria /internal/metrics
# Header richiesto: X-Admin-Key: <SONORA_ADMIN_KEY>
SONORA_ADMIN_KEY={admin_key}

# URL pubblico esposto da Caddy / Cloudflare (usato per generare Signed URL HMAC)
SONORA_PUBLIC_BASE_URL={public_base_url}

# Segreti crittografici per Signed URL e comunicazione con Worker Headless
SONORA_STREAM_HMAC_SECRET={stream_hmac_secret}
SONORA_STREAM_KEY_ID=s_v1
SONORA_WORKER_SECRET={worker_secret}
SONORA_WORKER_KEY_ID=w_v1

# [D5] Sonora Party — Gating Ospiti in produzione (richiede account Pro o Licenza)
PARTY_GUEST_REQUIRE_ENTITLEMENT={party_gate_val}

# [D5] Email OTP & Verifica Password
# ATTENZIONE: In produzione, SMTP_DEV_MODE DEVE essere false.
# Se false e nessun mailer e' configurato, il server restituisce 503 per prevenire account orfani.
SMTP_DEV_MODE={dev_mode_val}
{mailer_block}

# --- Storage e Directory di Produzione ---
SONORA_CACHE_DB=/var/cache/spotify-backend/sonora_cache.sqlite3
SONORA_STORAGE_DIR=/opt/spotify-backend/sonora-storage
SONORA_AVATARS_DIR=/opt/spotify-backend/avatars
SONORA_CHUNK_CACHE_DIR=/var/cache/spotify-backend/chunks

# --- Ottimizzazioni Concorrenza & Worker ARM ---
SONORA_MAX_AUDIO_STREAMS=30
SONORA_MAX_CONCURRENT_PREWARMS=4
SONORA_ANYIO_THREAD_LIMIT=80
"""


def update_local_properties(root_dir: Path, new_api_key: str) -> bool:
    """Aggiorna la variabile SONORA_API_KEY in local.properties se il file esiste."""
    local_props_path = root_dir / "local.properties"
    if not local_props_path.exists():
        print(f"[WARN] File local.properties non trovato in {root_dir}")
        return False

    content = local_props_path.read_text(encoding="utf-8")
    if re.search(r"^SONORA_API_KEY=.*$", content, flags=re.MULTILINE):
        new_content = re.sub(
            r"^SONORA_API_KEY=.*$",
            f"SONORA_API_KEY={new_api_key}",
            content,
            flags=re.MULTILINE,
        )
    else:
        new_content = content.rstrip() + f"\nSONORA_API_KEY={new_api_key}\n"

    local_props_path.write_text(new_content, encoding="utf-8")
    print(f"[OK] local.properties aggiornato con la nuova SONORA_API_KEY!")
    return True


def main():
    if hasattr(sys.stdout, "reconfigure"):
        try:
            sys.stdout.reconfigure(encoding="utf-8")
        except Exception:
            pass

    parser = argparse.ArgumentParser(
        description="Generatore di configurazione produzione Sonora (D1-D5)"
    )
    parser.add_argument(
        "--legacy-api-key",
        default="Clm15ooevbnhLtLbZtlzqKv5Tejtaro7",
        help="Vecchia chiave API da mantenere attiva nel grace-period durante la rotazione",
    )
    parser.add_argument(
        "--no-legacy",
        action="store_true",
        help="Non includere la vecchia chiave API (rotazione immediata senza grace-period)",
    )
    parser.add_argument(
        "--public-base-url",
        default="https://api.example.com",
        help="URL pubblico del backend di produzione",
    )
    parser.add_argument(
        "--write-file",
        default="",
        help="Percorso file in cui scrivere la configurazione (es. spotify-backend.env)",
    )
    parser.add_argument(
        "--update-local-properties",
        action="store_true",
        help="Aggiorna automaticamente local.properties nel progetto con la nuova API key",
    )
    parser.add_argument(
        "--resend-api-key",
        default="",
        help="API Key di Resend per il mailer (opzionale)",
    )
    parser.add_argument(
        "--server-user",
        default="ubuntu",
        help="Utente di sistema su cui impostare ownership del file (es. ubuntu, luca, pi)",
    )

    args = parser.parse_args()

    # Genera chiavi CSPRNG esadecimali sicure a 256-bit (64 caratteri [0-9a-f])
    new_api_key = generate_hex_token(32)
    auth_secret = generate_hex_token(32)
    admin_key = generate_hex_token(32)
    stream_hmac_secret = generate_hex_token(32)
    worker_secret = generate_hex_token(32)

    legacy_key = "" if args.no_legacy else args.legacy_api_key

    env_content = build_env_content(
        new_api_key=new_api_key,
        auth_secret=auth_secret,
        admin_key=admin_key,
        stream_hmac_secret=stream_hmac_secret,
        worker_secret=worker_secret,
        legacy_api_key=legacy_key,
        public_base_url=args.public_base_url,
        resend_api_key=args.resend_api_key,
    )

    project_root = Path(__file__).resolve().parent.parent

    print("\n" + "=" * 70)
    print("🔑 CHIAVI CRITTOGRAFICHE DI PRODUZIONE GENERATE (256-BIT CSPRNG)")
    print("=" * 70)
    print(f"SONORA_API_KEY (Nuova):       {new_api_key}")
    if legacy_key:
        print(f"SONORA_API_KEY (Legacy):      {legacy_key} (attiva nel grace-period)")
    print(f"SONORA_AUTH_TOKEN_SECRET:     {auth_secret}")
    print(f"SONORA_ADMIN_KEY:             {admin_key}")
    print(f"SONORA_STREAM_HMAC_SECRET:    {stream_hmac_secret}")
    print(f"SONORA_WORKER_SECRET:         {worker_secret}")
    print("=" * 70 + "\n")

    if args.update_local_properties:
        update_local_properties(project_root, new_api_key)

    if args.write_file:
        out_path = Path(args.write_file)
        out_path.write_text(env_content, encoding="utf-8")
        print(f"[OK] File di configurazione scritto in: {out_path.resolve()}")
    else:
        print("--- ANTEPRIMA /etc/spotify-backend.env ---")
        print(env_content)
        print("------------------------------------------\n")

    print("📋 ISTRUZIONI DI DEPLOY SUL SERVER:")
    print(f"1. Copia il file sul server:")
    print(f"   scp <file_generato> {args.server_user}@<ip_server>:/tmp/spotify-backend.env")
    print(f"2. Installa con permessi restrittivi e ownership per l'utente {args.server_user}:")
    print(f"   ssh {args.server_user}@<ip_server> \"sudo install -m 600 -o {args.server_user} -g {args.server_user} /tmp/spotify-backend.env /etc/spotify-backend.env && sudo systemctl restart spotify-backend\"")
    print(f"3. Verifica che il servizio sia attivo e non ci siano warning:")
    print(f"   ssh {args.server_user}@<ip_server> \"systemctl status spotify-backend\"")
    print()


if __name__ == "__main__":
    main()
