#!/usr/bin/env bash
set -euo pipefail

if [[ $# != 2 && $# != 3 ]]; then
  echo "Usage: $0 CONTEXT NAMESPACE [WORKER_IMAGE]" >&2
  exit 2
fi

kube=(kubectl --context "$1" -n "$2")
cd -- "$(dirname -- "${BASH_SOURCE[0]}")/../.."

image=${3:-}
if [[ -z "$image" ]]; then
  image=$("${kube[@]}" get statefulset hgsdlc-worker \
    -o jsonpath='{.spec.template.spec.containers[?(@.name=="worker")].image}')
fi
[[ -n "$image" ]] || { echo 'Worker image is missing' >&2; exit 1; }

umask 077
secret_dir=$(mktemp -d)
trap 'rm -r -- "$secret_dir"' EXIT

ensure_token() {
  local secret_name=$1 key=$2 existing
  existing=$("${kube[@]}" get secret "$secret_name" --ignore-not-found -o name)
  if [[ -z "$existing" ]]; then
    printf '%s' "$(openssl rand -hex 24)" > "$secret_dir/$key"
    "${kube[@]}" create secret generic "$secret_name" --from-file="$key=$secret_dir/$key"
  elif [[ -z $("${kube[@]}" get secret "$secret_name" -o "jsonpath={.data.$key}") ]]; then
    echo "Missing key $key in Secret $secret_name" >&2
    return 1
  fi
}

ensure_token acceptance-tools mcp-token
ensure_token acceptance-jenkins-admin token

"${kube[@]}" create configmap acceptance-tools \
  --from-file=jenkins.js=testing/tools/jenkins-emulator/server.js \
  --from-file=parameters.mjs=testing/tools/lib/request-parameters.mjs \
  --from-file=mcp-http.js=testing/tools/mcp-server/http-server.js \
  --from-file=mcp-server.js=testing/tools/mcp-server/server.js \
  --dry-run=client -o yaml | "${kube[@]}" apply -f -
"${kube[@]}" apply -f deploy/k8s-tools/services.yaml
"${kube[@]}" set image --local -f deploy/k8s-tools/workloads.yaml "*=$image" -o yaml |
  "${kube[@]}" apply -f -
"${kube[@]}" rollout status deployment/acceptance-tools --timeout=120s
"${kube[@]}" rollout status deployment/acceptance-callback --timeout=120s

# Service routing can converge shortly after the Pods become Ready.
"${kube[@]}" exec deployment/acceptance-tools -c mcp -- sh -ec '
  curl -fsS --retry 8 --retry-connrefused --retry-delay 1 --max-time 3 -o /dev/null \
    -H "Authorization: Bearer $MCP_HTTP_TOKEN" \
    -H "Accept: application/json, text/event-stream" -H "Content-Type: application/json" \
    -d "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/list\"}" http://acceptance-tools:3333/mcp
'
"${kube[@]}" exec deployment/acceptance-tools -c polling -- sh -ec '
  curl -fsS --retry 8 --retry-connrefused --retry-delay 1 --max-time 3 -o /dev/null \
    -H "X-Admin-Token: $ADMIN_TOKEN" http://acceptance-tools:8089/__admin/state
'
"${kube[@]}" exec deployment/acceptance-callback -c callback -- sh -ec '
  curl -fsS --retry 8 --retry-connrefused --retry-delay 1 --max-time 3 -o /dev/null \
    -H "X-Admin-Token: $ADMIN_TOKEN" http://acceptance-callback:8090/__admin/state
'

printf '%s\n' \
  'MCP: http://acceptance-tools:3333/mcp' \
  'Jenkins polling: http://acceptance-tools:8089' \
  'Jenkins callback: http://acceptance-callback:8090'
if [[ -z $("${kube[@]}" get secret acceptance-callback --ignore-not-found -o jsonpath='{.data.callback-token}') ]]; then
  echo 'Configure the callback adapter token as described in deploy/k8s-tools/README.md.'
fi
