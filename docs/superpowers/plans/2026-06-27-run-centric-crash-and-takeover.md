# Run-Centric Crash Status And Takeover Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Add an explicit `CRASHED` runtime state, a run-centric human takeover state, and a conservative startup reconciliation policy without changing the flow YAML model.

**Architecture:** Keep the current flow contract unchanged: `human_approval` still exits only through `on_approve` or `on_rework`, and crash semantics stay entirely in the runtime layer. Extend runtime status vocabulary with `RunStatus.HUMAN_TAKEOVER`, `RunStatus.CRASHED`, `NodeExecutionStatus.CRASHED`, and `GateStatus.TAKEOVER_IN_PROGRESS`, then add three manual runtime actions: `start takeover`, `continue takeover`, and `recover crashed run`. Human takeover uses the existing `work_branch`: HGD creates a handoff snapshot commit, pushes that branch, stores takeover metadata in the gate payload, and later fetches the same branch back before applying the normal approve transition.

**Tech Stack:** Java 21, Spring Boot, JPA, existing runtime Git helpers, React + Vite frontend.

---

## Scope Check

This plan intentionally keeps the change inside runtime lifecycle and gate actions:

- no flow YAML changes
- no new node kinds
- no server-side IDE integration
- no git worktree migration
- no automatic crash resume in v1

The design assumes human takeover is available only from `human_approval` gates and only through the remote branch handoff model already agreed in the design discussion.

## Section 1: Status Model

### RunStatus

- `CREATED`
- `RUNNING`
- `WAITING_GATE`
- `HUMAN_TAKEOVER` new
- `WAITING_PUBLISH`
- `PUBLISH_FAILED`
- `CRASHED` new
- `COMPLETED`
- `FAILED`
- `CANCELLED`

### NodeExecutionStatus

- `CREATED`
- `RUNNING`
- `WAITING_GATE`
- `CRASHED` new
- `SUCCEEDED`
- `FAILED`
- `CANCELLED`

### GateStatus

- `AWAITING_INPUT`
- `AWAITING_DECISION`
- `TAKEOVER_IN_PROGRESS` new
- `SUBMITTED`
- `APPROVED`
- `REWORK_REQUESTED`
- `FAILED_VALIDATION`
- `CANCELLED`

### Why This Model

- `CRASHED` must exist on both run and node execution. A crashed run with a still-`RUNNING` last node would leave the UI and audit trail semantically inconsistent.
- `HUMAN_TAKEOVER` belongs on the run, not only on the gate. It describes the top-level execution state: the run is no longer merely waiting for review; it is temporarily owned by a human.
- `TAKEOVER_IN_PROGRESS` belongs on the gate so the current `human_approval` gate is distinguishable from a normal awaiting decision state.

### State Transitions

- `CREATED -> RUNNING`
  Current behavior, unchanged.
- `RUNNING -> WAITING_GATE`
  Current behavior when a gate opens, unchanged.
- `WAITING_GATE -> HUMAN_TAKEOVER`
  New transition. Allowed only for `human_approval` when gate status is `AWAITING_DECISION`.
- `HUMAN_TAKEOVER -> RUNNING`
  New transition. Triggered when the human presses continue, HGD fetches the run branch, validates the new head, marks the gate approved, and uses the existing `on_approve` path.
- `RUNNING -> CRASHED`
  New transition. Triggered only during startup reconciliation after backend restart.
- `CRASHED -> RUNNING`
  New transition. Manual operator recovery only; never automatic.
- `WAITING_PUBLISH`
  Must not be converted to `CRASHED` in v1 and must not auto-resume during startup reconciliation.

## File Structure

### Create

- `backend/src/main/java/ru/hgd/sdlc/application/execution/command/StartTakeoverCommand.java`
  Runtime command payload for starting takeover from an existing gate.
- `backend/src/main/java/ru/hgd/sdlc/application/execution/command/CompleteTakeoverCommand.java`
  Runtime command payload for continuing a run after a human has pushed commits to the run branch.
- `backend/src/main/java/ru/hgd/sdlc/application/execution/service/HumanTakeoverService.java`
  Main orchestration service for `start takeover` and `complete takeover`.
