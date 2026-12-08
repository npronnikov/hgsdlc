#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
COMPOSE_FILE="${SCRIPT_DIR}/compose.prod.yml"
ENV_FILE="${1:-${SCRIPT_DIR}/.env.prod}"
ROLLBACK_OVERRIDE_FILE=""
ROLLBACK_NEXT_ENV_FILE=""
ROLLBACK_RESTORE_FILE=""
cutover_started=false
restart_current_backend=false

if [ ! -f "${ENV_FILE}" ]; then
  echo "ERROR: env file not found: ${ENV_FILE}" >&2
  exit 1
fi

compose() {
  local env_file="$1"
  shift
  docker compose --env-file "${env_file}" -f "${COMPOSE_FILE}" "$@"
}

get_env_value() {
  local key="$1"
  grep -E "^${key}=" "${ENV_FILE}" | tail -1 | cut -d'=' -f2-
}

save_current_image() {
  local service="$1" container_id="$2" image_id
  if [ -z "${container_id}" ]; then
    return 0
  fi
  if ! image_id="$(docker inspect --format '{{.Image}}' "${container_id}")" \
      || [[ ! "${image_id}" =~ ^sha256:[0-9a-f]{64}$ ]]; then
    echo "ERROR: could not resolve the current ${service} image" >&2
    return 1
  fi
  printf '  %s:\n    image: "%s"\n' "${service}" "${image_id}"
}

restore_service() {
  local service="$1" previous_container="$2" timeout_sec="$3" container_id
  container_id="$(compose "${ENV_FILE}" ps --all -q "${service}")" || return 1
  if [ -z "${previous_container}" ]; then
    if [ -n "${container_id}" ]; then
      compose "${ENV_FILE}" stop "${service}" || return 1
    fi
    return 0
  fi

  if [ "${container_id}" = "${previous_container}" ]; then
    compose "${ENV_FILE}" start "${service}" || return 1
  else
    compose "${ENV_FILE}" -f "${ROLLBACK_RESTORE_FILE}" up -d --no-deps --pull never "${service}" || return 1
  fi
  wait_for_service "${ENV_FILE}" "${service}" "${timeout_sec}"
}

cleanup() {
  if [ "${cutover_started}" = true ]; then
    # A successful rename commits the cutover, including when interrupted just after mv.
    if [ -f "${ROLLBACK_NEXT_ENV_FILE}" ]; then
      echo "==> Restore services from before the rollback"
      if ! restore_service backend "${current_backend_container}" 240; then
        echo "ERROR: could not restore the previous backend" >&2
      fi
      if ! restore_service frontend "${current_frontend_container}" 120; then
        echo "ERROR: could not restore the previous frontend" >&2
      fi
    fi
  elif [ "${restart_current_backend}" = true ]; then
    echo "==> Restart current backend"
    if ! compose "${ENV_FILE}" start backend; then
      echo "ERROR: could not restart the current backend" >&2
    fi
  fi
  rm -f -- "${ROLLBACK_OVERRIDE_FILE}" "${ROLLBACK_NEXT_ENV_FILE}" "${ROLLBACK_RESTORE_FILE}"
}

require_no_ai_clarification_gates() {
  local query="SELECT EXISTS (SELECT 1 FROM gate_instances WHERE gate_kind = 'AI_CLARIFICATION');"
  if [ "${1:-false}" = true ]; then
    query="BEGIN ISOLATION LEVEL READ COMMITTED; LOCK TABLE gate_instances IN SHARE MODE; ${query} COMMIT;"
  fi
  local present
  if ! present="$(compose "${ENV_FILE}" exec -T postgres sh -ec '
    PGCONNECT_TIMEOUT=5 PGOPTIONS="-c statement_timeout=10000" \
      exec psql -X -A -t -q --set=ON_ERROR_STOP=1 \
        --username "$POSTGRES_USER" --dbname "$POSTGRES_DB" --command "$1"
  ' sh "${query}")"; then
    echo "ERROR: could not check PostgreSQL for AI_CLARIFICATION gates" >&2
    return 1
  fi
  case "${present}" in
    f) return 0 ;;
    t) echo "ERROR: rollback backend image lacks AI clarification support, and PostgreSQL contains AI_CLARIFICATION gates" >&2 ;;
    *) echo "ERROR: unexpected result from the AI clarification compatibility check" >&2 ;;
  esac
  return 1
}

wait_for_service() {
  local env_file="$1" service="$2" timeout_sec="$3"
  local started_at
  started_at="$(date +%s)"

  while true; do
    local container_id
    container_id="$(compose "${env_file}" ps --all -q "${service}" 2>/dev/null || true)"
    if [ -z "${container_id}" ]; then
      if [ $(( $(date +%s) - started_at )) -ge "${timeout_sec}" ]; then
        echo "ERROR: service ${service} did not start in time" >&2
        compose "${env_file}" ps || true
        return 1
      fi
      sleep 2
      continue
    fi

    local state health
    state="$(docker inspect --format '{{.State.Status}}' "${container_id}" 2>/dev/null || echo unknown)"
    health="$(docker inspect --format '{{if .State.Health}}{{.State.Health.Status}}{{else}}none{{end}}' "${container_id}" 2>/dev/null || echo unknown)"

    if [ "${state}" = "running" ] && { [ "${health}" = "healthy" ] || [ "${health}" = "none" ]; }; then
      echo "OK: ${service} is ${state}/${health}"
      return 0
    fi

    if [ "${state}" = "exited" ] || [ "${health}" = "unhealthy" ]; then
      echo "ERROR: ${service} is ${state}/${health}" >&2
      compose "${env_file}" logs --no-color --tail=200 "${service}" || true
      return 1
    fi

    if [ $(( $(date +%s) - started_at )) -ge "${timeout_sec}" ]; then
      echo "ERROR: timed out waiting for ${service} (last state: ${state}/${health})" >&2
      compose "${env_file}" logs --no-color --tail=200 "${service}" || true
      return 1
    fi

    sleep 3
  done
}

