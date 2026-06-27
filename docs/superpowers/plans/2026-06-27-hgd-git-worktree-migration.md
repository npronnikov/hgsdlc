# HGD Git Worktree Migration Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Replace HGD's per-run `git clone` bootstrap with per-run `git worktree` over one persistent project repository, while preserving current runtime behavior and adding only the minimum lifecycle controls needed for safe operation.

**Architecture:** Keep HGD's current runtime shape: one run still owns one writable workspace, `.hgsdlc` still lives inside that workspace, and all existing node/git logic still works against a single `workingDirectory`. The only structural shift is that the run workspace is now a git worktree cut from a persistent parent repo stored on `projects.repo_path`. Startup recovery becomes explicit (`RUNNING -> CRASHED`), cleanup becomes git-aware, and the future human handoff path is preserved by keeping a single concrete workspace path per run and not overloading `WAITING_GATE`.

**Tech Stack:** Java 21, Spring Boot, JPA, Liquibase, native `git` through ports/adapters, existing backend runtime services, existing React runtime screens.

---

## Scope Check

This plan intentionally keeps the migration small:

- persistent per-project parent repositories
- per-run `git worktree add/remove/list/prune`
- safe startup reconciliation
- simple global admission cap
- worktree-aware purge/GC
- runtime API/UI updates for `CRASHED`

This plan intentionally does **not** import MAIster-only complexity:

- no `runs.worktree_path`
- no separate workspace table
- no shared-tree orchestration
- no startup live-run registry
- no new queue/pending state
- no project API exposure of internal parent-repo paths

## Simplified Decisions

- **Decision 1: add `projects.repo_path`; do not add `runs.worktree_path`.**
  HGD needs one persistent parent repo per project, so `projects.repo_path` is required. A run already has `workspace_root`, and that path can remain the single canonical path to the actual worktree. Adding `runs.worktree_path` would only duplicate the same absolute path without adding behavior.

- **Decision 2: keep `.hgsdlc` inside the worktree root.**
  `RunWorkspacePaths.resolveProjectScopeRoot()` remains identity and `resolveRunScopeRoot()` remains `<workspace_root>/.hgsdlc`. This keeps artifact, checkpoint, log, and prompt code stable.

- **Decision 3: add a thin `WorktreePort`, not a large git abstraction.**
  HGD needs only `add/remove/list/prune` plus one helper to resolve real git metadata paths inside a worktree. Parent-repo sync, branch validation, and dirty checks stay in application services.

- **Decision 4: fix git-exclude handling for worktrees.**
  In a worktree, `.git` is a file, not a directory. `RunWorkspaceBootstrap.ensureRuntimeMetadataIgnored(...)` must stop writing to `<workspace>/.git/info/exclude` directly and instead resolve the real path through `git rev-parse --git-path info/exclude`.

- **Decision 5: startup recovery becomes explicit, not optimistic.**
  Today backend restart blindly replays `RUNNING`. That is unsafe for half-executed AI/CLI nodes. The migration introduces `CRASHED` and uses a strict startup allow-list:
  - `CREATED` -> safe redispatch
  - `RUNNING` -> mark `CRASHED`
  - `WAITING_GATE` -> leave untouched
  - `WAITING_PUBLISH` -> safe redispatch

- **Decision 6: admission cap stays simple.**
  Use a single in-memory serialized admission gate for fresh launches only. Count `CREATED` and `RUNNING`. Do not count `WAITING_GATE`, because it is idle review, not active execution.

- **Decision 7: cleanup must be git-aware.**
  Wherever a run workspace is a registered worktree, cleanup must use `git worktree remove` and `git worktree prune`, never raw recursive filesystem deletion.

- **Decision 8: preserve future human handoff by keeping one real workspace per run and not overloading `WAITING_GATE`.**
  This migration should not invent handoff behavior now. Later, when a human actually takes ownership of the worktree and edits it locally, that should be represented by a distinct future status such as `HUMAN_WORKING`, not by reusing `WAITING_GATE`. The current migration remains compatible with that future because the run already has exactly one stable workspace path.

## What Was Studied

Primary HGD seams:

- `backend/src/main/java/ru/hgd/sdlc/application/execution/support/RunWorkspaceBootstrap.java`
- `backend/src/main/java/ru/hgd/sdlc/application/execution/support/WorkBranchService.java`
- `backend/src/main/java/ru/hgd/sdlc/application/execution/support/RunWorkspacePaths.java`
- `backend/src/main/java/ru/hgd/sdlc/application/execution/support/RevisitWorkspaceService.java`
- `backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunLifecycleService.java`
- `backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunCleanupService.java`
- `backend/src/main/java/ru/hgd/sdlc/application/execution/RuntimeRecoveryInitializer.java`
- `backend/src/main/java/ru/hgd/sdlc/application/benchmark/BenchmarkService.java`
- `backend/src/main/java/ru/hgd/sdlc/application/dashboard/OverviewService.java`