- `backend/src/main/java/ru/hgd/sdlc/application/execution/support/RunBranchSyncService.java`
  Shared Git helper for handoff snapshot commit, push, fetch, remote-head resolution, and resetting local workspace to fetched run-branch head.
- `backend/src/test/java/ru/hgd/sdlc/runtime/application/HumanTakeoverServiceTest.java`
  Focused application test coverage for takeover transitions and Git-side invariants.

### Modify

- `backend/src/main/java/ru/hgd/sdlc/domain/execution/RunStatus.java`
- `backend/src/main/java/ru/hgd/sdlc/domain/execution/NodeExecutionStatus.java`
- `backend/src/main/java/ru/hgd/sdlc/domain/execution/GateStatus.java`
- `backend/src/main/java/ru/hgd/sdlc/domain/execution/AuditEvent.java`
- `backend/src/main/java/ru/hgd/sdlc/domain/webhook/WebhookEvent.java`
- `backend/src/main/java/ru/hgd/sdlc/application/execution/RunStateTxService.java`
- `backend/src/main/java/ru/hgd/sdlc/application/execution/GateTxService.java`
- `backend/src/main/java/ru/hgd/sdlc/application/execution/port/in/ExecutionCommandUseCase.java`
- `backend/src/main/java/ru/hgd/sdlc/application/execution/service/RuntimeCommandService.java`
- `backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunLifecycleService.java`
- `backend/src/main/java/ru/hgd/sdlc/application/execution/RuntimeRecoveryInitializer.java`
- `backend/src/main/java/ru/hgd/sdlc/application/execution/service/GateDecisionService.java`
- `backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunPublishService.java`
- `backend/src/main/java/ru/hgd/sdlc/adapters/rest/runtime/RuntimeController.java`
- `backend/src/main/java/ru/hgd/sdlc/adapters/rest/runtime/RuntimeRestMapper.java`
- `backend/src/test/java/ru/hgd/sdlc/runtime/application/RunLifecycleServiceTest.java`
- `backend/src/test/java/ru/hgd/sdlc/runtime/RuntimeLifecycleMigrationTest.java`
- `backend/src/test/java/ru/hgd/sdlc/runtime/RuntimeGateDecisionServiceTest.java`
- `backend/src/test/java/ru/hgd/sdlc/runtime/RuntimeControllerTest.java`
- `frontend/src/components/StatusTag.jsx`
- `frontend/src/hooks/useRunPolling.js`
- `frontend/src/components/run/HumanGatePanel.jsx`
- `frontend/src/components/run/NodeDetailPanel.jsx`
- `frontend/src/pages/RunConsole.jsx`
- `frontend/src/pages/FlowDebugger.jsx`
- `frontend/src/pages/ProductPipelineMvp.jsx`

---

## Task 1: Add Runtime Status Vocabulary And External Surface

**Files:**
- Modify: `backend/src/main/java/ru/hgd/sdlc/domain/execution/RunStatus.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/domain/execution/NodeExecutionStatus.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/domain/execution/GateStatus.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/domain/execution/AuditEvent.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/domain/webhook/WebhookEvent.java`
- Modify: `frontend/src/components/StatusTag.jsx`
- Test: `backend/src/test/java/ru/hgd/sdlc/runtime/RuntimeControllerTest.java`

- [ ] Add `RunStatus.HUMAN_TAKEOVER` and `RunStatus.CRASHED`.
- [ ] Add `NodeExecutionStatus.CRASHED`.
- [ ] Add `GateStatus.TAKEOVER_IN_PROGRESS`.
- [ ] Add audit constants:
  - `run_crashed`
  - `human_takeover_started`
  - `human_takeover_completed`
  - `human_takeover_fetch_failed`
- [ ] Map the new audit events into webhook vocabulary only where they are useful externally:
  - `RUN_FAILED` must not be reused for `CRASHED`
  - add a distinct `RUN_CRASHED` webhook event
  - keep takeover events optional unless the UI or external hooks need them immediately
- [ ] Update frontend tone maps so:
  - `crashed` renders as error
  - `human_takeover` renders as warning/info
  - `takeover_in_progress` renders as warning
