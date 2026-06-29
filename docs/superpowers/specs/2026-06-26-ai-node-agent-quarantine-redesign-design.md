# AI Node Agent Quarantine Redesign

**Date:** 2026-06-26

**Status:** Approved input captured from task statement

## Goal

Redesign agent-file quarantine so runtime-owned agent files for an AI node never coexist in the same project root paths with project-owned agent files from the repository.

The redesign must enforce a strict view switch:

- `project view`: repository-owned agent files are visible
- `runtime view`: node-local runtime agent files are visible

At any moment only one owner may exist for the same root path.

## Scope

Quarantine applies only to `AI` nodes.

`command` nodes stay on the normal project workspace view:

- no quarantine
- no runtime agent root materialization
- no `.qwen` / `QWEN.md` / `AGENT.md` switching
- checkpoint and execution keep their current project-view behavior

This rule is architectural, not an optimization.

## Target Behavior

### AI node lifecycle

1. Workspace starts in `project view`.
2. Pre-attempt checkpoint is created while still in `project view`.
3. Project-owned agent paths are moved to quarantine.
4. Runtime-owned agent root is materialized for the current AI node.
5. AI node executes in `runtime view`.
6. Runtime-owned agent root is deleted completely.
7. Quarantined project-owned paths are restored.
8. Workspace returns to `project view`.

### Quarantined paths

For `qwen` the runtime always switches `.qwen`.

Markdown rule files remain controlled by existing rules policy:

- `flow_only`
- `project_only`
- `smart`

Under this redesign, rules policy affects only whether markdown rule files are included in quarantine. It does not change the ownership model.

## State Model

The manifest-style runtime ownership state machine must be removed.

Do not model:

- `TRACKED_ORIGINAL`
- `UNTRACKED_ORIGINAL`
- `RUNTIME_OWNED`
- `REGISTERED`
- `QUARANTINED`
- `RESTORED`

Needed operations:

1. hide project-owned paths in quarantine
2. restore project-owned paths from quarantine
3. materialize runtime paths after quarantine
4. delete runtime paths before restore

Runtime files are disposable node-local artifacts. They are not tracked as durable quarantine state.

## Invariants

The redesign must guarantee:

- In project root, for any agent root path, either project-owned content exists or runtime-owned content exists, never both.
- Runtime agent state does not survive AI node completion.
- Re-entering an AI node always rematerializes runtime agent files from scratch.
- Repository content under agent roots such as `.qwen/skills/...` never mixes with runtime skills.
- `command` nodes never use quarantine.
- AI-node checkpoint creation always happens in `project view`.

## Error Handling

If failure happens:

- after quarantine
- during runtime materialization
- during AI execution
- during cleanup

the runtime must perform best-effort recovery:

1. delete runtime agent root
2. restore quarantined project-owned files

If restore fails, the run must fail explicitly with a quarantine/restore error. The runtime must not hang or silently continue with a hybrid workspace.

## Multi-Agent Requirement

Although the motivating example is `qwen`, the implementation must preserve the same ownership model for every supported coding agent:

- `qwen`
- `claude`
- `gigacode`
- `codex`

Agent-specific differences may remain only in path resolution:

- runtime root directory name
- primary markdown file name
- shared markdown file name if applicable
- rules-policy coverage

The lifecycle and ownership invariants must be shared across all coding agents.

## Design Consequences For Current Code

The current runtime uses a manifest-driven quarantine model with explicit runtime-owned registration and temporary `git-clean` restoration before snapshot/publish. That model is the source of the current complexity and must be replaced, not extended.

The redesign therefore implies:

- checkpoint no longer depends on temporarily reconstructing a clean view from mixed ownership state
- runtime view cleanup removes the whole runtime agent root before restore
- quarantine service becomes a view switcher instead of a manifest state machine
- tests must prove that command nodes bypass quarantine completely

## Acceptance Signals

The redesign is complete when:

- AI-node checkpoint is created before quarantine
- runtime `.qwen` never overlaps with repo `.qwen`
- repo-owned agent files are restored byte-for-byte after AI node completion
- command-node execution and checkpoint behavior remain on plain project view
- all supported coding agents use the same lifecycle contract
