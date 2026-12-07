# GitHub mirror

GitVerse is the source of truth. `.gitverse/workflows/mirror-to-github.yaml`
copies all branches and tags to GitHub, then synchronizes public releases and
their assets. The destination must be a dedicated mirror: destination-only
branches, tags, releases and assets are removed. Divergent branches and moved
tags are overwritten from GitVerse.

## Setup

1. Create a GitHub repository for the mirror. Prefer an empty repository;
   an existing repository must use `master` as its default branch so pruning
   does not try to delete GitHub's default branch.
2. Create a GitHub token with access to that repository and **Contents: read
   and write**. If mirrored commits change `.github/workflows/`, grant permission
   to update workflows too (the `workflow` scope for a classic PAT). Branch/tag
   rules must allow the token's actor to create, force-update and delete mirrored
   refs. Immutable releases prevent replacement/deletion and are incompatible
   with this synchronization policy.
3. Create a GitVerse token with read access to the source repository and its
   releases. It must see the complete release inventory.
4. Configure these GitVerse repository secrets:

   | Secret | Value |
   | --- | --- |
   | `GH_MIRROR_TOKEN` | GitHub token |
   | `GH_MIRROR_ACTOR` | Destination repository owner (user or organization) |
   | `GH_MIRROR_REPO` | Destination repository name, without `.git` |
   | `GV_MIRROR_TOKEN` | GitVerse read token |

5. Merge the workflow, scripts and tests into `master`, then run **Mirror to
   GitHub** through `workflow_dispatch`. Confirm that refs, releases and binaries
   appear in the destination and a second run reports unchanged assets.

The workflow uses `runs-on: ubuntu-latest` and a SHA-pinned
`actions/setup-python` v5.6.0 step to select Python 3.12 before checking the
runtime. This action uses the local tool cache or downloads a Python distribution
from GitHub when necessary; no separate runner label or job image is required.
The runner image must provide Git, Bash, `base64` (coreutils) and the Node.js
runtime used by checkout and setup-python. No apt packages or project Python
dependencies are installed: GitHub CLI, jq and curl are not needed. Release
synchronization and configuration validation use `mirror-releases.py` with the
Python standard library. The existing Bash helper continues to mirror Git refs.

GitVerse documents this pattern in its
[matrix workflow examples](https://gitverse.ru/docs/cicd/manuals/matrix-pipes/)
and maintains a [setup-python action mirror](https://gitverse.ru/actions/setup-python).

## Run scripts from a development branch

Push the workflow and script changes to the development branch, then open
GitVerse CI/CD, select **Mirror to GitHub** and start a manual run with that
branch selected. For example, select `fix/python-github-mirror` to test mirror
changes before merging them into `master`. The workflow already exists in
`master`, as required for GitVerse to expose the manual-run button.

Manual runs check out the selected ref. The selection controls the script
version; the run still mirrors all source branches, tags and public releases.
Push, delete, release and scheduled runs continue using scripts from `master`,
including when their triggering branch or tag does not contain those scripts.

## Synchronization behavior

- Pushes, branch/tag deletion and release publication/editing trigger the mirror.
  An hourly run also reconciles removed releases, changed visibility and assets.
  It also covers changes on older branches/tags that do not contain this workflow.
- All events share one concurrency group with `cancel-in-progress: false`.
  The current run finishes before another run changes the same destination.
- Automatic runs use scripts from `master`, including for events on old tags;
  manual runs use scripts from the selected branch or tag.
  Checkout fetches full history so GitHub receives the complete commit graph.
- Only published releases with `is_authorized_only: false` are publicized.
  Drafts, restricted releases and removed releases lose any existing destination
  release, including its binaries; their Git tags are still mirrored.
- Titles, descriptions, prerelease flags and asset contents are synchronized.
  The newest stable source release by publication time becomes GitHub's latest
  release. Source authors, timestamps, download counts and discussions cannot be
  reproduced by creating a GitHub release.
- Source release inventories are validated before release pruning. Every removal
  candidate is checked directly by tag: only HTTP 404 or a validated nonpublic
  release authorizes deletion. Public releases skipped by shifting pagination
  are recovered into the sync. Independent confirmed revocations still run when
  another removal lookup fails; the run then reports the error and stops.
  Confirmed revocations run before reading unrelated asset manifests, so a broken
  asset endpoint does not retain a known restricted release in GitHub.
- Asset manifests are validated before asset updates. New releases remain drafts
  until their assets have been synchronized. Asset sizes and SHA-256 digests are
  checked; identical destination assets are kept, including when their API digest
  is absent.
- Source visibility is checked again before downloads, before target updates and
  before publication. A newly restricted or deleted source release loses its
  target release. Changes across two services cannot form an atomic transaction;
  subsequent runs reconcile changes made after the last check.
- Binary downloads and uploads are streamed. Each release's source files are
  staged and size-checked before replacing target assets; temporary disk space
  must accommodate that release's files plus one existing asset for comparison.
  Read requests retry transient failures with bounded backoff; writes are not
  retried automatically. Download redirects to another origin drop credentials,
  and HTTPS downloads cannot redirect to HTTP.
- Ordinary ASCII filenames are preserved. Names with special characters, leading
  or trailing punctuation, and the reserved `gitverse-` prefix use stable
  `gitverse-<SHA-256 of original filename>.<extension>` names instead. A short ASCII
  extension is retained; otherwise `.bin` is used. The label `gitverse:<original
  filename>` retains source identity. This avoids GitHub's filename normalization
  and collisions; pruning uses returned asset IDs rather than requested names.
- GitHub release API updates are not atomic. A failed replacement upload can
  leave a missing asset; fix the reported error and rerun. Ref updates normally
  use one atomic Git push. Namespace transitions such as `a` to `a/b` require a
  preliminary atomic deletion of obsolete conflicting refs, guarded by their
  observed SHAs (`--force-with-lease`). A rejected deletion stops the run. If the
  final push fails after deletion, obsolete conflicting refs remain removed until
  a successful retry installs their replacements.
- This mirrors Git refs and public releases. Issues, pull requests, repository
  settings, Git LFS storage and package/container registries are separate services.

## Local regression checks

Requirements: Bash, Python 3, Git and base64. Release tests exercise real HTTP
requests against a local API server; ref tests execute the helper against
disposable local Git repositories, including namespace transitions in both
directions. No real token or external network access is needed.

```bash
python3 -B -m unittest discover -s .gitverse/scripts/tests -v
python3 -B .gitverse/scripts/mirror-releases.py --help
bash -n .gitverse/scripts/mirror-refs.sh
```
