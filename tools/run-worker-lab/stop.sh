#!/usr/bin/env bash
set -euo pipefail

cd -- "$(dirname -- "${BASH_SOURCE[0]}")"
source runtime/wsl-scope.sh
export COMPOSE_PROJECT_NAME="${COMPOSE_PROJECT_NAME:-run-worker-lab-runtime}"

if lab_is_wsl; then
  lab_wsl_stop_scope
fi

# Compose requires these values for interpolation when removing a container.
LAB_DB_PASSWORD=unused LAB_OBSERVER_PASSWORD=unused \
  exec docker compose rm --stop --force postgres
