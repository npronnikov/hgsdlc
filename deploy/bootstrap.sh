#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ENV_FILE="${1:-${SCRIPT_DIR}/.env.prod}"

echo "==> First start with the initial-admin secret mounted"
"${SCRIPT_DIR}/deploy.sh" "${ENV_FILE}" "${SCRIPT_DIR}/compose.bootstrap.yml"

echo "==> Recreate services without the bootstrap secret"
"${SCRIPT_DIR}/deploy.sh" "${ENV_FILE}"

echo "Initial administrator bootstrap completed; the password secret file can now be removed."
