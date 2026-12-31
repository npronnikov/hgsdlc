#!/usr/bin/env bash
set -euo pipefail

# Only this dedicated, single-node Docker Desktop stand is disposable.
if [[ $# != 1 || $1 != --reset ]]; then
  echo "Usage: $0 --reset" >&2
  echo 'Deletes kind hgsdlc-local, including PostgreSQL, workspace and ~/local/hgsdlc-kubernetes.' >&2
  exit 2
fi
umask 077
cluster=hgsdlc-local
node=$cluster-control-plane
[[ "$HOME" == /* && "$HOME" != / ]] || exit 2
state="$HOME/local/hgsdlc-kubernetes"
sync_config=false
if [[ -f "$state/kubeconfig" && -f "$HOME/.kube/config" && ! -L "$HOME/.kube/config" ]] &&
   cmp -s "$state/kubeconfig" "$HOME/.kube/config"; then
  sync_config=true
fi
: "${HGSDLC_AGENT_PROFILE_FILE:?Set HGSDLC_AGENT_PROFILE_FILE to an external profile.yaml}"
profile=$(cd "$(dirname "$HGSDLC_AGENT_PROFILE_FILE")" && pwd -P)/profile.yaml
[[ "${HGSDLC_AGENT_PROFILE_FILE##*/}" == profile.yaml && "$profile" != "$state/"* ]] || {
  echo 'Keep the input agent profile outside the state directory' >&2
  exit 1
}
export HGSDLC_AGENT_PROFILE_FILE="$profile"
ruby "$(dirname "${BASH_SOURCE[0]}")/validate-agent-profile.rb" "$profile"
export DOCKER_CONTEXT=desktop-linux
export KIND_EXPERIMENTAL_PROVIDER=docker
cd "$(dirname "${BASH_SOURCE[0]}")/.."
for tool in docker kubectl jq openssl uuidgen git; do
  command -v "$tool" >/dev/null
done
docker info >/dev/null
docker compose version >/dev/null
git rev-parse --verify HEAD >/dev/null
[[ ! -L "$HOME/local" && ! -L "$state" && ! -L "$state/bin" ]] || {
  echo "Refusing to reset a symlinked state directory" >&2
  exit 1
}
if [[ -e "$state" && ( ! -f "$state/.local-kind" || -L "$state/.local-kind" ) ]]; then
  echo "Unmanaged directory: $state" >&2
  exit 1
fi

# The local kind executable may itself be inside the directory being reset.
tmp=$(mktemp -d)
trap 'rm -rf -- "$tmp"' EXIT
if command -v kind >/dev/null; then
  cp "$(command -v kind)" "$tmp/kind"
else
  cp "$state/bin/kind" "$tmp/kind"
fi
chmod 700 "$tmp/kind"
clusters=$("$tmp/kind" get clusters)
if grep -Fxq "$cluster" <<< "$clusters"; then
  [[ -f "$state/.local-kind" && $("$tmp/kind" get nodes --name "$cluster") == "$node" ]] || {
    echo 'Refusing to delete an unmanaged cluster' >&2
    exit 1
  }
  "$tmp/kind" delete cluster --name "$cluster" --kubeconfig "$tmp/discard"
  if docker container inspect "$node" >/dev/null 2>&1; then
    echo "Node still present: $node" >&2
    exit 1
  fi
fi
if [[ -d "$state" ]]; then
  rm -rf -- "$state"
fi
mkdir -p "$state/bin"
mv "$tmp/kind" "$state/bin/kind"
touch "$state/.local-kind"
export KUBECONFIG="$state/kubeconfig"
cat > "$state/kind.yaml" <<EOF
kind: Cluster
apiVersion: kind.x-k8s.io/v1alpha4
name: $cluster
nodes:
  - role: control-plane
    extraPortMappings:
      - containerPort: 30080
        hostPort: 18082
        listenAddress: 127.0.0.1
EOF
"$state/bin/kind" create cluster --config "$state/kind.yaml" --wait 120s
kubectl config rename-context "kind-$cluster" "$cluster"
if [[ "$sync_config" == true ]]; then
  cp "$KUBECONFIG" "$HOME/.kube/config"
fi
export KUBE_CONTEXT="$cluster" KUBE_NODE="$node"
unset KIND_CLUSTER
k() { kubectl --context "$cluster" -n hgsdlc "$@"; }

# kind's local-path provisioner creates all three PVCs on the node's /var.
# Reject a shared macOS directory before starting the database.
docker exec "$node" sh -ec 'mkdir -p /var/local-path-provisioner
  test "$(findmnt -T /var/local-path-provisioner -no FSTYPE)" = ext4'
bash deploy/install-local.sh kubernetes "$state" --with-test-tools --with-agents
k patch service frontend --type=strategic -p '{"spec":{"type":"NodePort","ports":[{"port":80,"nodePort":30080}]}}'
for claim in postgres-data workspace split-dependencies; do
  pv=$(k get pvc "$claim" -o jsonpath='{.spec.volumeName}')
  directory=$(k get pv "$pv" -o jsonpath='{.spec.hostPath.path}')
  [[ "$directory" == /var/local-path-provisioner/* ]]
  docker exec "$node" findmnt -T "$directory" -no FSTYPE | grep -Fx ext4
done
k exec hgsdlc-worker-0 -c worker -- hgsdlc-process-supervisor self-check landlock
echo "Open http://127.0.0.1:18082 (KUBECONFIG=$KUBECONFIG)"
