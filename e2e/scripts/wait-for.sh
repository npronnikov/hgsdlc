#!/usr/bin/env bash
# Usage: wait-for.sh <url> [timeout_seconds]
set -euo pipefail
url="$1"
timeout="${2:-120}"
elapsed=0
until code=$(curl -s -o /dev/null -w '%{http_code}' "$url" 2>/dev/null) && [ "$code" != "000" ]; do
  if [ "$elapsed" -ge "$timeout" ]; then
    echo "Timeout waiting for $url after ${timeout}s (last code: ${code:-none})" >&2
    exit 1
  fi
  sleep 2
  elapsed=$((elapsed + 2))
done
echo "$url is up (HTTP $code) after ${elapsed}s"
