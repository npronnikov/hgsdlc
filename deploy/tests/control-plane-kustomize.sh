#!/usr/bin/env bash
set -euo pipefail

tmp_dir=$(mktemp -d)
trap 'rm -rf "$tmp_dir"' EXIT
cp -R deploy/k8s-split "$tmp_dir/k8s-split"
mkdir "$tmp_dir/archive"
cat > "$tmp_dir/archive/kustomization.yaml" <<'YAML'
resources: [../k8s-split/workloads]
components: [../k8s-split/audit-archive]
YAML

# Parse the rendered objects so that a patch adding a second container fails the test.
check_overlay() {
  kubectl kustomize "$1" > "$tmp_dir/rendered.yaml"
  ruby -ryaml - "$tmp_dir/rendered.yaml" "$@" <<'RUBY'
file, path, replicas, workers, admin = ARGV
resources = YAML.load_stream(File.read(file)).compact

def resource(objects, kind, name)
  matches = objects.select { |obj| obj["kind"] == kind && obj["metadata"]["name"] == name }
  abort "Expected exactly one #{kind}/#{name}" unless matches.size == 1
  matches.first.fetch("spec")
end

puts File.basename(path)
app_name = "hgsdlc-control-plane"
label = "app.kubernetes.io/name"
service = resource(resources, "Service", "control-plane")
deployment = resource(resources, "Deployment", app_name)
worker = resource(resources, "StatefulSet", "hgsdlc-worker")
policy = resource(resources, "NetworkPolicy", "worker-scheduler-private")
abort "Wrong replicas" unless deployment["replicas"] == replicas.to_i && worker["replicas"] == workers.to_i
abort "Wrong selector" unless service["selector"][label] == app_name &&
  deployment["selector"]["matchLabels"][label] == app_name &&
  deployment["template"]["metadata"]["labels"][label] == app_name
abort "Scheduler ingress" unless policy["ingress"].any? { |rule|
  rule["ports"].any? { |port| port["port"] == 8081 } &&
    rule.fetch("from", []).any? { |source| source.dig("podSelector", "matchLabels", label) == app_name }
}

containers = deployment["template"]["spec"]["containers"]
abort "Unexpected container" unless containers.map { |c| c["name"] } == ["control-plane"]
plane = containers.first
abort "Wrong image" unless plane["image"].start_with?("hgsdlc/control-plane:")
env = plane["env"].map { |entry| [entry["name"], entry["value"]] }.to_h
abort "Wrong role" unless env["HGSDLC_APPLICATION_ROLE"] == "api"
secret = deployment["template"]["spec"].fetch("volumes", []).find { |v| v["name"] == "initial-admin" }
abort "Bootstrap secret" unless secret&.dig("secret", "secretName") == admin &&
  env.key?("INITIAL_ADMIN_PASSWORD_FILE") == !admin.nil?

archive = path.end_with?("/archive")
abort "Archive mount" unless env.key?("USER_AUDIT_ARCHIVE_DIR") == archive &&
  plane.fetch("volumeMounts", []).any? { |m| m["name"] == "audit-archive" } == archive
if path.end_with?("/platform")
  [plane, worker["template"]["spec"]["containers"].first].each do |container|
    callback = container["env"].find { |e| e["name"] == "HGSDLC_EXTERNAL_GATE_CALLBACK_BASE_URL" }
    abort "Callback URL" unless callback.fetch("value") == "http://control-plane:8080"
  end
end
if path.end_with?("/workloads")
  abort "Unexpected postgres" if resources.any? { |r| r["metadata"]["name"] == "split-postgres" }
end
RUBY
}

check_overlay deploy/k8s 2 2
check_overlay deploy/k8s-bootstrap 1 0 hgsdlc-initial-admin
check_overlay deploy/k8s-tools/platform 2 2
check_overlay deploy/k8s-split 1 1
check_overlay deploy/k8s-split/workloads 1 1
check_overlay deploy/k8s-split/smoke 1 0 split-bootstrap
check_overlay "$tmp_dir/archive" 1 1
kubectl kustomize deploy/k8s-split/frontend > "$tmp_dir/frontend.yaml"
grep -Fxq '  name: frontend' "$tmp_dir/frontend.yaml"
grep -Fq 'value: http://control-plane:8080' deploy/k8s-tools/workloads.yaml
