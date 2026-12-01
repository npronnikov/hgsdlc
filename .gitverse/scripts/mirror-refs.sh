#!/usr/bin/env bash
set -euo pipefail

: "${GH_TOKEN:?Missing GitHub token}"
: "${GH_REPO:?Missing GitHub repository}"

target="https://github.com/$GH_REPO.git"
auth=$(printf 'x-access-token:%s' "$GH_TOKEN" | base64 -w0)
github_git() {
  git -c "http.https://github.com/.extraheader=AUTHORIZATION: basic $auth" "$@"
}

# Do not opportunistically update origin/*: only the mirror namespaces are pruned here.
git fetch --prune --no-tags --refmap= origin \
  '+refs/heads/*:refs/mirror/heads/*' \
  '+refs/tags/*:refs/mirror/tags/*'

remote_refs=$(github_git ls-remote --refs "$target" 'refs/heads/*' 'refs/tags/*')
local_refs=$(git for-each-ref --format='%(refname)' refs/mirror/heads/ refs/mirror/tags/)
deletions=()
leases=()
while read -r sha ref; do
  [ -n "$ref" ] || continue
  # A source ref must never be deleted by the preliminary conflict cleanup.
  if git show-ref --verify --quiet "refs/mirror/${ref#refs/}"; then
    continue
  fi
  while IFS= read -r local_ref; do
    [ -n "$local_ref" ] || continue
    desired="refs/${local_ref#refs/mirror/}"
    if [[ "$ref" == "$desired/"* || "$desired" == "$ref/"* ]]; then
      deletions+=(":$ref")
      leases+=("--force-with-lease=$ref:$sha")
      break
    fi
  done <<< "$local_refs"
done <<< "$remote_refs"

# Git cannot delete a and create a/b in one atomic ref transaction (or vice versa).
# Only obsolete conflicting refs are removed here; a failed deletion stops the run.
if [ "${#deletions[@]}" -gt 0 ]; then
  github_git push --atomic "${leases[@]}" "$target" "${deletions[@]}"
fi

github_git push --atomic --prune "$target" \
  '+refs/mirror/heads/*:refs/heads/*' \
  '+refs/mirror/tags/*:refs/tags/*'