Reference MAIster ideas worth copying:

- thin `git worktree` wrapper
- startup reconcile allow-list
- git-aware workspace removal

## File Structure

- Create: `backend/src/main/resources/db/changelog/065-runtime-git-worktree.sql`
- Create: `backend/src/main/java/ru/hgd/sdlc/application/shared/port/out/WorktreePort.java`
- Create: `backend/src/main/java/ru/hgd/sdlc/adapters/plugin/shared/DefaultWorktreeAdapter.java`
- Create: `backend/src/main/java/ru/hgd/sdlc/application/execution/support/ProjectRepoWorkspaceService.java`
- Create: `backend/src/main/java/ru/hgd/sdlc/application/execution/support/RunAdmissionService.java`
- Create: `backend/src/main/java/ru/hgd/sdlc/application/execution/support/RunStartupReconciliationService.java`
- Create: `backend/src/main/java/ru/hgd/sdlc/application/execution/support/RunWorktreeGcService.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/domain/project/Project.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/domain/execution/RunStatus.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/domain/execution/AuditEvent.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/domain/webhook/WebhookEvent.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/project/port/out/ProjectRepository.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/adapters/persistence/project/ProjectRepositoryImpl.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/adapters/persistence/project/ProjectJpaRepository.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/support/RunWorkspacePaths.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/support/WorkBranchService.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/support/RunWorkspaceBootstrap.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/support/RevisitWorkspaceService.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunLifecycleService.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/RunStateTxService.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunCleanupService.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunScheduleService.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunScheduleDispatchJob.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/RuntimeRecoveryInitializer.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/service/RuntimeCommandService.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/port/in/ExecutionCommandUseCase.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/benchmark/BenchmarkService.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/dashboard/OverviewService.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/adapters/rest/runtime/RuntimeController.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/adapters/rest/runtime/RuntimeRestMapper.java`
- Modify: `frontend/src/components/StatusTag.jsx`
- Modify: `frontend/src/components/run/NodeDetailPanel.jsx`
- Modify: `frontend/src/hooks/useRunPolling.js`
- Modify: `frontend/src/pages/FlowDebugger.jsx`
- Modify: `frontend/src/pages/RunConsole.jsx`
- Modify: `frontend/src/pages/ProductPipelineMvp.jsx`
- Modify: `frontend/src/pages/DeltaSummary.jsx`

---

## Task 1: Add The Minimal Persistent Model

**Files:**
- Create: `backend/src/main/resources/db/changelog/065-runtime-git-worktree.sql`
- Modify: `backend/src/main/resources/db/changelog/db.changelog-master.yaml`
- Modify: `backend/src/main/java/ru/hgd/sdlc/domain/project/Project.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/domain/execution/RunStatus.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/domain/execution/AuditEvent.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/domain/webhook/WebhookEvent.java`

- [ ] Add `projects.repo_path` in Liquibase and register the migration.
- [ ] Add `Project.repoPath`.
- [ ] Add `RunStatus.CRASHED`.
- [ ] Add `run_crashed` audit/webhook vocabulary.
- [ ] Run `cd /Users/nick/IdeaProjects/human-guided-development/backend && ./gradlew compileJava`.
- [ ] Commit with `feat(runtime): add parent repo path and crashed status`.

### Acceptance Criteria

- Parent repo path is persisted on projects.
- Backend can represent `CRASHED`.
- No `runs.worktree_path` field is introduced.

---

## Task 2: Introduce `WorktreePort` And Parent-Repo Management

**Files:**
- Create: `backend/src/main/java/ru/hgd/sdlc/application/shared/port/out/WorktreePort.java`
- Create: `backend/src/main/java/ru/hgd/sdlc/adapters/plugin/shared/DefaultWorktreeAdapter.java`
- Create: `backend/src/main/java/ru/hgd/sdlc/application/execution/support/ProjectRepoWorkspaceService.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/project/port/out/ProjectRepository.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/adapters/persistence/project/ProjectRepositoryImpl.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/adapters/persistence/project/ProjectJpaRepository.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/bootstrap/PluginAdaptersConfig.java`

- [ ] Add `WorktreePort` with `add/remove/list/prune/resolveGitPath`.
- [ ] Implement `DefaultWorktreeAdapter` via `git worktree ...` and `git rev-parse --git-path`.
- [ ] Add `ProjectRepoWorkspaceService` to provision `<workspace_root>/projects/<projectId>/repo`, persist `repo_path`, ensure the local repo's `origin` URL matches the current `project.repoUrl`, fetch `origin`, validate target branch, and resolve the worktree start point.
- [ ] Handle both repo bootstrap cases explicitly: `repo_path` is null, and `repo_path` points to a missing/broken local directory.
- [ ] Keep `repo_path` internal to backend code; do not expand the public project REST contract in this migration.
- [ ] Run targeted adapter tests.
- [ ] Commit with `feat(runtime): add git worktree adapter`.

