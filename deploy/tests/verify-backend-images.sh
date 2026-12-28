#!/usr/bin/env bash
set -euo pipefail

fail() {
  printf 'ERROR: %s\n' "$1" >&2
  exit 1
}

if (( $# != 0 )); then
  printf 'Usage: %s\n' "$0" >&2
  exit 2
fi

cd -- "$(dirname -- "${BASH_SOURCE[0]}")/../.."
docker version --format '{{.Server.Version}}' >/dev/null || fail 'Docker daemon is unavailable'
revision="$(git rev-parse HEAD)"
expected_qwen_version=0.20.1
work_dir="$(mktemp -d "${TMPDIR:-/tmp}/hgsdlc-backend-images.XXXXXX")"
tag="verify-${revision:0:12}-${work_dir##*.}"

cleanup() {
  docker image rm "hgsdlc-verify-control-plane-runtime:$tag" "hgsdlc-verify-worker-runtime:$tag" \
    "hgsdlc-verify-runtime:$tag" >/dev/null 2>&1 || true
  rm -rf -- "$work_dir"
}
trap cleanup EXIT
trap 'exit 130' INT
trap 'exit 143' TERM

copy_jar() (
  container_id="$(docker create --pull=never "$1")"
  trap 'docker rm -v "$container_id" >/dev/null' EXIT
  docker cp "$container_id:/app/app.jar" "$2"
)

printf 'Revision %s\n' "$revision"
# Give every target the same committed build context, even in a dirty checkout.
git archive --format=tar "$revision" > "$work_dir/context.tar"

for target in control-plane-runtime worker-runtime runtime; do
  image_tag="hgsdlc-verify-$target:$tag"
  docker build --file deploy/backend.Dockerfile --build-arg "HGSDLC_BUILD_COMMIT=$revision" \
    --target "$target" --tag "$image_tag" - < "$work_dir/context.tar"

  image_id="$(docker image inspect --format '{{.Id}}' "$image_tag")"
  image_revision="$(docker image inspect --format '{{ index .Config.Labels "org.opencontainers.image.revision" }}' "$image_id")"
  [[ "$image_revision" == "$revision" ]] || fail "$target OCI revision is '$image_revision', expected '$revision'"

  jar_path="$work_dir/${target%-runtime}.jar"
  copy_jar "$image_id" "$jar_path"
  checksum="$(sha256sum < "$jar_path")"
  printf '%s image_id=%s app_jar_sha256=%s\n' "$target" "$image_id" "${checksum%% *}"

  # Every image ships exactly one application JAR under /app: no side-car JAR and no loose classes. The
  # journal consumer (hgsdlc-journal-consumer.jar) is a separate process that no image builds or needs.
  files="$(docker run --rm --pull=never --network none --entrypoint find "$image_id" /app \
    \( -name '*.jar' -o -name '*.class' \) -print)"
  [[ "$files" == /app/app.jar ]] || fail "$target expected only /app/app.jar among JARs and classes, found '$files'"

  case "$target" in
    control-plane-runtime)
      docker run --rm --pull=never --network none --entrypoint sh "$image_id" -ec '
        test "$HGSDLC_APPLICATION_ROLE" = api
        test ! -e /app/backend-entrypoint.sh
        for tool in javac mvn gradle node npm qwen tini hgsdlc-process-supervisor; do
          if command -v "$tool"; then
            exit 1
          fi
        done
      ' || fail 'control-plane-runtime has an incorrect role or includes worker tools'
      ;;
    worker-runtime)
      worker_image_id="$image_id"
      # The Worker carries no activity journal module and no journal consumer: neither as a nested
      # library of its JAR nor as a file in the image. Any match is printed before the failure.
      docker run --rm --pull=never --network none --entrypoint sh "$image_id" -ec '
        test "$HGSDLC_APPLICATION_ROLE" = worker
        if unzip -Z1 /app/app.jar | grep -E "^BOOT-INF/lib/(user-audit|hgsdlc-journal)"; then
          exit 1
        fi
      ' || fail 'worker-runtime includes an activity journal library or the journal consumer'
      ;;
    runtime)
      standalone_image_id="$image_id"
      ;;
  esac
done

HGSDLC_EXPECTED_BUILD_COMMIT="$revision" python3 deploy/tests/verify-backend-jars.py --standalone-image \
  "$work_dir/control-plane.jar" "$work_dir/worker.jar" "$work_dir/runtime.jar"

for image_and_role in "$worker_image_id:worker" "$standalone_image_id:standalone"; do
  image_id="${image_and_role%:*}"
  role="${image_and_role##*:}"
  docker run --rm --pull=never --network none --entrypoint sh "$image_id" -ec '
    test "$HGSDLC_APPLICATION_ROLE" = "$1"
    test -x /app/backend-entrypoint.sh
    test -w "$HOME"
    tini --version
    hgsdlc-process-supervisor --version
    javac -version
    mvn --version
    gradle --version
    node --version
    npm --version
    npx --version
  ' -- "$role" || fail "$role image has an incorrect role or worker tools"
done

qwen_version="$(docker run --rm --pull=never --network none --entrypoint qwen "$worker_image_id" --version)"
[[ "$qwen_version" == "$expected_qwen_version" ]] || fail "Worker Qwen Code version is '$qwen_version', expected $expected_qwen_version"
printf 'Worker Qwen Code version %s\n' "$qwen_version"
