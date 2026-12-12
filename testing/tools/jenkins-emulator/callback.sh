#!/usr/bin/env bash
set -euo pipefail

if [[ -z "${HGSDLC_CALLBACK_TOKEN:-}" ]]; then
  echo 'Set HGSDLC_CALLBACK_TOKEN to the token shown in adapter settings.' >&2
  exit 1
fi

script_dir=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)
cd "$script_dir"

exec env EMULATOR_MODE=callback MODE=success npm start