- [ ] Run focused compile/tests:
  - `cd /Users/nick/IdeaProjects/human-guided-development/backend && ./gradlew test --tests 'ru.hgd.sdlc.runtime.RuntimeControllerTest'`

### Acceptance Criteria

- Runtime API can return `crashed` and `human_takeover`.
- Node execution API can return `crashed`.
- Gate API can return `takeover_in_progress`.
- UI status chips do not fall back to neutral for the new statuses.

---

## Task 2: Replace Startup Auto-Resume With Crash Reconciliation

**Files:**
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunLifecycleService.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/RunStateTxService.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/RuntimeRecoveryInitializer.java`
- Test: `backend/src/test/java/ru/hgd/sdlc/runtime/RuntimeLifecycleMigrationTest.java`
- Test: `backend/src/test/java/ru/hgd/sdlc/runtime/application/RunLifecycleServiceTest.java`

- [ ] Replace the current `recoverActiveRuns()` behavior:
  - do not call `runTickSafely()` for `RUNNING`
  - do not auto-dispatch publish for `WAITING_PUBLISH`
  - leave `WAITING_GATE` untouched
- [ ] Add `RunStateTxService.markRunCrashed(...)` with these semantics:
  - only valid from `RunStatus.RUNNING`
  - set run status to `CRASHED`
  - set `finishedAt`
  - keep `currentNodeId`
  - keep publish state untouched
  - set `errorCode=RUNTIME_CRASHED`
  - set human-readable `errorMessage`
- [ ] In the same transaction, mark the latest node execution in `CREATED` or `RUNNING` as `NodeExecutionStatus.CRASHED`.
- [ ] Append `run_crashed` audit with payload:
  - previous run status
  - current node id
  - crashed node execution id if present
  - reason `backend_restart_reconciliation`
- [ ] Update `recoverActiveRuns()` to:
  - iterate `RUNNING`, `WAITING_GATE`, `WAITING_PUBLISH`
  - convert only `RUNNING` to `CRASHED`
  - emit `run_recovered` only for states intentionally left intact, or drop that event entirely if it becomes misleading
- [ ] Keep `resumeRun()` conservative:
  - `WAITING_PUBLISH` remains resumable only through explicit manual action
  - `CRASHED` is not auto-resumed during startup
  - `CRASHED` recovery must be exposed as a separate operator action, not silently folded into the existing resume semantics

### Acceptance Criteria

- Restarting the backend no longer resumes an in-flight `ai` or `command` node.
- A `RUNNING` run becomes `CRASHED` after startup reconciliation.
- `WAITING_GATE` and `WAITING_PUBLISH` do not change status during startup reconciliation.
- The latest open node execution is no longer left as `running` forever after a crash.

---

## Task 3: Add Run-Centric Human Takeover State Machine

**Files:**
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/GateTxService.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/RunStateTxService.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/service/GateDecisionService.java`
- Create: `backend/src/main/java/ru/hgd/sdlc/application/execution/command/StartTakeoverCommand.java`
- Create: `backend/src/main/java/ru/hgd/sdlc/application/execution/command/CompleteTakeoverCommand.java`
- Test: `backend/src/test/java/ru/hgd/sdlc/runtime/RuntimeGateDecisionServiceTest.java`

- [ ] Add `RunStateTxService.startHumanTakeover(...)`:
  - valid only when run is `WAITING_GATE`
  - set run status to `HUMAN_TAKEOVER`
- [ ] Add `GateTxService.startTakeover(...)`:
  - valid only for `GateKind.HUMAN_APPROVAL`
  - valid only when gate status is `AWAITING_DECISION`
  - set gate status to `TAKEOVER_IN_PROGRESS`
  - persist takeover metadata in `payload_json`
- [ ] Store takeover metadata in gate payload rather than adding schema columns:
  - `takeover_branch`
  - `takeover_base_head_sha`
  - `takeover_remote_name`
  - `takeover_started_by`
  - `takeover_started_at`
  - optional `takeover_snapshot_commit_sha`
- [ ] Add `RunStateTxService.completeHumanTakeover(...)`:
  - valid only from `HUMAN_TAKEOVER`
  - set run back to `RUNNING`
  - clear crash-related `errorCode/errorMessage` if any stale values exist
