# Release Process

[Русская версия](release-process.ru-RU.md)

This document defines the maintainer workflow for long-lived branches, release
stabilization, publication, and hotfixes. External contributors should start
with [`CONTRIBUTING.md`](../../CONTRIBUTING.md).

## Branch Model

The repository uses three kinds of long-lived branches:

- `development` — active development and the target of ordinary pull requests;
- `release/release-<major>.<minor>.<patch>` — stabilization of a specific
  release;
- `master` — stable state published for external consumers.

Other long-lived branches are not used. Experiments belong in short-lived
branches and are either merged through a pull request or deleted.

Direct pushes and force pushes to `development`, `release/*`, and `master` are
prohibited. Every change reaches these branches through a reviewed pull request.

## Branch Protection

Configure GitVerse protection rules separately for `development`, `release/*`,
and `master`:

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
branches start from the latest `development` and return to `development` through
a pull request.

Large or controversial changes require an agreed GitVerse task and, when
appropriate, a specification and design under `docs/spec/` before
implementation.

`master` is not a base or target for ordinary development. `release/*` accepts
only stabilization work for that release.

## Cutting a Release

When the release scope is fixed, create a release branch from the latest tested
`development`:

```bash
git switch development
git pull --ff-only
git switch -c release/release-<major>.<minor>.<patch>
git push -u origin release/release-<major>.<minor>.<patch>
```

After the cut:

- new feature development continues in `development`;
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
merged, propagate the release branch back to `development` through another
pull request. Do not allow a fix to exist only in the release line.

Prefer merging the complete release branch into `development`. Cherry-pick an
individual fix only when the complete merge would introduce changes that must
not enter active development, and document the exception in the request.

## Publishing to `master`

When stabilization is complete:

1. verify the release checklist and required tests;
2. update release notes and upgrade documentation when applicable;
3. open a pull request from the release branch to `master`;
4. run coding-agent review and human review;
5. merge only after all required checks and approvals succeed;
6. tag the resulting commit as `v<major>.<minor>.<patch>`;
7. publish the corresponding GitVerse release and artifacts when applicable;
8. confirm that all release fixes are present in `development`.

`master` must contain only reviewed, published states. It must never move ahead
of the corresponding release branch through an ordinary feature request.

## Hotfixes

For a blocking defect in a published release:

1. identify the release branch corresponding to the published line;
2. create a short-lived `fix/*` branch from it;
3. open a reviewed pull request back to the release branch;
4. propagate the fix to `development` through a pull request;
5. publish the corrected release branch to `master` through a pull request;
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
- the release branch has been synchronized back to `development`;
- the `master` pull request is approved;
- the published commit is tagged with the intended semantic version.
