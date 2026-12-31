#!/usr/bin/env bash
set -euo pipefail

usage() {
  cat <<EOF
Usage: $0 {kubernetes|compose} STATE_DIRECTORY [--skip-build] [--with-test-tools] [--with-agents]

Install the local split stack on Docker Desktop and create two test users.
For a destructive rebuild of the dedicated local kind cluster use deploy/reset-local-kind.sh --reset.
Use --with-agents in Kubernetes to include Codex and Claude ACP in the worker.
Use a new private state directory for each empty database. Keep it with the
database for retries and to retrieve test_admin and test_configurator passwords.
Set HGSDLC_AGENT_PROFILE_FILE to profile.yaml in a dedicated directory (flat files).
Ruby with YAML and OpenSSL is required for preflight.
The installer snapshots that directory in STATE_DIRECTORY on the first run.
For retries with no input, the matching snapshot must already exist.
Kubernetes: set KUBE_CONTEXT, KUBE_NODE, AGENT_SECRET_NAME and KIND_CLUSTER for kind.
Defaults: docker-desktop, desktop-control-plane, hgsdlc-agents-v1, Docker Desktop import.
For rotation, supply a new immutable AGENT_SECRET_NAME and a new profile directory.
Use --with-test-tools in Kubernetes to start the demo MCP server and Jenkins
polling/callback emulators and configure the internal callback base URL.
EOF
}

if [[ ${1:-} == --help ]]; then
  usage
  exit
fi
[[ $# -ge 2 ]] || { usage >&2; exit 2; }
mode=$1
[[ "$mode" == kubernetes || "$mode" == compose ]] || { usage >&2; exit 2; }
state_path=$2
shift 2
skip_build=false
with_agents=false
with_test_tools=false
for option in "$@"; do
  case "$option" in
    --skip-build) skip_build=true ;;
    --with-agents) with_agents=true ;;
    --with-test-tools) with_test_tools=true ;;
    *) usage >&2; exit 2 ;;
  esac
done
if [[ "$mode" != kubernetes && ( "$with_test_tools" == true || "$with_agents" == true ) ]]; then
  echo '--with-test-tools and --with-agents require Kubernetes mode' >&2
  exit 2
fi

umask 077
agent_secret=${AGENT_SECRET_NAME:-hgsdlc-agents-v1}
[[ "$agent_secret" =~ ^[a-z0-9][a-z0-9.-]*$ ]] || exit 2
source_profile=${HGSDLC_AGENT_PROFILE_FILE:-"$state_path/$agent_secret/profile.yaml"}
ruby "$(dirname -- "${BASH_SOURCE[0]}")/validate-agent-profile.rb" "$source_profile"
source_dir=$(cd -- "$(dirname -- "$source_profile")" && pwd -P)
mkdir -p -- "$state_path"
state_dir=$(cd -- "$state_path" && pwd -P)
chmod 700 "$state_dir"
cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.."

revision=$(git rev-parse HEAD)
worker_image=hgsdlc-worker-v2/worker-runtime
if [[ "$with_agents" == true ]]; then
  worker_image=hgsdlc-worker-v2/worker-agents
fi
context=${KUBE_CONTEXT:-docker-desktop}
node=${KUBE_NODE:-desktop-control-plane}
[[ "$node" =~ ^[a-z0-9][a-z0-9.-]*$ ]] || exit 2
agents="$state_dir/$agent_secret"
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
kube() { kubectl --context "$context" "$@"; }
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
  kubectl --context "$context" -n hgsdlc port-forward --address 127.0.0.1 svc/frontend :80 > "$log" 2>&1 &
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

prepare_profile() {
  # Both Compose and kubectl consume a private snapshot with the same flat file names.
  local staged="$session_dir/agents"
  mkdir -m 755 "$staged"
  (shopt -s dotglob; cp -- "$source_dir/"* "$staged/")
  ruby deploy/validate-agent-profile.rb "$staged/profile.yaml"
  (shopt -s dotglob; chmod 644 "$staged/"*)
  if [[ -d "$agents" ]]; then
    diff -qr "$agents" "$staged" >/dev/null || {
      echo 'Profile changed. Set a new AGENT_SECRET_NAME to create another version.' >&2
      return 1
    }
  else
    mv "$staged" "$agents"
  fi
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
AGENT_PROFILE_DIR='$agents'
INITIAL_ADMIN_USERNAME=$admin_user
INITIAL_ADMIN_PASSWORD_FILE='$session_dir/bootstrap-password'
EOF
  export FRONTEND_PORT="$frontend_port" AGENT_PROFILE_DIR="$agents"
}

apply_kubernetes() {
  kube kustomize "$1" | render_local |
    sed -e "s|image: hgsdlc/control-plane:dev|image: hgsdlc/control-plane:$revision|" \
      -e "s|image: hgsdlc-worker-v2/worker-runtime:dev|image: $worker_image:$revision|" \
      -e "s|image: hgsdlc-worker-v2/frontend:dev|image: hgsdlc-worker-v2/frontend-kubernetes:$revision|" |
    kube apply -f -
}

kube_secret() {
  app_kube create secret generic "$@" --dry-run=client -o yaml | app_kube apply -f -
}

