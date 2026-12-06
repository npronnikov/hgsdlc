#!/usr/bin/env bash
set -euo pipefail

lab=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)
repo=$(git -C "$lab" rev-parse --show-toplevel)
revision=$(cat "$lab/runtime/backend-revision")
mode=${1:-baseline}
if [[ "$mode" != baseline && "$mode" != cluster ]]; then
  printf 'Usage: %s [baseline|cluster] [Gradle options]\n' "$0" >&2
  exit 2
fi
shift "$(( $# > 0 ? 1 : 0 ))"

build_root=${LAB_RUNTIME_BUILD_ROOT:-"$lab/build/runtime"}
source_dir="$build_root/$mode"
mkdir -p "$source_dir"
staged_dir=$(mktemp -d "$build_root/.source.XXXXXX")
trap 'rm -rf -- "$staged_dir"' EXIT
git -C "$repo" archive "$revision" backend/build.gradle.kts backend/settings.gradle.kts backend/src/main \
  | tar -xf - --strip-components=1 -C "$staged_dir"
if [[ "$mode" == cluster ]]; then
  patch --batch --forward -d "$staged_dir" -p1 < "$lab/runtime/cluster/runtime.patch"
  rsync -a "$lab/runtime/cluster/src/" "$staged_dir/src/"
fi
rsync -a --delete "$staged_dir/src/" "$source_dir/src/"
cp "$staged_dir/"*.gradle.kts "$source_dir/"

"${LAB_GRADLE:-$repo/backend/gradlew}" --project-dir "$source_dir" -PskipFrontend=true "$@" bootJar
printf '%s\n' "$source_dir/build/libs/human-guided-sdlc-0.0.1-SNAPSHOT.jar"
