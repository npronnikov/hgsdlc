#!/usr/bin/env bash
set -euo pipefail

usage() {
  cat <<'USAGE'
Usage: migrate-single-repo-workspaces-to-container.sh --workspace-root PATH [--run-id UUID] [--limit N] [--apply]

Default mode is dry-run. Pass --apply to move files.
USAGE
}

WORKSPACE_ROOT=""
RUN_ID=""
LIMIT=""
APPLY=false

while [[ $# -gt 0 ]]; do
  case "$1" in
    --workspace-root)
      WORKSPACE_ROOT="${2:-}"
      shift 2
      ;;
    --run-id)
      RUN_ID="${2:-}"
      shift 2
      ;;
    --limit)
      LIMIT="${2:-}"
      shift 2
      ;;
    --apply)
      APPLY=true
      shift
      ;;
    --help)
      usage
      exit 0
      ;;
    *)
      echo "Unknown option: $1" >&2
      usage >&2
      exit 2
      ;;
  esac
done

if [[ -z "$WORKSPACE_ROOT" ]]; then
  echo "--workspace-root is required" >&2
  usage >&2
  exit 2
fi

if [[ ! -d "$WORKSPACE_ROOT" ]]; then
  echo "workspace root does not exist: $WORKSPACE_ROOT" >&2
  exit 1
fi

json_escape() {
  printf '%s' "$1" | sed 's/\\/\\\\/g; s/"/\\"/g'
}

is_candidate() {
  local run_root="$1"
  [[ -d "$run_root/.git" && ! -d "$run_root/main/.git" ]]
}

is_ambiguous() {
  local run_root="$1"
  [[ -d "$run_root/.git" && -d "$run_root/main/.git" ]]
}

candidate_roots=()
if [[ -n "$RUN_ID" ]]; then
  candidate_roots+=("$WORKSPACE_ROOT/$RUN_ID")
else
  while IFS= read -r -d '' path; do
    candidate_roots+=("$path")
  done < <(find "$WORKSPACE_ROOT" -mindepth 1 -maxdepth 1 -type d -print0 | sort -z)
fi

processed=0
for run_root in "${candidate_roots[@]}"; do
  [[ -d "$run_root" ]] || continue
  if is_ambiguous "$run_root"; then
    echo "Refusing $run_root: both root .git and main/.git exist" >&2
    exit 1
  fi
  if [[ -d "$run_root/main" && ! -d "$run_root/main/.git" ]]; then
    echo "Refusing $run_root: main path already exists" >&2
    exit 1
  fi
  if ! is_candidate "$run_root"; then
    continue
  fi
  if [[ -n "$LIMIT" && "$processed" -ge "$LIMIT" ]]; then
    break
  fi
  processed=$((processed + 1))
  if [[ "$APPLY" != true ]]; then
    echo "DRY RUN: would migrate $run_root"
    continue
  fi

  staging="$run_root/.phase0-migration-main"
  if [[ -e "$staging" ]]; then
    echo "Refusing $run_root: staging path already exists" >&2
    exit 1
  fi

  mkdir -p "$run_root/.hgsdlc/migrations"
  mkdir "$staging"

  while IFS= read -r -d '' entry; do
    name="$(basename "$entry")"
    case "$name" in
      .hgsdlc|.phase0-migration-main|main)
        continue
        ;;
    esac
    mv "$entry" "$staging/$name"
  done < <(find "$run_root" -mindepth 1 -maxdepth 1 -print0)

  mv "$staging" "$run_root/main"

  manifest="$run_root/.hgsdlc/migrations/phase-0-container-layout.json"
  started_at="$(date -u +"%Y-%m-%dT%H:%M:%SZ")"
  escaped_root="$(json_escape "$(cd "$run_root" && pwd)")"
  cat > "$manifest" <<JSON
{
  "version": 1,
  "migration": "phase-0-container-layout",
  "run_root": "$escaped_root",
  "started_at": "$started_at",
  "mode": "apply",
  "actions": [
    {"action": "mkdir", "path": "main"},
    {"action": "move", "from": ".git", "to": "main/.git"}
  ]
}
JSON
  echo "Migrated $run_root"
done

if [[ "$APPLY" != true && "$processed" -eq 0 ]]; then
  echo "DRY RUN: no candidate workspaces"
fi