### Acceptance Criteria

- HGD has a thin git-worktree seam.
- Parent repo lifecycle is separated from per-run worktree lifecycle.
- No runtime code shells `git worktree` directly outside the adapter/service seam.

---

## Task 3: Replace Per-Run Clone With Per-Run Worktree

**Files:**
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/support/RunWorkspacePaths.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/support/WorkBranchService.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/support/RunWorkspaceBootstrap.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunLifecycleService.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/support/RevisitWorkspaceService.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/benchmark/BenchmarkService.java`

- [ ] Keep `workspace_root` as the canonical run workspace path and move new default locations under `<workspace_root>/worktrees/<runId>`.
- [ ] Replace `git clone` in `WorkBranchService.runGitCheckout(...)` with `projectRepoWorkspaceService.ensureProjectRepoReady(...)` plus `worktreePort.add(...)`.
- [ ] Remove raw pre-checkout deletion of the project root.
- [ ] Preserve current work-branch uniqueness and handle stale branch reuse safely.
- [ ] Update `RunWorkspaceBootstrap.ensureRuntimeMetadataIgnored(...)` to resolve `info/exclude` through git.
- [ ] Verify `RevisitWorkspaceService` still performs only run-local git operations inside the worktree.
- [ ] Replace direct benchmark workspace path construction (`Path.of(workspaceRoot).resolve(runId)`) with `RunWorkspacePaths`, so benchmark-created runtime runs follow the same layout and do not break when the default path becomes `<workspace_root>/worktrees/<runId>`.
- [ ] Run focused runtime tests for review/publish/revisit flows.
- [ ] Commit with `refactor(runtime): bootstrap runs from git worktrees`.

### Acceptance Criteria

- Starting a run creates a git worktree, not a fresh clone.
- `.hgsdlc` still lives inside the run workspace.
- Existing git-based runtime flows still operate against one run-local cwd.

---

## Task 4: Add A Small Global Admission Cap

**Files:**
- Create: `backend/src/main/java/ru/hgd/sdlc/application/execution/support/RunAdmissionService.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunLifecycleService.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunScheduleService.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/settings/SettingsService.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/settings/SystemSettingStore.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/settings/RuntimeSettingsAssembler.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/adapters/rest/settings/SettingsController.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/adapters/rest/settings/SettingsRestMapper.java`
- Modify: `frontend/src/pages/Settings.jsx`

- [ ] Add `runtime.max_concurrent_runs` with a small default such as `3`.
- [ ] Implement a serialized `admitAndCreate(...)` service that counts `CREATED` + `RUNNING`.
- [ ] Wrap fresh launch creation in that admission gate.
- [ ] Keep startup recovery out of the admission gate.
- [ ] Do not count `WAITING_GATE` toward capacity.
- [ ] Keep schedule-overlap semantics separate from the global cap: do **not** silently reuse the new admission-status set for `RunScheduleService.hasActiveRun(...)` unless product semantics are intentionally changed.
- [ ] Run settings and scheduling tests.
- [ ] Commit with `feat(runtime): add global run admission cap`.

### Acceptance Criteria

- Fresh launches are rejected when capacity is full.
- Review-paused runs do not consume execution slots.
- No new queue state is introduced.

---

## Task 5: Replace Blind Startup Replay With Reconciliation

**Files:**
- Create: `backend/src/main/java/ru/hgd/sdlc/application/execution/support/RunStartupReconciliationService.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/RuntimeRecoveryInitializer.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunLifecycleService.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/service/RuntimeCommandService.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/port/in/ExecutionCommandUseCase.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/RunStateTxService.java`

- [ ] Remove the current `recoverActiveRuns()` auto-replay behavior for `RUNNING`.
- [ ] Add a startup reconciliation service with the strict allow-list:
  - `CREATED` -> dispatch start
  - `RUNNING` -> mark `CRASHED`
  - `WAITING_GATE` -> no-op
  - `WAITING_PUBLISH` -> dispatch publish
- [ ] Add transactional `markRunCrashed(...)` in `RunStateTxService`.
- [ ] Do **not** add `ActiveRunRegistry`; it adds no value for cold-start-only reconciliation.
- [ ] Rewrite recovery tests around the new contract.
- [ ] Commit with `fix(runtime): reconcile orphaned runs on startup`.

### Acceptance Criteria

- Backend no longer blindly resumes `RUNNING` after restart.
- Orphaned running runs become `CRASHED`.
- Review-paused and publish-paused runs retain correct behavior.

---

## Task 6: Make Purge And GC Worktree-Aware

**Files:**
- Create: `backend/src/main/java/ru/hgd/sdlc/application/execution/support/RunWorktreeGcService.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunCleanupService.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunScheduleDispatchJob.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/support/AgentWorkspaceQuarantineService.java`

- [ ] Replace raw recursive deletion with `git worktree remove` + `prune` wherever the workspace is a registered worktree.
- [ ] Keep raw delete only for legacy non-worktree directories.
- [ ] Add TTL-based GC for terminal worktrees.
- [ ] Always skip `CRASHED` worktrees.
- [ ] Ensure quarantine code deletes only agent-owned subpaths, never the entire worktree root.
- [ ] Run cleanup/GC tests.
- [ ] Commit with `feat(runtime): add worktree-aware cleanup`.

### Acceptance Criteria

- Purge is git-aware for worktree-backed runs.
- Old terminal worktrees are reclaimed automatically.
- Crashed worktrees remain available for inspection and future human handoff flows.

---

## Task 7: Surface `CRASHED` In API And UI

**Files:**
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/dashboard/OverviewService.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/benchmark/BenchmarkService.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/adapters/rest/runtime/RuntimeController.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/adapters/rest/runtime/RuntimeRestMapper.java`
- Modify: `backend/src/test/java/ru/hgd/sdlc/runtime/RuntimeControllerTest.java`
- Modify: `backend/src/test/java/ru/hgd/sdlc/runtime/RuntimeApiContractTest.java`
- Modify: `frontend/src/components/StatusTag.jsx`
- Modify: `frontend/src/components/run/NodeDetailPanel.jsx`
- Modify: `frontend/src/hooks/useRunPolling.js`
- Modify: `frontend/src/pages/FlowDebugger.jsx`
- Modify: `frontend/src/pages/RunConsole.jsx`
- Modify: `frontend/src/pages/ProductPipelineMvp.jsx`
- Modify: `frontend/src/pages/DeltaSummary.jsx`

