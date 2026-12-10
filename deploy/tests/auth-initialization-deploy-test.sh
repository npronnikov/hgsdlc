#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
DEPLOY_DIR="$(cd "${SCRIPT_DIR}/.." && pwd)"
PROJECT_DIR="$(cd "${DEPLOY_DIR}/.." && pwd)"

rendered_config="$({
  SPRING_PROFILES_ACTIVE=local \
    HGSDLC_SECRET_STORE_ENCRYPTION_KEY=compose-config-placeholder \
    INITIAL_ADMIN_PASSWORD_FILE="${DEPLOY_DIR}/INSTALL-PROD-VM.md" \
    docker compose \
      --env-file "${DEPLOY_DIR}/.env.prod.example" \
      -f "${DEPLOY_DIR}/compose.prod.yml" \
      -f "${DEPLOY_DIR}/compose.bootstrap.yml" \
      config
})"
base_config="$({
  SPRING_PROFILES_ACTIVE=local \
    HGSDLC_SECRET_STORE_ENCRYPTION_KEY=compose-config-placeholder \
    docker compose \
      --env-file "${DEPLOY_DIR}/.env.prod.example" \
      -f "${DEPLOY_DIR}/compose.prod.yml" \
      config
})"

if ! grep -q 'SPRING_PROFILES_ACTIVE: prod' <<<"${rendered_config}"; then
  echo "production compose must force the prod Spring profile" >&2
  exit 1
fi
if ! grep -q 'HGSDLC_APPLICATION_ROLE: standalone' <<<"${rendered_config}" ||
   ! grep -q 'HGSDLC_WORKER_WORKSPACE_ROOT: /tmp/workspace' <<<"${rendered_config}" ||
   ! grep -q 'HGSDLC_WORKER_WORKSPACE_VOLUME_ID:' <<<"${rendered_config}" ||
   ! grep -Eq 'stop_grace_period: (1m0s|60s)' <<<"${rendered_config}"; then
  echo "production compose must configure the standalone worker and its mounted workspace" >&2
  exit 1
fi
if ! grep -q 'AUTH_INITIALIZATION_MODE: bootstrap' <<<"${rendered_config}"; then
  echo "production compose must force bootstrap initialization" >&2
  exit 1
fi
if grep -q 'INITIAL_ADMIN_' <<<"${base_config}" || grep -q 'initial_admin_password' <<<"${base_config}"; then
  echo "base production compose must not retain initial-admin credentials or mounts" >&2
  exit 1
fi

tmp_dir="$(mktemp -d)"
trap 'rm -rf "${tmp_dir}"' EXIT

cp "${DEPLOY_DIR}/.env.prod.example" "${tmp_dir}/original.env"
sed -i.bak \
  -e 's/^BACKEND_TAG=.*/BACKEND_TAG=new-safe/' \
  -e 's/^BACKEND_PREVIOUS_TAG=.*/BACKEND_PREVIOUS_TAG=legacy-unsafe/' \
  -e 's/^FRONTEND_TAG=.*/FRONTEND_TAG=new/' \
  -e 's/^FRONTEND_PREVIOUS_TAG=.*/FRONTEND_PREVIOUS_TAG=old/' \
  "${tmp_dir}/original.env"

mkdir -p "${tmp_dir}/bin"
cat >"${tmp_dir}/bin/docker" <<'EOF'
#!/usr/bin/env bash
printf '%s | backend-image=%s\n' "$*" "${BACKEND_IMAGE:-}" >>"${FAKE_DOCKER_LOG}"
if [ "${1:-}" = "pull" ]; then
  exit 0
fi
if [ "${1:-}" = "image" ] && [ "${2:-}" = "inspect" ]; then
  if [[ "${4:-}" == *'.Id'* ]]; then
    printf 'sha256:%064d\n' 0
  elif [[ "${4:-}" == *'org.hgsdlc.ai-clarification'* ]]; then
    echo "${FAKE_AI_CLARIFICATION_LABEL:-}"
  else
    echo "${FAKE_AUTH_INITIALIZATION_LABEL:-legacy}"
  fi
  exit 0
