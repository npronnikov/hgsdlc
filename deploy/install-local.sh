#!/usr/bin/env bash
set -euo pipefail

usage() {
  cat <<EOF
Usage: $0 {kubernetes|compose} STATE_DIRECTORY [--skip-build]

Install the local split stack on Docker Desktop and import the Qwen catalog.
Use a new private state directory for each empty database. Keep it with the
database for retries and to retrieve test_admin and test_configurator passwords.
Set QWEN_SETTINGS_FILE before the first run to configure a model provider.
The installer sets the per-worker ACP, Assistant and benchmark limits to 8 / 3 / 2.
EOF
}

if [[ ${1:-} == --help ]]; then
  usage
  exit
fi
[[ $# == 2 || ($# == 3 && $3 == --skip-build) ]] || { usage >&2; exit 2; }
mode=$1
[[ "$mode" == kubernetes || "$mode" == compose ]] || { usage >&2; exit 2; }

umask 077
mkdir -p -- "$2"
state_dir=$(cd -- "$2" && pwd -P)
chmod 700 "$state_dir"
cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.."

revision=$(git rev-parse HEAD)
repo_url=https://gitverse.ru/sber/hgsdlc-catalog
catalog_branch=qwen
admin_user=test_admin
configurator_user=test_configurator
frontend_port=${FRONTEND_PORT:-18080}
if [[ "$mode" == compose ]]; then
  frontend_port=${FRONTEND_PORT:-18081}
fi
base_url=http://127.0.0.1:$frontend_port
session_dir=$(mktemp -d "$state_dir/session.XXXXXX")
port_forward_pid=

cleanup() {
  if [[ -n "$port_forward_pid" ]]; then
    kill "$port_forward_pid" 2>/dev/null || true
    wait "$port_forward_pid" 2>/dev/null || true
  fi
  rm -r -- "$session_dir"
}
trap cleanup EXIT
trap 'exit 130' INT
trap 'exit 143' TERM

dock() { docker --context desktop-linux "$@"; }
kube() { kubectl --context docker-desktop "$@"; }
app_kube() { kube -n hgsdlc "$@"; }
compose() {
  dock compose -p hgsdlc-split --env-file "$state_dir/.env" -f deploy/compose.split.yaml "$@"
}

request() {
  curl --fail-with-body --silent --show-error --max-time 120 "$@"
}

login() {
  jq -nc --arg user "$1" --rawfile password "$state_dir/$1.password" \
    '{username: $user, password: $password}' |
    request -H 'Content-Type: application/json' --data-binary @- "$base_url/api/auth/login" |
    jq -er '(.data // .).token | select(length > 0) | "Authorization: Bearer " + .' > "$2"
}

api() {
  local path=$1
  shift
  request -H "@$session_dir/admin-header" "$base_url/api$path" "$@"
}

wait_for_frontend() {
  local deadline=$((SECONDS + 45))
  until curl -fsS --max-time 2 "$base_url/api/auth/config" >/dev/null 2>&1; do
    if (( SECONDS >= deadline )); then
      echo "Frontend API is unavailable at $base_url" >&2
      return 1
    fi
    sleep 1
  done
}

forward_frontend() {
  local port deadline=$((SECONDS + 20))
  local log="$session_dir/port-forward.log"
  kubectl --context docker-desktop -n hgsdlc port-forward --address 127.0.0.1 svc/frontend :80 > "$log" 2>&1 &
  port_forward_pid=$!
  while true; do
    port=$(sed -n 's/^Forwarding from 127\.0\.0\.1:\([0-9][0-9]*\) -> .*/\1/p' "$log")
    if [[ -n "$port" ]]; then
      base_url=http://127.0.0.1:$port
      return
    fi
    if (( SECONDS >= deadline )) || ! kill -0 "$port_forward_pid" 2>/dev/null; then
      cat "$log" >&2
      echo 'Kubernetes frontend port-forward failed' >&2
      return 1
    fi
    sleep 1
  done
}

prepare_config() {
  if [[ ! -s "$state_dir/db.password" ]]; then
    printf '%s' "$(openssl rand -hex 24)" > "$state_dir/db.password"
  fi
  if [[ "$mode" == kubernetes && ! -s "$state_dir/worker-db.password" ]]; then
    printf '%s' "$(openssl rand -hex 24)" > "$state_dir/worker-db.password"
  fi
  if [[ ! -s "$state_dir/encryption-key" ]]; then
    printf '%s' "$(openssl rand -base64 32)" > "$state_dir/encryption-key"
  fi
  if [[ ! -s "$state_dir/workspace-id" ]]; then
    uuidgen | tr '[:upper:]' '[:lower:]' > "$state_dir/workspace-id"
  fi
  local user
  for user in "$admin_user" "$configurator_user"; do
    if [[ ! -s "$state_dir/$user.password" ]]; then
      printf '%s' "$(openssl rand -hex 12)" > "$state_dir/$user.password"
    fi
  done
  if [[ ! -f "$state_dir/qwen-settings.json" ]]; then
    cp -- "${QWEN_SETTINGS_FILE:-/dev/null}" "$state_dir/qwen-settings.json"
    if [[ ! -s "$state_dir/qwen-settings.json" ]]; then
      printf '{}\n' > "$state_dir/qwen-settings.json"
    fi
  fi
  jq -e 'type == "object"' "$state_dir/qwen-settings.json" >/dev/null
  # Compose bind mounts are read by UID 10001. The parent stays private on the host.
  chmod 644 "$state_dir/qwen-settings.json"
  export HGSDLC_BUILD_COMMIT="$revision" HGSDLC_IMAGE_TAG="$revision" HGSDLC_WORKER_IMAGE_TAG="$revision"
  cat > "$state_dir/.env" <<EOF
HGSDLC_BUILD_COMMIT=$revision
HGSDLC_IMAGE_TAG=$revision
POSTGRES_USER=hgsdlc
POSTGRES_DB=hgsdlc
POSTGRES_PASSWORD=$(<"$state_dir/db.password")
HGSDLC_SECRET_STORE_ENCRYPTION_KEY=$(<"$state_dir/encryption-key")
HGSDLC_WORKER_WORKSPACE_VOLUME_ID=$(<"$state_dir/workspace-id")
FRONTEND_PORT=$frontend_port
QWEN_SETTINGS_FILE='$state_dir/qwen-settings.json'
INITIAL_ADMIN_USERNAME=$admin_user
INITIAL_ADMIN_PASSWORD_FILE='$session_dir/bootstrap-password'
EOF
  export FRONTEND_PORT="$frontend_port" QWEN_SETTINGS_FILE="$state_dir/qwen-settings.json"
}

apply_kubernetes() {
  kube kustomize "$1" |
    sed -e "s|image: hgsdlc-worker-v2/api-runtime:dev|image: hgsdlc-worker-v2/api-runtime:$revision|" \
      -e "s|image: hgsdlc-worker-v2/worker-runtime:dev|image: hgsdlc-worker-v2/worker-runtime:$revision|" \
      -e "s|image: hgsdlc-worker-v2/frontend:dev|image: hgsdlc-worker-v2/frontend-kubernetes:$revision|" |
    kube apply -f -
}

kube_secret() {
  app_kube create secret generic "$@" --dry-run=client -o yaml | app_kube apply -f -
}

install_kubernetes() {
  local platform image
  platform=linux/$(kube get node desktop-control-plane -o jsonpath='{.status.nodeInfo.architecture}')
  for image in api-runtime worker-runtime frontend-kubernetes; do
    dock image save --platform "$platform" "hgsdlc-worker-v2/$image:$revision" |
      dock exec -i desktop-control-plane ctr --namespace k8s.io images import --platform "$platform" -
  done
  echo "Kubernetes images imported in $((SECONDS - deploy_start)) s"
  kube apply -f deploy/k8s/namespace.yaml
  kube_secret hgsdlc-postgres --from-literal=username=hgsdlc --from-file=password="$state_dir/db.password"
  kube_secret hgsdlc-runtime --from-file=encryption-key="$state_dir/encryption-key"
  kube_secret hgsdlc-qwen --from-file=settings.json="$state_dir/qwen-settings.json"
  app_kube create configmap hgsdlc-worker-volume --from-literal=workspace-volume-id="$(<"$state_dir/workspace-id")" \
    --dry-run=client -o yaml | app_kube apply -f -
  kube apply -f deploy/k8s/stand-storage.yaml -f deploy/k8s/stand-postgres.yaml
  app_kube rollout status statefulset/postgres --timeout=180s
  if [[ ! -f "$state_dir/bootstrap-complete" ]]; then
    kube_secret hgsdlc-initial-admin --from-literal=username="$admin_user" \
      --from-file=password="$state_dir/$admin_user.password"
    apply_kubernetes deploy/k8s-bootstrap
  fi
  app_kube rollout status deployment/frontend --timeout=180s
  app_kube rollout status deployment/hgsdlc-api --timeout=240s
  bash deploy/k8s/provision-worker-postgres.sh docker-desktop hgsdlc "$state_dir/worker-db.password"
  forward_frontend
  wait_for_frontend
  login "$admin_user" "$session_dir/admin-header"
  apply_kubernetes deploy/k8s
  app_kube rollout status deployment/hgsdlc-api --timeout=240s
  if [[ ! -f "$state_dir/bootstrap-complete" ]]; then
    app_kube delete secret hgsdlc-initial-admin
    touch "$state_dir/bootstrap-complete"
  fi
  app_kube rollout status statefulset/hgsdlc-worker --timeout=240s
}

install_compose() {
  if [[ ! -f "$state_dir/bootstrap-complete" ]]; then
    cp -- "$state_dir/$admin_user.password" "$session_dir/bootstrap-password"
    chmod 444 "$session_dir/bootstrap-password"
    compose -f deploy/compose.bootstrap.yml up -d --wait --wait-timeout 240 --no-build \
      --scale backend=1 postgres backend frontend
    wait_for_frontend
    login "$admin_user" "$session_dir/admin-header"
  fi
  compose up -d --wait --wait-timeout 240 --no-build
  touch "$state_dir/bootstrap-complete"
}

verify_installation() {
  wait_for_frontend
  request "$base_url/healthz" >/dev/null
  request "$base_url/" >/dev/null
  login "$admin_user" "$session_dir/admin-header"
  api /auth/me | jq -e '(.data // .) | select(.globalRole == "ADMIN") | {username, globalRole}'
  api /runtime/server-state/workers |
    jq -e '(.data // .).workers | map(select(.online and .state == "READY") | .worker_id) | select(length == 2)'

  api /admin/users > "$session_dir/users.json"
  if ! jq -e --arg user "$configurator_user" '(.data // .) | any(.username == $user)' "$session_dir/users.json" >/dev/null; then
    jq -nc --arg user "$configurator_user" --rawfile password "$state_dir/$configurator_user.password" \
      '{username: $user, display_name: $user, password: $password, global_role: "FLOW_CONFIGURATOR"}' |
      api /admin/users -H 'Content-Type: application/json' --data-binary @- >/dev/null
  fi
  login "$configurator_user" "$session_dir/configurator-header"
  request -H "@$session_dir/configurator-header" "$base_url/api/auth/me" |
    jq -e '(.data // .) | select(.globalRole == "FLOW_CONFIGURATOR") | {username, globalRole}'

  jq -nc --arg agent "$catalog_branch" '{
    coding_agent: $agent, acp_max_live_processes: 8, assistant_max_sessions: 3, benchmark_max_sessions: 2
  }' |
    api /settings/runtime -X PUT -H 'Content-Type: application/json' --data-binary @- |
    jq -e '(.data // .) | [.acp_max_live_processes, .assistant_max_sessions, .benchmark_max_sessions] == [8, 3, 2]' >/dev/null
  jq -nc --arg url "$repo_url" --arg branch "$catalog_branch" \
    '{catalog_repo_url: $url, catalog_default_branch: $branch, catalog_verify_checksum: true}' |
    api /settings/catalog -X PUT -H 'Content-Type: application/json' --data-binary @- >/dev/null
  api /settings/catalog/repair -X PUT -H 'Content-Type: application/json' -d '{"mode":"pull_remote"}' |
    jq '(.data // .) | {status, message, scanned_flows, scanned_skills, scanned_subagents, inserted, updated, skipped, errors}' |
    tee "$state_dir/catalog-result.json"
  jq -e '.status == "completed" and .scanned_flows > 0 and (.errors | length == 0)' \
    "$state_dir/catalog-result.json" >/dev/null

  local checkout_command='
    for repo in /tmp/workspace/.catalog-repo/*; do
      [ -d "$repo/.git" ] || continue
      [ "$(git -C "$repo" remote get-url origin)" = "$1" ] || continue
      [ "$(git -C "$repo" branch --show-current)" = "$2" ] || exit 1
      exec git -C "$repo" rev-parse HEAD
    done
    exit 1'
  local catalog_commit
  if [[ "$mode" == kubernetes ]]; then
    catalog_commit=$(app_kube exec hgsdlc-worker-0 -c worker -- sh -euc "$checkout_command" sh "$repo_url" "$catalog_branch")
  else
    catalog_commit=$(compose exec -T worker-1 sh -euc "$checkout_command" sh "$repo_url" "$catalog_branch")
  fi
  printf 'Catalog checkout %s at %s\n' "$catalog_branch" "$catalog_commit"
}

prepare_config
if [[ ${3:-} != --skip-build ]]; then
  build_start=$SECONDS
  services=(backend worker-1)
  if [[ "$mode" == compose ]]; then
    services+=(frontend)
  else
    dock build --target kubernetes -f deploy/frontend.Dockerfile \
      -t "hgsdlc-worker-v2/frontend-kubernetes:$revision" .
  fi
  compose build "${services[@]}"
  echo "Image build completed in $((SECONDS - build_start)) s"
fi
deploy_start=$SECONDS
if [[ "$mode" == kubernetes ]]; then
  install_kubernetes
else
  install_compose
fi
echo "Services ready in $((SECONDS - deploy_start)) s"
verify_installation
printf 'Verified %s in %s s\nPasswords: %s/test_*.password\n' \
  "$mode" "$((SECONDS - deploy_start))" "$state_dir"
if [[ "$mode" == kubernetes ]]; then
  printf 'Open frontend: kubectl --context docker-desktop -n hgsdlc port-forward svc/frontend %s:80\n' "$frontend_port"
else
  printf 'Open frontend: %s\n' "$base_url"
fi