render_local() {
  sed -e "s|kubernetes.io/hostname: desktop-control-plane|kubernetes.io/hostname: $node|" \
      -e "s|docker-desktop/hgsdlc/|$context/hgsdlc/|" \
      -e "s|secretName: hgsdlc-agents-v1|secretName: $agent_secret|"
}

install_agent_secret() {
  local generated="$session_dir/agents.json"
  app_kube create secret generic "$agent_secret" --from-file="$agents" --dry-run=client -o json |
    jq '.immutable = true' > "$generated"
  if app_kube get secret "$agent_secret" --ignore-not-found -o name | grep -q .; then
    app_kube get secret "$agent_secret" -o json |
      jq -e --slurpfile desired "$generated" '.immutable == true and .data == $desired[0].data' >/dev/null || {
        echo 'Existing agent Secret differs. Use a new AGENT_SECRET_NAME.' >&2
        return 1
      }
  else
    app_kube create -f "$generated" -o name
  fi
}

install_kubernetes() {
  local platform image
  if [[ -n "${KIND_CLUSTER:-}" && "$context" != "kind-$KIND_CLUSTER" ]]; then
    echo 'KIND_CLUSTER and KUBE_CONTEXT do not match' >&2
    return 1
  fi
  platform=linux/$(kube get node "$node" -o jsonpath='{.status.nodeInfo.architecture}')
  for image in hgsdlc/control-plane "$worker_image" hgsdlc-worker-v2/frontend-kubernetes; do
    # Docker Desktop and single-node kind both expose containerd in the node container.
    # Streaming the target architecture also works with containerd v4 configuration.
    dock image save --platform "$platform" "$image:$revision" |
      dock exec -i "$node" ctr --namespace k8s.io images import --platform "$platform" -
  done
  echo "Kubernetes images imported in $((SECONDS - deploy_start)) s"
  kube apply -f deploy/k8s/namespace.yaml
  kube_secret hgsdlc-postgres --from-literal=username=hgsdlc --from-file=password="$state_dir/db.password"
  kube_secret hgsdlc-runtime --from-file=encryption-key="$state_dir/encryption-key"
  install_agent_secret
  app_kube create configmap hgsdlc-worker-volume --from-literal=workspace-volume-id="$(<"$state_dir/workspace-id")" \
    --dry-run=client -o yaml | app_kube apply -f -
  cat deploy/k8s/stand-storage.yaml <(echo ---) deploy/k8s/stand-postgres.yaml | render_local | kube apply -f -
  app_kube rollout status statefulset/postgres --timeout=180s
  if [[ ! -f "$state_dir/bootstrap-complete" ]]; then
    kube_secret hgsdlc-initial-admin --from-literal=username="$admin_user" \
      --from-file=password="$state_dir/$admin_user.password"
    apply_kubernetes deploy/k8s-bootstrap
  fi
  app_kube rollout status deployment/frontend --timeout=180s
  app_kube rollout status deployment/hgsdlc-control-plane --timeout=240s
  bash deploy/k8s/provision-worker-postgres.sh "$context" hgsdlc "$state_dir/worker-db.password"
  forward_frontend
  wait_for_frontend
  login "$admin_user" "$session_dir/admin-header"
  if [[ "$with_test_tools" == true ]]; then
    apply_kubernetes deploy/k8s-tools/platform
  else
    apply_kubernetes deploy/k8s
  fi
  app_kube rollout status deployment/hgsdlc-control-plane --timeout=240s
  if [[ ! -f "$state_dir/bootstrap-complete" ]]; then
    app_kube delete secret hgsdlc-initial-admin
    touch "$state_dir/bootstrap-complete"
  fi
  app_kube rollout status statefulset/hgsdlc-worker --timeout=240s
  if [[ "$with_test_tools" == true ]]; then
    bash deploy/k8s-tools/start.sh "$context" hgsdlc "$worker_image:$revision"
  fi
}

install_compose() {
  if [[ ! -f "$state_dir/bootstrap-complete" ]]; then
    cp -- "$state_dir/$admin_user.password" "$session_dir/bootstrap-password"
    chmod 444 "$session_dir/bootstrap-password"
    compose -f deploy/compose.split.bootstrap.yml up -d --wait --wait-timeout 240 --no-build \
      --scale control-plane=1 postgres control-plane frontend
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
}

prepare_profile
prepare_config
if [[ "$skip_build" == false ]]; then
  build_start=$SECONDS
  services=(control-plane worker-1)
  if [[ "$mode" == compose ]]; then
    services+=(frontend)
  else
    dock build --target kubernetes -f deploy/frontend.Dockerfile \
      -t "hgsdlc-worker-v2/frontend-kubernetes:$revision" .
  fi
  compose build "${services[@]}"
  if [[ "$with_agents" == true ]]; then
    dock build --build-arg "WORKER_BASE=hgsdlc-worker-v2/worker-runtime:$revision" \
      -t "$worker_image:$revision" - < deploy/worker-agents.Dockerfile
  fi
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
  printf 'Open frontend: kubectl --context %s -n hgsdlc port-forward svc/frontend %s:80\n' "$context" "$frontend_port"
else
  printf 'Open frontend: %s\n' "$base_url"
fi
