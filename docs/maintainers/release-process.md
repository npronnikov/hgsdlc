# Release Process

[Русская версия](release-process.ru-RU.md)

This document defines the maintainer workflow for long-lived branches, release
stabilization, publication, and hotfixes. External contributors should start
with [`CONTRIBUTING.md`](../../CONTRIBUTING.md).

## Branch Model

The project follows GitHub Flow with one main branch:

- `master` — active development and the target of ordinary pull requests;
- `release/release-<major>.<minor>.<patch>` — internal branches the team uses
  to stabilize and maintain specific releases.

Contributors create short-lived branches from `master` and submit pull requests
back to `master`. Release branches belong to the internal maintainer process.

Other long-lived branches are not used. Experiments belong in short-lived
branches and are either merged through a pull request or deleted.

Direct pushes and force pushes to `master` and `release/*` are
prohibited. Every change reaches these branches through a reviewed pull request.

## Branch Protection

Configure GitVerse protection rules separately for `master` and `release/*`:

- prohibit direct and force pushes;
- require at least one human approval;
- prevent the author from approving or merging their own request;
- reset approvals after material new commits;
- block merging while changes are requested;
- require configured repository checks when GitVerse CI is enabled.

Where ownership boundaries are established, maintainers may add
`.gitverse/CODEOWNERS` and require approval from the relevant owners.

## Active Development

All ordinary feature, fix, refactoring, documentation, test, and maintenance
branches start from the latest `master` and return to `master` through
a pull request.

Large or controversial changes require an agreed GitVerse task and, when
appropriate, a specification and design under `docs/spec/` before
implementation.

`master` remains suitable for release as changes are merged. `release/*` accepts
only stabilization and maintenance work for that release.

## Cutting a Release

When the release scope is fixed, create a release branch from the latest tested
`master`:

```bash
git switch master
git pull --ff-only
git switch -c release/release-<major>.<minor>.<patch>
git push -u origin release/release-<major>.<minor>.<patch>
```

After the cut:

- new feature development continues in `master`;
- the release branch accepts only defect fixes, documentation, configuration,
  migration corrections, and release packaging;
- new features require explicit maintainer agreement and should normally wait
  for a later release.

## Stabilization Fixes

Create each stabilization fix from the relevant release branch:

```bash
git switch -c fix/short-description origin/release/release-<version>
```

Open a pull request back to that release branch. After it is reviewed and
merged, propagate the release branch back to `master` through another
pull request. Do not allow a fix to exist only in the release line.

Prefer merging the complete release branch into `master`. Cherry-pick an
individual fix only when the complete merge would introduce changes that must
not enter active development, and document the exception in the request.

## Publishing a Release

When stabilization is complete:

1. verify the release checklist and required tests;
2. update release notes and upgrade documentation when applicable;
3. confirm that release fixes have reached `master` through reviewed pull requests;
4. run coding-agent review and human review for the release;
5. publish only after all required checks and approvals succeed;
6. tag the verified release-branch commit as `v<major>.<minor>.<patch>`;
7. publish the corresponding GitVerse release and artifacts when applicable;
8. confirm that all release fixes are present in `master`.

A release identifies the tested commit on its release branch. `master` can
continue receiving reviewed changes for later releases; merging into `master`
does not itself publish a release.

## Hotfixes

For a blocking defect in a published release:

1. identify the release branch corresponding to the published line;
2. create a short-lived `fix/*` branch from it;
3. open a reviewed pull request back to the release branch;
4. propagate the fix to `master` through a pull request;
5. verify and publish the corrected release from its release branch;
6. create the new patch tag and update the release notes.

For a blocking defect found before publication, follow the same stabilization
flow but do not publish or tag until the release has passed verification again.

## Review Policy

Every release, hotfix, database migration, security-sensitive change, access
control change, and critical user journey requires both coding-agent review and
human review. Maintainers run the coding-agent review and record its result in
the pull request. A human maintainer remains responsible for the final
decision.

A request cannot be merged when:

- the agent or human review reports an unresolved blocking or high-severity
  defect;
- required tests are missing or failing;
- migration compatibility or rollback is unclear;
- the change breaks the agreed scope or release contents;
- documentation or release notes required by the change are missing.

## Release Checklist

Before publication, confirm that:

- the release scope is frozen and documented;
- backend and frontend builds and tests pass;
- critical user journeys pass end-to-end testing;
- database migrations are ordered, registered, and tested;
- security-sensitive changes received focused review;
- configuration examples and upgrade instructions are current;
- no development credentials or secrets are included;
- release notes describe features, fixes, breaking changes, and known issues;
- the release branch has been synchronized back to `master`;
- pull requests carrying release fixes into `master` are approved and merged;
- the published commit is tagged with the intended semantic version.
