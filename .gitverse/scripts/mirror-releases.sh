#!/usr/bin/env bash
set -euo pipefail

: "${GV_TOKEN:?Missing GitVerse token}"
: "${GV_REPO:?Missing GitVerse repository}"
: "${GH_TOKEN:?Missing GitHub token}"
: "${GH_REPO:?Missing GitHub repository}"
export GH_TOKEN GH_REPO

for cmd in gh jq curl sha256sum; do
  command -v "$cmd" >/dev/null || { echo "Missing required command: $cmd" >&2; exit 1; }
done

WORK_DIR=$(mktemp -d)
trap 'rm -rf "$WORK_DIR"' EXIT

# Always read and validate the complete source inventory before pruning the mirror.
gv_pages() {
  local endpoint="$1" output="$2" page=1 response
  echo '[]' > "$output"
  while true; do
    response=$(curl -fsSL --retry 3 \
      -H "Authorization: Bearer $GV_TOKEN" \
      -H 'Accept: application/vnd.gitverse.object+json;version=latest' \
      "https://api.gitverse.ru/repos/$GV_REPO/$endpoint?page=$page&per_page=30")
    jq -e 'type == "array"' <<< "$response" >/dev/null
    [ "$(jq length <<< "$response")" -gt 0 ] || break
    jq -s '.[0] + .[1]' "$output" <(printf '%s' "$response") > "$WORK_DIR/page.json"
    mv "$WORK_DIR/page.json" "$output"
    page=$((page + 1))
  done
}

validate_releases() {
  jq -e 'type == "array" and all(.[];
    (.id | type == "number" and . > 0 and . == floor) and
    (.tag_name | type == "string" and length > 0) and
    (.name == null or (.name | type == "string")) and
    (.body == null or (.body | type == "string")) and
    (.draft | type == "boolean") and
    (.prerelease | type == "boolean") and
    (.is_authorized_only | type == "boolean")) and
    ((map(.tag_name) | unique | length) == length)' "$1" >/dev/null
}

validate_assets() {
  jq -e 'type == "array" and all(.[];
    (.id | type == "number" and . > 0 and . == floor) and
    (.name | type == "string" and length > 0 and . != "." and . != ".." and
      (test("[/\u0000-\u001f]") | not)) and
    (.size | type == "number" and . >= 0 and . == floor) and
    (.browser_download_url | type == "string" and startswith("https://api.gitverse.ru/"))) and
    ((map(.name) | unique | length) == length)' "$1" >/dev/null
}

