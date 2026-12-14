#!/usr/bin/env bash
set -euo pipefail

if [[ $# != 3 ]]; then
  echo "Usage: $0 CONTEXT NAMESPACE WORKER_PASSWORD_FILE" >&2
  exit 2
fi

context=$1
namespace=$2
password_file=$3
worker_password=$(<"$password_file")
if [[ ! "$worker_password" =~ ^[0-9a-f]{48}$ || $(wc -c < "$password_file") -ne 48 ]]; then
  echo 'Generate the worker password with openssl rand -hex 24 and remove its final newline.' >&2
  exit 2
fi

sql_dir=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd -P)
kube=(kubectl --context "$context" -n "$namespace")

{
  printf "\\\\set worker_password '%s'\n" "$worker_password"
  cat "$sql_dir/worker-postgres.sql"
} | "${kube[@]}" exec -i statefulset/postgres -c postgres -- sh -ec '
  PGPASSWORD=$(cat "$POSTGRES_PASSWORD_FILE")
  export PGPASSWORD
  exec psql -X -w -q -v ON_ERROR_STOP=1 -h 127.0.0.1 -U "$POSTGRES_USER" -d "$POSTGRES_DB"
'

"${kube[@]}" create secret generic hgsdlc-worker-postgres \
  --from-literal=username=hgsdlc_worker --from-file=password="$password_file" \
  --dry-run=client -o yaml | "${kube[@]}" apply -f -