- [ ] Add a lightweight payload parser/helper inside `HumanTakeoverService` or `RuntimeRestMapper`; do not spread ad-hoc JSON key parsing across controller/service/UI code.

### Acceptance Criteria

- Starting takeover changes top-level run status to `human_takeover`.
- The current gate status changes to `takeover_in_progress`.
- The system can reconstruct branch name and baseline head SHA from persisted gate payload alone.
- No flow YAML or transition names change.

---

## Task 4: Implement Remote-Branch Handoff Git Operations

**Files:**
- Create: `backend/src/main/java/ru/hgd/sdlc/application/execution/support/RunBranchSyncService.java`
- Create: `backend/src/main/java/ru/hgd/sdlc/application/execution/service/HumanTakeoverService.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunPublishService.java`
- Test: `backend/src/test/java/ru/hgd/sdlc/runtime/application/HumanTakeoverServiceTest.java`
- Test: `backend/src/test/java/ru/hgd/sdlc/runtime/RuntimeGateDecisionServiceTest.java`

- [ ] Extract branch push/fetch primitives from `RunPublishService` into `RunBranchSyncService` instead of duplicating push logic.
- [ ] Reuse runtime local Git identity configuration from publish flow or move it into a shared helper.
- [ ] Implement `HumanTakeoverService.startTakeover(...)` with this sequence:
  1. verify run/gate/node states
  2. ensure local workspace is on `run.workBranch`
  3. create a handoff snapshot commit if workspace has uncommitted changes
  4. push `workBranch` to remote
  5. resolve pushed head SHA
  6. transition run/gate into takeover statuses
  7. audit `human_takeover_started`
- [ ] Implement `HumanTakeoverService.completeTakeover(...)` with this sequence:
  1. verify run is `HUMAN_TAKEOVER` and gate is `TAKEOVER_IN_PROGRESS`
  2. fetch remote `workBranch`
  3. resolve remote head SHA
  4. require remote head to be a descendant of `takeover_base_head_sha`
  5. require remote head to differ from `takeover_base_head_sha`, unless `force_continue_without_new_commit` is explicitly chosen in a later version
  6. reset local run workspace to fetched remote head
  7. mark gate `APPROVED` without creating an extra approve commit
  8. mark the gate node execution succeeded
  9. apply the normal `on_approve` transition
  10. audit `human_takeover_completed`
- [ ] On fetch/divergence errors, keep the run in `HUMAN_TAKEOVER` and audit `human_takeover_fetch_failed`.
- [ ] Do not reuse `GateApproveCommitService` on takeover completion; the human’s remote commits are already the authoritative changeset.

### Acceptance Criteria

- Takeover start produces a reachable remote branch for the human.
- Takeover completion refuses force-pushed/diverged history.
- HGD does not create an extra synthetic approval commit after the human returns.
- Continuing after takeover uses the existing `on_approve` handler path.

---

## Task 5: Add Manual Recovery For CRASHED Runs

**Files:**
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/RunStateTxService.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunLifecycleService.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/service/RuntimeCommandService.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/port/in/ExecutionCommandUseCase.java`
- Test: `backend/src/test/java/ru/hgd/sdlc/runtime/application/RunLifecycleServiceTest.java`
- Test: `backend/src/test/java/ru/hgd/sdlc/runtime/RuntimeLifecycleMigrationTest.java`

- [ ] Add `RunStateTxService.resetCrashedRunForRecovery(...)`:
  - valid only from `RunStatus.CRASHED`
  - clear `finishedAt`
  - clear `errorCode/errorMessage`
  - set status to `RUNNING`
  - keep `currentNodeId`
- [ ] Define node-side recovery behavior:
  - the latest `NodeExecutionStatus.CRASHED` entry remains historical
  - recovery creates a fresh execution when `RunStepService` re-enters the current node
  - do not mutate the old crashed node execution back to `RUNNING`
- [ ] In `RunLifecycleService`, add `recoverCrashedRun(UUID runId, User user)`:
  - validate current status is `CRASHED`
  - optionally validate current node still exists in the flow snapshot
  - transition through `resetCrashedRunForRecovery(...)`
  - invoke `runTickSafely(runId)` as the explicit operator-driven restart
- [ ] Append audit event for manual crash recovery with payload:
  - previous status `crashed`
  - resumed node id
  - actor id

### Acceptance Criteria

- `CRASHED -> RUNNING` is possible only through an explicit operator action.
- Recovering a crashed run does not rewrite history on the crashed node execution row.
- Recovery semantics are clearly different from startup reconciliation.

---

## Task 6: Extend Runtime Commands And REST API

**Files:**
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/port/in/ExecutionCommandUseCase.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/service/RuntimeCommandService.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/adapters/rest/runtime/RuntimeController.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/adapters/rest/runtime/RuntimeRestMapper.java`
- Test: `backend/src/test/java/ru/hgd/sdlc/runtime/RuntimeControllerTest.java`