sync_assets() {
  local release_id="$1" gh_id="$2" source="$WORK_DIR/assets-$1.json"
  local existing asset name remote_name suffix label url size file digest old old_id old_digest encoded_name encoded_label
  existing=$(gh api --paginate "repos/$GH_REPO/releases/$gh_id/assets?per_page=100" | jq -s 'add // []')
  jq -e 'type == "array" and all(.[]; (.id | type == "number") and (.name | type == "string"))' \
    <<< "$existing" >/dev/null

  jq -c '.[]' "$source" > "$WORK_DIR/asset-items.jsonl"
  : > "$WORK_DIR/retained-assets.txt"
  while IFS= read -r asset; do
    name=$(jq -r '.name' <<< "$asset")
    remote_name="$name"
    # Reserve this prefix so an encoded name cannot collide with a literal source filename.
    if [[ "$name" == gitverse-* || ! "$name" =~ ^[A-Za-z0-9]([A-Za-z0-9._-]*[A-Za-z0-9])?$ ]]; then
      suffix=bin
      if [[ "$name" == *.* && "${name##*.}" =~ ^[A-Za-z0-9]{1,16}$ ]]; then
        suffix="${name##*.}"
      fi
      remote_name="gitverse-$(printf '%s' "$name" | sha256sum | cut -d' ' -f1).$suffix"
    fi
    label="gitverse:$name"
    url=$(jq -r '.browser_download_url' <<< "$asset")
    size=$(jq -r '.size' <<< "$asset")
    # Use an internal filename: upstream names must never be interpreted as paths or CLI labels.
    file="$WORK_DIR/asset.bin"
    curl -fsSL --retry 3 -H "Authorization: Bearer $GV_TOKEN" -o "$file" "$url"
    if [ "$(wc -c < "$file")" -ne "$size" ]; then
      echo "Asset size mismatch: $name" >&2
      exit 1
    fi
    digest="sha256:$(sha256sum "$file" | cut -d' ' -f1)"
    old=$(jq -c --arg n "$remote_name" --arg label "$label" \
      '[.[] | select(.label == $label or
        (((.label // "") | startswith("gitverse:") | not) and .name == $n))][0] // null' <<< "$existing")
    old_id=$(jq -r '.id // empty' <<< "$old")
    old_digest=$(jq -r '.digest // empty' <<< "$old")
    if [ -n "$old_id" ] && [ -z "$old_digest" ]; then
      gh api "repos/$GH_REPO/releases/assets/$old_id" -H 'Accept: application/octet-stream' \
        > "$WORK_DIR/existing.bin"
      old_digest="sha256:$(sha256sum "$WORK_DIR/existing.bin" | cut -d' ' -f1)"
    fi
    if [ "$digest" = "$old_digest" ]; then
      echo "Unchanged asset: $name"
      echo "$old_id" >> "$WORK_DIR/retained-assets.txt"
      continue
    fi
    # Download and verify before replacing a target asset.
    if [ -n "$old_id" ]; then
      gh api --method DELETE "repos/$GH_REPO/releases/assets/$old_id"
      existing=$(jq --argjson id "$old_id" '[.[] | select(.id != $id)]' <<< "$existing")
    fi
    encoded_name=$(jq -rn --arg name "$remote_name" '$name | @uri')
    encoded_label=$(jq -rn --arg label "$label" '$label | @uri')
    echo "Uploading asset: $name"
    gh api --method POST -H 'Content-Type: application/octet-stream' --input "$file" \
      "https://uploads.github.com/repos/$GH_REPO/releases/$gh_id/assets?name=$encoded_name&label=$encoded_label" \
      > "$WORK_DIR/uploaded.json"
    jq -er '.id | select(type == "number")' "$WORK_DIR/uploaded.json" >> "$WORK_DIR/retained-assets.txt"
    existing=$(jq --slurpfile uploaded "$WORK_DIR/uploaded.json" '. + $uploaded' <<< "$existing")
  done < "$WORK_DIR/asset-items.jsonl"

  # Prune by the actual returned IDs, not names GitHub may have changed.
  jq -r --slurpfile retained "$WORK_DIR/retained-assets.txt" \
    '.[] | select(.id as $id | $retained | index($id) | not) | .id' \
    <<< "$existing" > "$WORK_DIR/obsolete-assets.txt"
  while IFS= read -r old_id; do
    gh api --method DELETE "repos/$GH_REPO/releases/assets/$old_id"
  done < "$WORK_DIR/obsolete-assets.txt"
}

gv_pages releases "$WORK_DIR/source.json"
validate_releases "$WORK_DIR/source.json"
jq '[.[] | select(.draft == false and .is_authorized_only == false)]' \
  "$WORK_DIR/source.json" > "$WORK_DIR/public.json"

gh api --paginate "repos/$GH_REPO/releases?per_page=100" | jq -s 'add // []' > "$WORK_DIR/target.json"
jq -e 'type == "array" and all(.[]; (.id | type == "number") and (.tag_name | type == "string"))' \
  "$WORK_DIR/target.json" >/dev/null

# Offset pagination can skip a live release if an earlier item is removed mid-read.
# Confirm each removal independently, before an unrelated asset failure can block revocation.
jq -c --slurpfile source "$WORK_DIR/public.json" \
  '.[] | select(.tag_name as $tag | $source[0] | all(.[]; .tag_name != $tag))' \
  "$WORK_DIR/target.json" > "$WORK_DIR/removal-candidates.jsonl"
while IFS= read -r candidate; do
  tag=$(jq -r '.tag_name' <<< "$candidate")
  gh_id=$(jq -r '.id' <<< "$candidate")
  encoded_tag=$(jq -rn --arg tag "$tag" '$tag | @uri')
  status=$(curl -sSL --retry 3 -H "Authorization: Bearer $GV_TOKEN" \
    -H 'Accept: application/vnd.gitverse.object+json;version=latest' \
    -o "$WORK_DIR/confirmed.json" -w '%{http_code}' \
    "https://api.gitverse.ru/repos/$GV_REPO/releases/tags/$encoded_tag")
  case "$status" in
    200)
      jq -e --arg tag "$tag" '.tag_name == $tag' "$WORK_DIR/confirmed.json" >/dev/null
      jq '[.]' "$WORK_DIR/confirmed.json" > "$WORK_DIR/confirmed-array.json"
      validate_releases "$WORK_DIR/confirmed-array.json"
      if jq -e '.draft == false and .is_authorized_only == false' "$WORK_DIR/confirmed.json" >/dev/null; then
        jq -s '.[0] + .[1]' "$WORK_DIR/public.json" "$WORK_DIR/confirmed-array.json" > "$WORK_DIR/recovered.json"
        mv "$WORK_DIR/recovered.json" "$WORK_DIR/public.json"
        continue
      fi
      ;;
    404) ;;
    *) echo "Cannot confirm source release $tag (HTTP $status)" >&2; exit 1 ;;
  esac
  echo "Removing obsolete release: $gh_id"
  gh api --method DELETE "repos/$GH_REPO/releases/$gh_id"
done < "$WORK_DIR/removal-candidates.jsonl"

jq -c '.[]' "$WORK_DIR/public.json" > "$WORK_DIR/releases.jsonl"
# Invalid manifests stop asset updates, but no longer retain known nonpublic releases.
while IFS= read -r release; do
  release_id=$(jq -r '.id' <<< "$release")
  gv_pages "releases/$release_id/assets" "$WORK_DIR/assets-$release_id.json"
  validate_assets "$WORK_DIR/assets-$release_id.json"
done < "$WORK_DIR/releases.jsonl"

while IFS= read -r release; do
  tag=$(jq -r '.tag_name' <<< "$release")
  release_id=$(jq -r '.id' <<< "$release")
  encoded_tag=$(jq -rn --arg tag "$tag" '$tag | @uri')
  # The ref mirror must have supplied this tag. Never synthesize one from GitHub's default branch.
  gh api "repos/$GH_REPO/git/ref/tags/$encoded_tag" >/dev/null
  jq '{tag_name, name: (.name // .tag_name), body: (.body // ""),
    draft: false, prerelease, make_latest: "false"}' <<< "$release" > "$WORK_DIR/payload.json"
  gh_id=$(jq -r --arg tag "$tag" '.[] | select(.tag_name == $tag) | .id' "$WORK_DIR/target.json")
  if [ -n "$gh_id" ]; then
    echo "Updating release: $tag"
  else
    echo "Creating release: $tag"
    # An interrupted first import should leave a draft, not a public release with missing binaries.
    jq '.draft = true' "$WORK_DIR/payload.json" > "$WORK_DIR/draft.json"
    gh_id=$(gh api --method POST "repos/$GH_REPO/releases" --input "$WORK_DIR/draft.json" --jq '.id')
  fi
  sync_assets "$release_id" "$gh_id"
  gh api --method PATCH "repos/$GH_REPO/releases/$gh_id" --input "$WORK_DIR/payload.json" >/dev/null
done < "$WORK_DIR/releases.jsonl"

# GitHub's creation dates differ on first import; choose the newest stable source release explicitly.
latest_tag=$(jq -r '[.[] | select(.prerelease == false)] |
  sort_by(.published_at // .created_at // "") | last | .tag_name // empty' "$WORK_DIR/public.json")
if [ -n "$latest_tag" ]; then
  encoded_tag=$(jq -rn --arg tag "$latest_tag" '$tag | @uri')
  gh_id=$(gh api "repos/$GH_REPO/releases/tags/$encoded_tag" --jq '.id')
  echo '{"make_latest":"true"}' > "$WORK_DIR/payload.json"
  gh api --method PATCH "repos/$GH_REPO/releases/$gh_id" --input "$WORK_DIR/payload.json" >/dev/null
fi

echo 'Release synchronization completed'