fi
if [ "${1:-}" = "inspect" ]; then
  if [ "${3:-}" = '{{.Image}}' ]; then
    case "${4:-}" in
      backend-container) printf 'sha256:%064d\n' 1 ;;
      frontend-container) printf 'sha256:%064d\n' 2 ;;
      *) exit 42 ;;
    esac
  elif [[ "${3:-}" == *State.Status* ]]; then
    echo running
  elif [[ "${4:-}" == *-rollback-container ]] && ! cmp -s "${FAKE_ORIGINAL_ENV}" "${FAKE_ROLLBACK_ENV}"; then
    echo unhealthy
  elif [ "${4:-}" = frontend-rollback-container ] && [ "${FAKE_CUTOVER_FAILURE:-}" = unhealthy ]; then
    echo unhealthy
  else
    echo healthy
  fi
  exit 0
fi
if [ "${1:-}" = "compose" ]; then
  for ((i = 1; i <= $#; i++)); do
    if [ "${!i}" = "-f" ]; then
      next=$((i + 1))
      compose_file="${!next}"
      if grep -q 'sha256:0000000000000000000000000000000000000000000000000000000000000000' \
          "${compose_file}" 2>/dev/null; then
        echo 'validated-image-override=sha256:0000000000000000000000000000000000000000000000000000000000000000' \
          >>"${FAKE_DOCKER_LOG}"
      fi
    fi
  done
  if [[ " $* " == *" exec -T postgres "* ]]; then
    if [[ "$*" != *"WHERE gate_kind = 'AI_CLARIFICATION'"* ]]; then
      exit 42
    fi
    if [ -f "${FAKE_DOCKER_LOG}.backend-stopped" ]; then
      if [[ "$*" != *"LOCK TABLE gate_instances IN SHARE MODE"* ]]; then
        exit 42
      fi
      result="${FAKE_GATE_QUERY_AFTER_STOP:-f}"
    else
      result="${FAKE_GATE_QUERY:-f}"
    fi
    if [ "${result}" = error ]; then
      exit 1
    fi
    echo "${result}"
  elif [[ " $* " == *" pull frontend "* ]]; then
    if ! grep -qx 'FRONTEND_TAG=old' "$3"; then
      exit 42
    fi
  elif [[ " $* " == *" stop backend "* ]]; then
    : >"${FAKE_DOCKER_LOG}.backend-stopped"
  elif [[ " $* " == *" start "* ]]; then
    service="${!#}"
    if [ -f "${FAKE_DOCKER_LOG}.${service}-replaced" ]; then
      exit 42
    fi
    rm -f "${FAKE_DOCKER_LOG}.backend-stopped"
  elif [[ " $* " == *" up -d --no-deps --pull never "* ]]; then
    service="${!#}"
    case "${service}" in
      backend) image_id="$(printf 'sha256:%064d' 1)" ;;
      frontend) image_id="$(printf 'sha256:%064d' 2)" ;;
      *) exit 42 ;;
    esac
    if ! cmp -s "$3" "${FAKE_ORIGINAL_ENV}" || ! grep -Fq "image: \"${image_id}\"" "${compose_file}"; then
      exit 42
    fi
    rm -f "${FAKE_DOCKER_LOG}.${service}-replaced"
    if [ "${service}" = backend ]; then
      rm -f "${FAKE_DOCKER_LOG}.backend-stopped"
    fi
  elif [[ " $* " == *" up -d --pull never backend frontend "* ]]; then
    if ! cmp -s "${FAKE_ROLLBACK_ENV}" "${FAKE_ORIGINAL_ENV}" || ! grep -qx 'BACKEND_TAG=legacy-unsafe' "$3"; then
      exit 42
    fi
    if [ "${FAKE_CUTOVER_FAILURE:-}" = before ]; then
      echo 'test: compose up failed before replacing containers' >&2
      exit 52
    fi
    : >"${FAKE_DOCKER_LOG}.backend-replaced"
    rm -f "${FAKE_DOCKER_LOG}.backend-stopped"
    if [ "${FAKE_CUTOVER_FAILURE:-}" = partial ]; then
      echo 'test: compose up failed after replacing backend' >&2
      exit 53
    fi
    : >"${FAKE_DOCKER_LOG}.frontend-replaced"
  elif [[ " $* " == *" ps -q "* || " $* " == *" ps --all -q "* ]]; then
    service="${!#}"
    if [ -f "${FAKE_DOCKER_LOG}.${service}-replaced" ]; then
      echo "${service}-rollback-container"
    else
      echo "${service}-container"
    fi
  fi
  exit 0