- [ ] Extend `ExecutionCommandUseCase` with:
  - `GateActionResult startTakeover(UUID gateId, StartTakeoverCommand command, User user)`
  - `GateActionResult completeTakeover(UUID gateId, CompleteTakeoverCommand command, User user)`
  - `RunEntity recoverCrashedRun(UUID runId, User user)`
- [ ] Add controller endpoints:
  - `POST /api/gates/{gateId}/takeover/start`
  - `POST /api/gates/{gateId}/takeover/continue`
  - `POST /api/runs/{runId}/recover`
- [ ] Request contract for start takeover should be minimal:
  - `expected_gate_version`
  - optional `comment`
- [ ] Request contract for continue takeover should include:
  - `expected_gate_version`
  - optional `comment`
  - optional `expected_remote_head_sha` if UI wants optimistic concurrency
- [ ] Return existing `GateActionResponse`, with `next_run_status=human_takeover` on start and `next_run_status=running` on continue.
- [ ] Return normal `RunResponse` from `/runs/{runId}/recover`.
- [ ] Ensure role enforcement matches existing `approveGate` semantics: only users allowed to approve this gate may start or complete takeover.
- [ ] Restrict crash recovery to the same operator roles currently allowed to manage runtime runs.

### Acceptance Criteria

- Backend exposes explicit takeover actions; the UI does not need to overload `/approve`.
- Backend exposes an explicit crash recovery action; clients do not overload `/resume`.
- Gate version mismatch protection still applies.
- Unauthorized users cannot start or complete takeover.

---

## Task 7: Surface CRASHED And Takeover In The UI

**Files:**
- Modify: `frontend/src/hooks/useRunPolling.js`
- Modify: `frontend/src/components/run/HumanGatePanel.jsx`
- Modify: `frontend/src/components/run/NodeDetailPanel.jsx`
- Modify: `frontend/src/pages/RunConsole.jsx`
- Modify: `frontend/src/pages/FlowDebugger.jsx`
- Modify: `frontend/src/pages/ProductPipelineMvp.jsx`
- Test: manual frontend verification via `npm run build`

- [ ] Treat `human_takeover` as an active/polling run state.
- [ ] Treat `crashed` as non-active and failed-like in filters, chips, and summaries.
- [ ] In `HumanGatePanel`, for `human_approval` gates:
  - show `Start takeover` button when gate status is `awaiting_decision`
  - show takeover metadata when gate status is `takeover_in_progress`
  - show `Continue flow` button when branch instructions have been completed by the human
- [ ] In run details for `crashed` runs:
  - show `Recover run` action
  - show crashed node id / latest crashed execution details
  - show that restart did not auto-resume the run
- [ ] In run details, show:
  - branch name to edit
  - remote takeover instructions
  - baseline head SHA
  - crash reason / crashed node when run is `crashed`
- [ ] Group `crashed` together with failed-like statuses in list filters and overview cards.
- [ ] Do not add browser-IDE assumptions anywhere in the UI copy; instructions must describe local Git workflow against the remote branch.

### Acceptance Criteria

- Users can discover and trigger takeover from the existing gate UI.
- A crashed run is clearly distinguished from a normal failed run.
- Polling does not stop while a run is in `human_takeover`.
- `npm run build` succeeds after status and action wiring.

---

## Task 8: Regression Tests And Verification

