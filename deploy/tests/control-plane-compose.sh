#!/usr/bin/env bash
set -euo pipefail
export HGSDLC_BUILD_COMMIT="$(git rev-parse HEAD)" HGSDLC_IMAGE_TAG=check
export HGSDLC_SECRET_STORE_ENCRYPTION_KEY=compose-config-placeholder
export HGSDLC_WORKER_WORKSPACE_VOLUME_ID=7d835e9c-9ef6-48b4-9f48-43d7292a513f
export INITIAL_ADMIN_USERNAME=test INITIAL_ADMIN_PASSWORD_FILE="$PWD/deploy/INSTALL-PROD-VM.md"
split=(docker compose --env-file deploy/.env.split.example -f deploy/compose.split.yaml)
prod=(docker compose --env-file deploy/.env.prod.example -f deploy/compose.prod.yml)

check_config() {
  local service=$1 role=$2 bootstrap=$3
  shift 3
  "$@" config --format json | python3 -c '
import json
import sys

name, role, bootstrap = sys.argv[1:]
services = json.load(sys.stdin)["services"]
expected = {"postgres", "frontend", name}
clients = ["frontend"]
if role == "api":
    expected.update(["workspace-init", "worker-1", "worker-2"])
    assert services[name]["scale"] == 2
    for worker in ["worker-1", "worker-2"]:
        assert services[worker]["environment"]["HGSDLC_APPLICATION_ROLE"] == "worker"
        clients.append(worker)
assert set(services) == expected, list(services)
assert services[name]["environment"]["HGSDLC_APPLICATION_ROLE"] == role
for client in clients:
    assert services[client]["depends_on"][name]["condition"] == "service_healthy", client
for key, service in services.items():
    enabled = key == name and bootstrap == "bootstrap"
    env = service.get("environment", {})
    assert ("INITIAL_ADMIN_USERNAME" in env) == enabled, key
    assert ("INITIAL_ADMIN_PASSWORD_FILE" in env) == enabled, key
    secrets = {secret["source"] for secret in service.get("secrets", [])}
    assert ("initial_admin_password" in secrets) == enabled, key
    if enabled:
        assert env["INITIAL_ADMIN_PASSWORD_FILE"] == "/run/secrets/initial_admin_password"
print(name, bootstrap, "OK")
' "$service" "$role" "$bootstrap"
}

grep -Fq 'set $api_backend control-plane:8080;' deploy/nginx-compose.conf
grep -Fq 'proxy_pass http://backend:8080/api/;' deploy/nginx.conf
check_config control-plane api base "${split[@]}"
check_config control-plane api bootstrap "${split[@]}" -f deploy/compose.split.bootstrap.yml
check_config backend standalone base "${prod[@]}"
check_config backend standalone bootstrap "${prod[@]}" -f deploy/compose.bootstrap.yml
