#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
DEPLOY_DIR="$(cd "${SCRIPT_DIR}/.." && pwd)"
PROJECT_DIR="$(cd "${DEPLOY_DIR}/.." && pwd)"

rendered_config="$({
  SPRING_PROFILES_ACTIVE=local \
    INITIAL_ADMIN_PASSWORD_FILE="${DEPLOY_DIR}/INSTALL-PROD-VM.md" \
    docker compose \
      --env-file "${DEPLOY_DIR}/.env.prod.example" \
      -f "${DEPLOY_DIR}/compose.prod.yml" \
      -f "${DEPLOY_DIR}/compose.bootstrap.yml" \
      config
})"
base_config="$({
  SPRING_PROFILES_ACTIVE=local \
    docker compose \
      --env-file "${DEPLOY_DIR}/.env.prod.example" \
      -f "${DEPLOY_DIR}/compose.prod.yml" \
      config
})"

if ! grep -q 'SPRING_PROFILES_ACTIVE: prod' <<<"${rendered_config}"; then
  echo "production compose must force the prod Spring profile" >&2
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

cp "${DEPLOY_DIR}/.env.prod.example" "${tmp_dir}/rollback.env"
sed -i.bak \
  -e 's/^BACKEND_TAG=.*/BACKEND_TAG=new-safe/' \
  -e 's/^BACKEND_PREVIOUS_TAG=.*/BACKEND_PREVIOUS_TAG=legacy-unsafe/' \
  -e 's/^FRONTEND_TAG=.*/FRONTEND_TAG=new/' \
  -e 's/^FRONTEND_PREVIOUS_TAG=.*/FRONTEND_PREVIOUS_TAG=old/' \
  "${tmp_dir}/rollback.env"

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
  else
    echo "${FAKE_AUTH_INITIALIZATION_LABEL:-legacy}"
  fi
  exit 0
fi
if [ "${1:-}" = "inspect" ]; then
  if [[ "${3:-}" == *State.Status* ]]; then
    echo running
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
  if [[ " $* " == *" ps -q backend "* ]]; then
    echo backend-container
  elif [[ " $* " == *" ps -q frontend "* ]]; then
    echo frontend-container
  fi
  exit 0
fi
exit 42
EOF
chmod +x "${tmp_dir}/bin/docker"

set +e
rollback_output="$(
  FAKE_DOCKER_LOG="${tmp_dir}/docker.log" \
    PATH="${tmp_dir}/bin:${PATH}" \
    "${DEPLOY_DIR}/rollback.sh" "${tmp_dir}/rollback.env" 2>&1
)"
rollback_status=$?
set -e

if [ "${rollback_status}" -eq 0 ]; then
  echo "rollback to an image without the auth-initialization marker must fail" >&2
  exit 1
fi
if ! grep -q 'does not declare safe auth initialization' <<<"${rollback_output}"; then
  echo "rollback must explain why the backend image was rejected" >&2
  exit 1
fi
if ! grep -q '^BACKEND_TAG=new-safe$' "${tmp_dir}/rollback.env"; then
  echo "rejected rollback must not mutate deployment tags" >&2
  exit 1
fi

FAKE_AUTH_INITIALIZATION_LABEL=explicit-v1 \
  FAKE_DOCKER_LOG="${tmp_dir}/docker.log" \
  PATH="${tmp_dir}/bin:${PATH}" \
  "${DEPLOY_DIR}/rollback.sh" "${tmp_dir}/rollback.env" >/dev/null

if ! grep -q '^BACKEND_TAG=legacy-unsafe$' "${tmp_dir}/rollback.env"; then
  echo "safe rollback must activate the previous backend tag" >&2
  exit 1
fi
if ! grep -q '^BACKEND_PREVIOUS_TAG=new-safe$' "${tmp_dir}/rollback.env"; then
  echo "safe rollback must retain the replaced backend tag" >&2
  exit 1
fi
if grep -q 'compose .*pull backend' "${tmp_dir}/docker.log"; then
  echo "rollback must not pull the backend tag again after validation" >&2
  exit 1
fi
if ! grep -q 'compose .*up -d --pull never backend frontend' "${tmp_dir}/docker.log" \
    || ! grep -q 'validated-image-override=sha256:0000000000000000000000000000000000000000000000000000000000000000' \
      "${tmp_dir}/docker.log"; then
  echo "rollback must deploy the immutable backend image ID that was validated" >&2
  exit 1
fi

echo "auth initialization deployment checks passed"
