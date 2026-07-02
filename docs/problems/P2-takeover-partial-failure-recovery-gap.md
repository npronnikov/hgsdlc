# P2: Takeover Partial-Failure Recovery Gap

## Summary

Current human takeover flow has no reliable recovery model for partial failures between Git side effects and runtime state transitions.

The system stores takeover metadata, but does not distinguish between:

- takeover command is still actively running
- takeover command crashed and needs resume
- Git part already succeeded and only DB finalization remains

Because of this, certain `run.status` / `gate.status` combinations become stuck or misleading.

## Current Behavior

### Backend

- `startTakeover()` accepts only:
  - `run.status == WAITING_GATE`
  - `gate.status == AWAITING_DECISION`
- `completeTakeover()` accepts only:
  - `run.status == HUMAN_TAKEOVER`
  - `gate.status == TAKEOVER_IN_PROGRESS`

- `startTakeover()` performs Git side effects first:
  - checkout
  - git identity config
  - snapshot commit
  - push
  - resolve head
  - only then updates `run` and `gate`

- `completeTakeover()` performs Git sync first:
  - fetch
  - validation
  - reset/clean
  - only then finalizes `gate`, `run`, and node execution

- `gate.payload` stores factual takeover metadata:
  - `takeover_branch`
  - `takeover_base_head_sha`
  - `takeover_snapshot_commit_sha`
  - `takeover_remote_head_sha`

- There is no durable marker for:
  - command currently active
  - command interrupted
  - DB finalization pending

### Frontend

- UI treats takeover as active when either:
  - `gate.status == takeover_in_progress`
  - or `run.status == human_takeover`

- `Human Takeover` button is shown only for:
  - `run=waiting_gate`
  - `gate=awaiting_decision`

- `End Takeover` is shown for any active takeover state inferred above.

## Concrete Failure Window

If `startTakeover()` crashes after `runStateTxService.startHumanTakeover(...)` but before `gateTxService.startTakeover(...)`, the system can end up in:

- `run.status = HUMAN_TAKEOVER`
- `gate.status = AWAITING_DECISION`

Effects:

- UI already considers takeover active and shows `End Takeover`
- backend `completeTakeover()` rejects it because gate is not `TAKEOVER_IN_PROGRESS`
- backend `startTakeover()` rejects it because run is no longer `WAITING_GATE`

This is a stuck state without explicit recovery semantics.

## Non-Idempotent Part

The narrow non-idempotent step is snapshot commit creation during `startTakeover()`.

`createHandoffSnapshotCommitIfNeeded(...)` does:

- `git add -A`
- `git commit --allow-empty`

So a retry can create a second handoff snapshot commit even if the workspace has not changed.

By contrast, completion-side `fetch/reset/clean` is much closer to replay-safe under the project invariant that nobody mutates the run workspace between crash and recovery.

## What Is Not The Problem

This problem is not primarily about `.hgsdlc` artifacts being deleted by `reset --hard`.

Current code already excludes `.hgsdlc` from cleanup with:

- `git clean -fd -e .hgsdlc/`

So the real issue is recovery semantics, not runtime-scope artifact preservation.

## Root Cause

The coarse statuses:

- `WAITING_GATE`
- `HUMAN_TAKEOVER`
- `TAKEOVER_IN_PROGRESS`
- `APPROVED`

are not sufficient to represent all takeover transition windows.

And current implementation has no second signal such as:

- active operation lease / heartbeat
- explicit recovery phase
- pending-finalization marker

Without one of those, the system cannot tell whether takeover is:

- still executing
- interrupted
- ready to resume

## Recommended Direction

Without adding new enum statuses, recovery should rely on:

- existing coarse `run.status` / `gate.status`
- factual takeover markers already natural for payload
- one additional notion of active-vs-interrupted operation, if exact resume UX is required

At minimum:

- make `startTakeover()` restartable from `run=HUMAN_TAKEOVER + gate=AWAITING_DECISION`
- reuse stored `takeover_snapshot_commit_sha` to avoid duplicate snapshot commits
- make `completeTakeover()` deterministic when `takeover_remote_head_sha` is already persisted