fi
exit 42
EOF
chmod +x "${tmp_dir}/bin/docker"

docker_log="${tmp_dir}/docker.log"
rollback_env="${tmp_dir}/rollback.env"

run_rollback() {
  cp "${tmp_dir}/original.env" "${rollback_env}"
  : >"${docker_log}"
  rm -f "${docker_log}.backend-stopped" "${docker_log}.backend-replaced" "${docker_log}.frontend-replaced"
  env PATH="${tmp_dir}/bin:${PATH}" FAKE_DOCKER_LOG="${docker_log}" "$@" \
    FAKE_ORIGINAL_ENV="${tmp_dir}/original.env" FAKE_ROLLBACK_ENV="${rollback_env}" \
    "${DEPLOY_DIR}/rollback.sh" "${rollback_env}"
}

assert_refused() {
  local reason="$1" output
  shift
  if output="$(run_rollback "$@" 2>&1)" || ! grep -Fq "${reason}" <<<"${output}"; then
    echo "rollback must refuse and report: ${reason}" >&2
    echo "${output}" >&2
    exit 1
  fi
  if ! cmp -s "${tmp_dir}/original.env" "${rollback_env}" || grep -q ' up -d ' "${docker_log}"; then
    echo "rejected rollback must leave tags and the running image in place" >&2
    exit 1
  fi
}

assert_switched_images() {
  if ! grep -qx 'BACKEND_TAG=legacy-unsafe' "${rollback_env}" \
      || ! grep -qx 'BACKEND_PREVIOUS_TAG=new-safe' "${rollback_env}" \
      || ! grep -qx 'FRONTEND_TAG=old' "${rollback_env}" \
      || ! grep -qx 'FRONTEND_PREVIOUS_TAG=new' "${rollback_env}"; then
    echo "safe rollback must exchange the current and previous tags" >&2
    exit 1
  fi
  if grep -q 'compose .*pull backend' "${docker_log}" \
      || ! grep -q 'compose .*up -d --pull never backend frontend' "${docker_log}" \
      || ! grep -q 'validated-image-override=sha256:0000000000000000000000000000000000000000000000000000000000000000' \
        "${docker_log}"; then
    echo "rollback must deploy the immutable backend image ID that was validated" >&2
    exit 1
  fi
}

assert_backend_was_not_stopped() {
  if grep -q ' stop backend ' "${docker_log}"; then
    echo "rollback stopped the backend before it was necessary" >&2
    exit 1
  fi
}

assert_backend_was_restored() {
  if ! grep -q ' stop backend ' "${docker_log}" || ! grep -q ' start backend ' "${docker_log}" \
      || [ -f "${docker_log}.backend-stopped" ]; then
    echo "rollback must restart the original backend container" >&2
    exit 1
  fi
}

assert_recovered_cutover() {
  local reason="$1" expected_status="$2" output status=0
  shift 2
  output="$(run_rollback "$@" 2>&1)" || status=$?
  if [ "${status}" -ne "${expected_status}" ] || ! grep -Fq "${reason}" <<<"${output}"; then
    echo "rollback must report the cutover failure: ${reason}" >&2
    echo "${output}" >&2
    exit 1
  fi
  if ! cmp -s "${tmp_dir}/original.env" "${rollback_env}" \
      || [ -f "${docker_log}.backend-stopped" ] || [ -f "${docker_log}.backend-replaced" ] \
      || [ -f "${docker_log}.frontend-replaced" ]; then
    echo "failed cutover must restore the original services and keep the original tags" >&2
    echo "${output}" >&2
    exit 1
  fi
}