**Files:**
- Modify: `backend/src/test/java/ru/hgd/sdlc/runtime/RuntimeLifecycleMigrationTest.java`
- Modify: `backend/src/test/java/ru/hgd/sdlc/runtime/RuntimeGateDecisionServiceTest.java`
- Modify: `backend/src/test/java/ru/hgd/sdlc/runtime/RuntimeControllerTest.java`
- Modify: `backend/src/test/java/ru/hgd/sdlc/runtime/application/RunLifecycleServiceTest.java`
- Create: `backend/src/test/java/ru/hgd/sdlc/runtime/application/HumanTakeoverServiceTest.java`

- [ ] Add startup reconciliation tests:
  - `RUNNING -> CRASHED`
  - `WAITING_GATE` unchanged
  - `WAITING_PUBLISH` unchanged
- [ ] Add explicit recovery tests:
  - `CRASHED -> RUNNING` through `/runs/{runId}/recover`
  - latest crashed node execution remains `crashed`
  - a new execution attempt is created after recovery
- [ ] Add gate tests:
  - start takeover only from `human_approval`
  - start takeover rejects `AWAITING_INPUT`
  - complete takeover rejects unchanged remote head
  - complete takeover rejects diverged/force-pushed remote head
  - complete takeover approves gate without synthetic HGD commit
- [ ] Add controller tests for both new endpoints and optimistic concurrency failures.
- [ ] Run backend verification:
  - `cd /Users/nick/IdeaProjects/human-guided-development/backend && ./gradlew test --tests 'ru.hgd.sdlc.runtime.RuntimeLifecycleMigrationTest' --tests 'ru.hgd.sdlc.runtime.RuntimeGateDecisionServiceTest' --tests 'ru.hgd.sdlc.runtime.RuntimeControllerTest' --tests 'ru.hgd.sdlc.runtime.application.RunLifecycleServiceTest' --tests 'ru.hgd.sdlc.runtime.application.HumanTakeoverServiceTest'`
- [ ] Run frontend verification:
  - `cd /Users/nick/IdeaProjects/human-guided-development/frontend && npm run build`

### Acceptance Criteria

- Crash reconciliation behavior is covered by tests.
- Takeover start/continue behavior is covered by tests.
- No existing approve/rework/input gate flows regress.

---

## Risks And Mitigations

| Risk | Probability | Impact | Mitigation |
|------|-------------|--------|------------|
| Takeover completion resets the local run workspace onto the wrong commit | medium | high | Require remote head to descend from stored baseline SHA before reset |
| Reusing publish Git helpers leaks publish-only assumptions into takeover | medium | medium | Extract shared branch sync helper instead of calling private publish methods indirectly |
| `CRASHED` becomes a dead-end operationally | low | high | Include explicit `/runs/{runId}/recover` operator path in the first implementation |
| UI keeps treating `human_takeover` as terminal and stops polling | high | medium | Update all `ACTIVE_RUN_STATUSES` arrays together and cover with manual verification |
| Gate payload JSON for takeover metadata becomes inconsistent across actions | medium | medium | Centralize read/write logic in one service/helper and test payload round-trip |

## Critical Points

- The highest-risk seam is takeover completion: it must fetch the remote branch and validate ancestry before mutating the local workspace.
- `GateApproveCommitService` must not be reused blindly on takeover completion, or HGD will create an extra commit after the human’s work.
- Startup reconciliation must stop auto-resuming `RUNNING`; otherwise the new `CRASHED` status is meaningless.
- Crash recovery must create a fresh execution attempt rather than rewriting the crashed execution row, or auditability will regress.

## Final Acceptance Checklist

- [ ] `RUNNING` runs become `CRASHED` after backend restart reconciliation instead of auto-resuming
- [ ] `WAITING_GATE` and `WAITING_PUBLISH` survive restart unchanged
- [ ] `CRASHED` runs can be restarted only through an explicit operator recovery action
- [ ] Human takeover is available only from `human_approval` gates
- [ ] Starting takeover pushes the run branch and persists takeover metadata
- [ ] Continuing takeover fetches human commits from the remote branch and resumes via `on_approve`
- [ ] No flow YAML or transition vocabulary changes were required
- [ ] `cd /Users/nick/IdeaProjects/human-guided-development/backend && ./gradlew test` passes
- [ ] `cd /Users/nick/IdeaProjects/human-guided-development/frontend && npm run build` passes