current_backend="$(get_env_value BACKEND_TAG)"
previous_backend="$(get_env_value BACKEND_PREVIOUS_TAG)"
backend_repository="$(get_env_value BACKEND_IMAGE_REPO)"
current_frontend="$(get_env_value FRONTEND_TAG)"
previous_frontend="$(get_env_value FRONTEND_PREVIOUS_TAG)"

if [ -z "${previous_backend}" ] || [ -z "${previous_frontend}" ]; then
  echo "ERROR: BACKEND_PREVIOUS_TAG and FRONTEND_PREVIOUS_TAG must be set in ${ENV_FILE}" >&2
  exit 1
fi

rollback_backend_image="${backend_repository}:${previous_backend}"
echo "==> Verify rollback backend auth-initialization compatibility"
docker pull "${rollback_backend_image}"
validated_backend_image_id="$(docker image inspect --format '{{.Id}}' "${rollback_backend_image}")"
if [[ ! "${validated_backend_image_id}" =~ ^sha256:[0-9a-f]{64}$ ]]; then
  echo "ERROR: could not resolve an immutable image ID for ${rollback_backend_image}" >&2
  exit 1
fi
auth_initialization_marker="$(
  docker image inspect \
    --format '{{ index .Config.Labels "org.hgsdlc.auth-initialization" }}' \
    "${validated_backend_image_id}" 2>/dev/null || true
)"
if [ "${auth_initialization_marker}" != "explicit-v1" ]; then
  echo "ERROR: rollback backend image does not declare safe auth initialization: ${rollback_backend_image}" >&2
  echo "Refusing rollback because legacy images can recreate known-password seed users." >&2
  exit 1
fi

echo "==> Verify rollback backend AI clarification compatibility"
ai_clarification_marker="$(
  docker image inspect --format '{{ index .Config.Labels "org.hgsdlc.ai-clarification" }}' \
    "${validated_backend_image_id}"
)"
if [ "${ai_clarification_marker}" != "v1" ]; then
  require_no_ai_clarification_gates
fi

trap cleanup EXIT
trap 'exit 130' INT
trap 'exit 143' TERM
ROLLBACK_OVERRIDE_FILE="$(mktemp)"
{
  printf 'services:\n'
  printf '  backend:\n'
  printf '    image: "%s"\n' "${validated_backend_image_id}"
} >"${ROLLBACK_OVERRIDE_FILE}"

ROLLBACK_NEXT_ENV_FILE="$(mktemp "${ENV_FILE}.rollback.XXXXXX")"
awk -v current_backend="${current_backend}" -v previous_backend="${previous_backend}" \
    -v current_frontend="${current_frontend}" -v previous_frontend="${previous_frontend}" '
  /^BACKEND_TAG=/ { print "BACKEND_TAG=" previous_backend; next }
  /^BACKEND_PREVIOUS_TAG=/ { print "BACKEND_PREVIOUS_TAG=" current_backend; next }
  /^FRONTEND_TAG=/ { print "FRONTEND_TAG=" previous_frontend; next }
  /^FRONTEND_PREVIOUS_TAG=/ { print "FRONTEND_PREVIOUS_TAG=" current_frontend; next }
  { print }
' "${ENV_FILE}" >"${ROLLBACK_NEXT_ENV_FILE}"

echo "==> Pull rollback frontend image"
compose "${ROLLBACK_NEXT_ENV_FILE}" pull frontend

current_backend_container="$(compose "${ENV_FILE}" ps -q backend)"
current_frontend_container="$(compose "${ENV_FILE}" ps -q frontend)"
ROLLBACK_RESTORE_FILE="$(mktemp)"
{
  printf 'services:\n'
  save_current_image backend "${current_backend_container}"
  save_current_image frontend "${current_frontend_container}"
} >"${ROLLBACK_RESTORE_FILE}"

if [ "${ai_clarification_marker}" != "v1" ]; then
  if [ -n "${current_backend_container}" ]; then
    restart_current_backend=true
  fi
  # Wait for pending writes after stopping the backend, then read a fresh snapshot.
  compose "${ENV_FILE}" stop backend
  require_no_ai_clarification_gates true
fi

echo "==> Rolling back backend: ${current_backend} -> ${previous_backend}"
echo "==> Rolling back frontend: ${current_frontend} -> ${previous_frontend}"

echo "==> Restart services with rollback tags"
cutover_started=true
compose "${ROLLBACK_NEXT_ENV_FILE}" -f "${ROLLBACK_OVERRIDE_FILE}" up -d --pull never backend frontend

echo "==> Wait for healthchecks"
wait_for_service "${ROLLBACK_NEXT_ENV_FILE}" backend 240
wait_for_service "${ROLLBACK_NEXT_ENV_FILE}" frontend 120
mv -f -- "${ROLLBACK_NEXT_ENV_FILE}" "${ENV_FILE}"

echo "Rollback completed successfully"
compose "${ENV_FILE}" ps
