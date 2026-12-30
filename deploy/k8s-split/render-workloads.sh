#!/usr/bin/env bash
set -euo pipefail

cd "$(dirname "$0")"
case ${1:-split} in
  split) base=workloads ;;
  main) base=../k8s ;;
  *) echo "Usage: $0 [split|main]" >&2; exit 2 ;;
esac

dir=${HGSDLC_WORKER_GIT_SSH_DIR:-}
if [[ -z $dir ]]; then
  exec kubectl kustomize "$base"
fi

# Quote the mount path as a single YAML string, including embedded apostrophes.
if [[ $dir != /* || $dir == *[[:cntrl:]]* ]]; then
  echo 'HGSDLC_WORKER_GIT_SSH_DIR must be an absolute container path without control characters' >&2
  exit 2
fi
overlay=$(mktemp -d)
trap 'rm -rf "$overlay"' EXIT
kubectl kustomize "$base" > "$overlay/base.yaml"
cp -R git-ssh "$overlay/"
patch=$(<git-ssh/worker.yaml)
quoted=${dir//\'/\'\'}
printf '%s\n' "${patch//SSH_MOUNT_PATH/$quoted}" > "$overlay/git-ssh/worker.yaml"
cat > "$overlay/kustomization.yaml" <<'YAML'
apiVersion: kustomize.config.k8s.io/v1beta1
kind: Kustomization
resources: [base.yaml]
components: [git-ssh]
YAML
kubectl kustomize "$overlay"
