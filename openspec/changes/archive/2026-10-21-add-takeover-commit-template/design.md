# Design

## Context

See `proposal.md` for motivation and `specs/project-publication-templates/spec.md` for the behavior contract. `ProjectPublicationTemplateService` currently resolves and validates four database-backed FreeMarker templates. `HumanTakeoverService.startRepositoryTakeover` calls `RunBranchSyncService.createHandoffSnapshotCommitIfNeeded` for every repository in both takeover modes, then pushes only in External IDE mode. `RunBranchSyncService` currently assembles the snapshot message directly. Project settings holds the four editors as one form and resets them together.

## Goals / Non-Goals

**Goals:** Preserve the existing snapshot message as a file-backed packaged default, keep a single effective template set per project, and avoid changes to the message during a multi-repository takeover start.

**Non-Goals:** Change when snapshot commits are created, push Browser Editor branches, or alter the separate approval commit template. Widening the takeover render context to match the approval context does not change the approval template or its own context.

## Decisions

### Extend the existing template set and API

Add `takeover_snapshot_commit_message_template` and its default indicator to the service result, REST request/response, entity, and frontend form. Add `runtime/takeover-snapshot-commit-message-template.md` and load it through `ProjectPublicationTemplateService` with the same resource-loading path as the other four defaults. The render context mirrors the human-approval commit template — `StepContextResolver` output (`run`, `env`, `step.<node_id>.<field>`) plus `run.work_branch`, a `gate` map, and `comment` — extended with the takeover-specific `takeover` root, so an author moving between the two editors does not meet a different variable surface. The file expresses the current subject and optional trailers; there is no hard-coded fallback message. The existing endpoint requires all five fields and retains atomic save/reset semantics. A separate takeover settings endpoint would duplicate authorization and reset behavior.

### Resolve and render before Git mutation

At takeover start, ask `RunBranchSyncService.hasUncommittedChanges` once per repository and keep the dirty aliases. If none are dirty, do not render the template. Otherwise resolve the project's effective set once and render the takeover template once. The loop then calls `createHandoffSnapshotCommit` only for the dirty aliases, so `git status` runs exactly once per repository instead of once in the orchestration and again inside the Git service, and the Git service never receives an absent message. `createHandoffSnapshotCommit` keeps a non-blank precondition as a caller-contract check and retains commit/push ordering. Rendering before the first commit prevents a bad template from creating only part of a multi-repository snapshot. The trade-off is that a repository turning dirty between its check and its commit is not snapshotted in that attempt; the window sits inside the run workflow lock with the run parked at a gate, and the changes stay in the working tree for the person taking over. The other publication templates are not rendered or changed by this path. Keeping rendering in the application orchestration avoids making the Git service responsible for project template selection.

### Extend the unreleased table definition

Add a non-null takeover template column to the existing `106-project-publication-templates.sql` `CREATE TABLE` statement before its first release. Do not add a new changeset or data backfill. A project without a stored row continues to resolve all five packaged resource files; a saved row contains all five submitted values.

### Extend the existing settings form

Add the fifth field to the shared editor field list, default flags, API payload, labels, hints, and restore confirmation. The section-level FreeMarker root list distinguishes roots shared by every commit template from `approver` and `takeover`, which exist only in their own template. The existing generation checks and baseline comparison then protect the new editor from stale save/reset responses. Use localization keys in both `ru.json` and `en.json`; the hint names the takeover variables and explains that the snapshot commit is conditional.

## Risks / Trade-offs

- A project template can be syntactically valid but fail with runtime values. Render before Git mutation and report the error so the user can correct the template and retry.
- Editing the unreleased `106` changeset changes its checksum for development databases that already applied it. Those databases need a local rebuild or equivalent development reset before running the updated backend; no production data migration is part of this change.
- The packaged default must remain the source of truth for projects without overrides. Test that the service returns the resource file contents and that rendering preserves the current message.