- [ ] Keep exposing `workspace_root` as the run workspace path; do not add `worktree_path`.
- [ ] Add `crashed` to backend contract tests and frontend status groupings.
- [ ] Update backend read models that classify runs by status without compile-time exhaustiveness, especially `OverviewService` failed/active buckets and `BenchmarkService` terminal/waiting logic.
- [ ] Show `workspace_root` in runtime views as the operator-visible path to the real worktree.
- [ ] Audit duplicated frontend status handling, not just top-level pages: `RunConsole`, `NodeDetailPanel`, `StatusTag`, `FlowDebugger`, and polling/activity helpers must not treat `crashed` as active and must render it consistently as a failure-like terminal state.
- [ ] Run backend contract tests and `frontend` build.
- [ ] Commit with `feat(runtime): expose crashed runtime state`.

### Acceptance Criteria

- Operators can see that a run crashed.
- Operators can still see the one canonical workspace path to inspect.
- No duplicate path field is introduced in the public runtime API.

---

## Task 8: End-To-End Verification

**Files:**
- Modify tests as needed under `backend/src/test/java/ru/hgd/sdlc/runtime/`

- [ ] Add one real-git lifecycle integration test: project repo provision -> worktree bootstrap -> terminal run -> git-aware cleanup.
- [ ] Add one restart integration test: persisted `RUNNING` row -> backend restart -> `CRASHED`.
- [ ] Run `cd /Users/nick/IdeaProjects/human-guided-development/backend && ./gradlew test`.
- [ ] Run `cd /Users/nick/IdeaProjects/human-guided-development/frontend && npm run build`.
- [ ] Commit final fallout with `test(runtime): verify git worktree migration`.

### Acceptance Criteria

- The migration works end-to-end with real git operations.
- Startup recovery behavior is explicit and safe.
- The resulting design stays compatible with a future `HUMAN_WORKING` handoff state.

---

## Risks And Guardrails

- `git worktree` metadata corruption if code still raw-deletes registered worktrees.
  Guardrail: route all worktree teardown through `WorktreePort.remove(...)`.

- Runtime metadata accidentally becoming tracked in run branches.
  Guardrail: resolve `info/exclude` through git, not filesystem path assumptions.

- Future handoff work getting conflated with idle review state.
  Guardrail: reserve a distinct future status for human-owned editing; keep `WAITING_GATE` as idle review only.

- Hidden widening of scope through duplicated path fields and extra startup machinery.
  Guardrail: keep one canonical run workspace path and one cold-start reconciliation service.

## Final Acceptance Checklist

- [ ] One persistent parent repo exists per project.
- [ ] One run still maps to one concrete writable workspace path.
- [ ] That workspace is now a git worktree.
- [ ] Restart no longer blindly resumes `RUNNING`.
- [ ] Cleanup no longer raw-deletes registered worktrees.
- [ ] `CRASHED` is visible to operators.
- [ ] The design remains compatible with a future human worktree handoff flow.