assert_refused 'does not declare safe auth initialization' \
  FAKE_AUTH_INITIALIZATION_LABEL=legacy FAKE_AI_CLARIFICATION_LABEL=v1

run_rollback FAKE_AUTH_INITIALIZATION_LABEL=explicit-v1 FAKE_AI_CLARIFICATION_LABEL=v1 FAKE_GATE_QUERY=error >/dev/null
assert_switched_images
assert_backend_was_not_stopped
if grep -q ' exec -T postgres ' "${docker_log}" \
    || ! grep -q 'org.hgsdlc.ai-clarification.*sha256:0000000000000000000000000000000000000000000000000000000000000000' \
      "${docker_log}"; then
  echo "rollback must read the compatibility marker from the pinned image and skip the database check" >&2
  exit 1
fi

assert_refused 'PostgreSQL contains AI_CLARIFICATION gates' \
  FAKE_AUTH_INITIALIZATION_LABEL=explicit-v1 FAKE_AI_CLARIFICATION_LABEL= FAKE_GATE_QUERY=t
assert_backend_was_not_stopped

assert_refused 'could not check PostgreSQL for AI_CLARIFICATION gates' \
  FAKE_AUTH_INITIALIZATION_LABEL=explicit-v1 FAKE_AI_CLARIFICATION_LABEL= FAKE_GATE_QUERY=error
assert_backend_was_not_stopped

assert_refused 'unexpected result from the AI clarification compatibility check' \
  FAKE_AUTH_INITIALIZATION_LABEL=explicit-v1 FAKE_AI_CLARIFICATION_LABEL= FAKE_GATE_QUERY=unexpected
assert_backend_was_not_stopped

run_rollback FAKE_AUTH_INITIALIZATION_LABEL=explicit-v1 FAKE_AI_CLARIFICATION_LABEL= \
  FAKE_GATE_QUERY=f FAKE_GATE_QUERY_AFTER_STOP=f >/dev/null
assert_switched_images
if [ "$(grep -c ' exec -T postgres ' "${docker_log}")" -ne 2 ] \
    || ! grep -q ' stop backend ' "${docker_log}" || grep -q ' start backend ' "${docker_log}"; then
  echo "rollback without a compatibility marker needs a second check with the backend stopped" >&2
  exit 1
fi

assert_refused 'PostgreSQL contains AI_CLARIFICATION gates' \
  FAKE_AUTH_INITIALIZATION_LABEL=explicit-v1 FAKE_AI_CLARIFICATION_LABEL= FAKE_GATE_QUERY=f FAKE_GATE_QUERY_AFTER_STOP=t
assert_backend_was_restored

assert_refused 'could not check PostgreSQL for AI_CLARIFICATION gates' \
  FAKE_AUTH_INITIALIZATION_LABEL=explicit-v1 FAKE_AI_CLARIFICATION_LABEL= FAKE_GATE_QUERY=f FAKE_GATE_QUERY_AFTER_STOP=error
assert_backend_was_restored

assert_recovered_cutover 'compose up failed before replacing containers' 52 \
  FAKE_AUTH_INITIALIZATION_LABEL=explicit-v1 FAKE_AI_CLARIFICATION_LABEL= FAKE_CUTOVER_FAILURE=before
assert_backend_was_restored

assert_recovered_cutover 'compose up failed after replacing backend' 53 \
  FAKE_AUTH_INITIALIZATION_LABEL=explicit-v1 FAKE_AI_CLARIFICATION_LABEL= FAKE_CUTOVER_FAILURE=partial

assert_recovered_cutover 'ERROR: frontend is running/unhealthy' 1 \
  FAKE_AUTH_INITIALIZATION_LABEL=explicit-v1 FAKE_AI_CLARIFICATION_LABEL=v1 FAKE_CUTOVER_FAILURE=unhealthy

echo "auth initialization and AI clarification rollback checks passed"
