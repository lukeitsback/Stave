#!/usr/bin/env bash
set -Eeuo pipefail

STAGING_DIR="${1:-}"
INSTALL_DIR="/opt/spotify-backend"
SERVICE_NAME="spotify-backend"

if [[ "${EUID}" -ne 0 ]]; then
    echo "Esegui questo script con sudo." >&2
    exit 2
fi
if [[ -z "${STAGING_DIR}" || ! -d "${STAGING_DIR}" ]]; then
    echo "Cartella di staging mancante o non valida: ${STAGING_DIR}" >&2
    exit 2
fi
for required_file in main.py requirements.txt; do
    if [[ ! -s "${STAGING_DIR}/${required_file}" ]]; then
        echo "File mancante nello staging: ${required_file}" >&2
        exit 2
    fi
done
if [[ ! -x "${INSTALL_DIR}/venv/bin/python" ]]; then
    echo "Virtualenv del backend non trovato." >&2
    exit 2
fi

PYTHON="${INSTALL_DIR}/venv/bin/python"
BACKUP_ROOT="${INSTALL_DIR}/backups"
BACKUP_DIR="${BACKUP_ROOT}/$(date +%Y%m%d-%H%M%S)"
ROLLBACK_READY=0

rollback() {
    local exit_code=$?
    trap - ERR
    if [[ "${ROLLBACK_READY}" -eq 1 ]]; then
        echo "Aggiornamento fallito: ripristino il backend precedente..." >&2
        install -m 644 "${BACKUP_DIR}/main.py" "${INSTALL_DIR}/main.py"
        install -m 644 "${BACKUP_DIR}/requirements.txt" "${INSTALL_DIR}/requirements.txt"
        systemctl restart "${SERVICE_NAME}" || true
    fi
    exit "${exit_code}"
}
trap rollback ERR

echo "Controllo sintassi e dipendenze..."
"${PYTHON}" -m py_compile "${STAGING_DIR}/main.py"
"${PYTHON}" -m pip check

echo "Creo il backup in ${BACKUP_DIR}..."
install -d -m 755 "${BACKUP_DIR}"
install -m 644 "${INSTALL_DIR}/main.py" "${BACKUP_DIR}/main.py"
install -m 644 "${INSTALL_DIR}/requirements.txt" "${BACKUP_DIR}/requirements.txt"
"${PYTHON}" -m pip freeze > "${BACKUP_DIR}/pip-freeze.txt"

echo "Installo i nuovi file..."
install -m 644 "${STAGING_DIR}/main.py" "${INSTALL_DIR}/main.py"
install -m 644 "${STAGING_DIR}/requirements.txt" "${INSTALL_DIR}/requirements.txt"
ROLLBACK_READY=1

echo "Riavvio ${SERVICE_NAME}..."
systemctl restart "${SERVICE_NAME}"

service_ready=0
for _ in $(seq 1 20); do
    if systemctl is-active --quiet "${SERVICE_NAME}" \
        && curl -fsS --max-time 3 http://127.0.0.1:8000/ >/dev/null; then
        service_ready=1
        break
    fi
    sleep 1
done
if [[ "${service_ready}" -ne 1 ]]; then
    echo "Il servizio non ha superato il controllo di avvio." >&2
    journalctl -u "${SERVICE_NAME}" -n 40 --no-pager >&2 || true
    false
fi

ROLLBACK_READY=0
trap - ERR
echo "DEPLOY_OK"
echo "BACKUP=${BACKUP_DIR}"
sha256sum "${INSTALL_DIR}/main.py"
systemctl is-active "${SERVICE_NAME}"
