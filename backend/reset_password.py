#!/usr/bin/env python3
"""
Sonora Music Server — Script Amministrativo di Reset Password
Consente all'amministratore di reimpostare d'emergenza la password di qualsiasi utente
direttamente sul server (es. Raspberry Pi).

Invariante di Sicurezza:
- Incrementa automaticamente token_version per revocare all'istante qualsiasi JWT
  o sessione precedentemente aperta con la vecchia password.
- Invalida eventuali codici OTP pendenti.
"""

import argparse
import getpass
import os
import re
import sys
import time

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from main import _hash_password, _open_cache_db, _validate_password_policy


def reset_user_password(identifier: str, new_password: str) -> bool:
    identifier = identifier.strip().lower()
    if not identifier:
        print("Errore: specifica un username o un indirizzo email.")
        return False

    try:
        _validate_password_policy(new_password)
    except Exception as e:
        print(f"Errore policy password: {getattr(e, 'detail', str(e))}")
        return False

    with _open_cache_db() as conn:
        row = conn.execute(
            "SELECT id, username, email, token_version FROM users WHERE username = ? OR email = ?",
            (identifier, identifier),
        ).fetchone()

        if not row:
            print(f"Errore: nessun utente trovato con identificativo '{identifier}'.")
            return False

        user_id, username, email, token_ver = row[0], row[1], row[2], row[3] or 1
        new_hash, new_salt = _hash_password(new_password)
        new_token_ver = token_ver + 1

        conn.execute(
            """
            UPDATE users
            SET password_hash = ?, salt = ?, token_version = ?
            WHERE id = ?
            """,
            (new_hash, new_salt, new_token_ver, user_id),
        )

        # Invalida codici OTP e token di ripristino pendenti
        conn.execute("UPDATE password_resets SET used = 1 WHERE user_id = ?", (user_id,))

        print("==================================================")
        print("[OK] PASSWORD REIMPOSTATA CON SUCCESSO")
        print(f"Utente:         {username}")
        print(f"Email:          {email}")
        print(f"Token Version:  {token_ver} -> {new_token_ver} (Tutte le sessioni precedenti sono state revocate)")
        print("==================================================")
        return True


def main():
    parser = argparse.ArgumentParser(description="Reimposta la password di un utente Sonora.")
    parser.add_argument("--user", "-u", required=True, help="Username o indirizzo email dell'utente da reimpostare")
    parser.add_argument("--password", "-p", help="Nuova password (se omessa verrà richiesta in modo sicuro)")

    args = parser.parse_args()
    new_password = args.password
    if not new_password:
        new_password = getpass.getpass("Inserisci la nuova password (min 8 caratteri): ")
        confirm = getpass.getpass("Conferma la nuova password: ")
        if new_password != confirm:
            print("Errore: le due password non coincidono.")
            sys.exit(1)

    success = reset_user_password(args.user, new_password)
    sys.exit(0 if success else 1)


if __name__ == "__main__":
    main()
