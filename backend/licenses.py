"""
Core di generazione/verifica delle licenze Sonora.

Unica fonte di verita' dell'algoritmo: il CLI (generate_licenses.py, per uso locale
di sviluppo) e il backend (endpoint admin) importano entrambi da qui, quindi i codici
generati dal server sono identici a quelli storici.

Il segreto HMAC puo' essere sostituito con SONORA_LICENSE_SECRET senza invalidare
i codici esistenti finche' non cambia il valore effettivamente usato.
"""
import hashlib
import hmac
import os
import secrets

# Fallback storico: mantenuto per non invalidare i codici gia' generati.
SECRET_KEY = os.environ.get("SONORA_LICENSE_SECRET", "").strip().encode("utf-8") or b"SONORA_ENTERPRISE_MILITARY_GRADE_KEY_2026_V2"
CHARSET = "23456789ABCDEFGHJKLMNPQRSTUVWXYZ"


def compute_complex_checksum(payload: str) -> tuple[str, str]:
    h = hmac.new(SECRET_KEY, payload.encode("utf-8"), hashlib.sha256).hexdigest().upper()
    check1 = ""
    for i in range(0, 10, 2):
        val = int(h[i:i + 2], 16)
        check1 += CHARSET[val % len(CHARSET)]

    check2 = ""
    for i in range(10, 20, 2):
        val = int(h[i:i + 2], 16)
        check2 += CHARSET[val % len(CHARSET)]

    return check1[:5], check2[:5]


def generate_complex_code() -> str:
    non_d_charset = CHARSET.replace("D", "")
    block1 = secrets.choice(non_d_charset) + "".join(secrets.choice(CHARSET) for _ in range(4))
    block2 = "".join(secrets.choice(CHARSET) for _ in range(5))
    block3 = "".join(secrets.choice(CHARSET) for _ in range(5))

    payload = f"{block1}-{block2}-{block3}"
    check1, check2 = compute_complex_checksum(payload)
    return f"SONORA-{block1}-{block2}-{block3}-{check1}-{check2}"


def generate_device_code(device_id: str) -> str:
    """Genera un codice legato matematicamente a un device ID specifico."""
    clean_dev = device_id.strip().upper().replace("DEV-", "").replace("-", "").replace(" ", "")
    clean_dev = (clean_dev + "SONORA2026")[:8]

    d1 = clean_dev[:4]
    d2 = clean_dev[4:8]
    r1 = "".join(secrets.choice(CHARSET) for _ in range(5))

    payload = f"DEV-{d1}{d2}-{r1}"
    check1, check2 = compute_complex_checksum(payload)
    return f"SONORA-D{d1}-{d2}X-{r1}-{check1}-{check2}"


def verify_device_code(device_id: str, code: str) -> bool:
    code = code.strip().upper()
    parts = code.split("-")
    if len(parts) != 6 or parts[0] != "SONORA" or not parts[1].startswith("D"):
        return False

    d1 = parts[1][1:]  # 4 chars
    d2 = parts[2][:4]  # 4 chars
    r1 = parts[3]
    c1, c2 = parts[4], parts[5]

    clean_dev = device_id.strip().upper().replace("DEV-", "").replace("-", "").replace(" ", "")
    expected_dev = (clean_dev + "SONORA2026")[:8]
    if (d1 + d2) != expected_dev:
        return False

    payload = f"DEV-{d1}{d2}-{r1}"
    exp_c1, exp_c2 = compute_complex_checksum(payload)
    return c1 == exp_c1 and c2 == exp_c2


def verify_complex_code(code: str) -> bool:
    code = code.strip().upper()
    parts = code.split("-")
    if len(parts) != 6 or parts[0] != "SONORA":
        return False

    b1, b2, b3, c1, c2 = parts[1], parts[2], parts[3], parts[4], parts[5]
    if len(b1) != 5 or len(b2) != 5 or len(b3) != 5 or len(c1) != 5 or len(c2) != 5:
        return False

    if b1.startswith("D"):
        # I codici device-locked si validano SOLO tramite verify_device_code
        # (checksum + binding al dispositivo): il prefisso D da solo non basta.
        return False

    expected_c1, expected_c2 = compute_complex_checksum(f"{b1}-{b2}-{b3}")
    return c1 == expected_c1 and c2 == expected_c2
