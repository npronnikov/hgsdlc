# Cluster services implementation plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [x]`) syntax for tracking.

**Goal:** Implement the eight accepted cluster contracts in the worker lab and reflect their exact scope in both HTML specifications and the impact audit.

**Architecture:** Keep Run ownership fixed. Store accepted work in PostgreSQL before waking its owner. Route live operations to their persisted worker, apply versioned settings locally with HTTP notifications and heartbeat recovery, and preserve the existing process-group Stop protocol.

**Tech Stack:** Java 21, Spring Boot, PostgreSQL/Liquibase, Python unittest, browser JavaScript and Playwright, self-contained HTML.

**Spec:** `docs/spec/execution/run_lifecycle/worker-execution-design.html`; `docs/spec/execution/run_lifecycle/worker-execution-lab-design.html`; the eight explicit decisions in this chat on 6 December 2026.

## Global Constraints

- Assigned Run ownership, `assignment_version` and PVC paths never change on heartbeat loss or restart.
- Preserve existing dirty changes, database contents, encryption configuration and workspace directories.
- Build candidate JARs outside the paths used by running JVMs; use disposable PostgreSQL/JVMs for regression checks.
- Do not create screenshots or recordings.
- New Liquibase changesets are appended; executed changesets are not rewritten.
- Hook outbox and cross-pod assistant events/global user quotas remain separate proposals; the user selected owner-only merge polling and conversation ownership.
- Benchmark requests arriving at pod 2 execute at pod 1 when pod 1 owns the source baseline, as explicitly confirmed by the user.

## Review Focus

- Last review vote commits before owner work, and a crash at either side of commit cannot lose or duplicate the accepted outcome.
- Stale settings notifications never apply an older snapshot over a newer revision; missed delivery is recovered by the existing heartbeat.
- Routing must not assign someone else's conversation before authorization or silently change its Run context.
- Mixed-owner benchmark data and catalogue contents are not read from the ingress filesystem.
- Stop remains STOPPING until every writer exits; interrupted or late work never overwrites cancellation.

---

### Task 1: Atomically queue the automatic review outcome

**Files:** `runtime/cluster/runtime.patch`; `runtime/cluster/src/main/java/ru/hgd/sdlc/lab/runtime/{ClusterGateService,RunWorkerApplicationService,WorkerTestControls}.java`; new `AcceptedReviewOutcome.java` / `ClusterReviewOutcomeService.java`; `lab-control/src/integration/runtime_cluster_features_test.py`.

**Interfaces:** `ClusterReviewOutcomeService.acceptInTransaction(gateId, cycleId)` persists one frozen outcome and pending Gate command in the last-vote transaction. `ClusterGateService` applies that command before allowing a node tick. Normal recovery selects the durable QUEUED Run.

- [x] Add a disposable integration regression: pause owner application, submit the last unanimous vote through the other API, and assert one transaction contains COMPLETED_UNANIMOUS, an accepted command and QUEUED.
- [x] Freeze DB inputs, including effective instruction and review context, in that transaction; perform checkpoint/Git work only on the owner.
- [x] Verify owner restart, replay of the same vote, Stop and completion after a lost wake; non-unanimous review still waits for the assignee.

### Task 2: Poll merge only for locally owned Runs

**Files:** `runtime/cluster/runtime.patch` hunk for `RunPrStateService`; internal deterministic poll control and feature integration tests.

**Interfaces:** The scheduled poll queries AWAITING_MERGE with `WHERE worker_id=currentWorkerId`. HTTP reads of PR state keep their existing contract.

- [x] Drive both workers' real poll against owned awaiting Runs and verify only the owner selects/fetches each Run.
- [x] Keep the existing best-effort hook policy and cancellation guards; do not introduce an unselected delivery protocol.

### Task 3: Apply settings revisions across JVMs

**Files:** new `ClusterSettingsService.java` and snapshot context; settings save/read hunks in `runtime.patch`; worker lifecycle/endpoint; appended cluster migration; integration tests.

**Interfaces:** `settingsSavedInTransaction()` increments `settings_revision` with the settings write. After commit, asynchronous HTTP sends only the revision. `applyLatest()` serializes full-snapshot application and records `applied_revision` only after success. Startup and the existing heartbeat reconcile revisions.

- [x] Verify one settings commit/revision, two workers' executor/scheduler/cache application and observable per-worker applied revision.
- [x] Verify missed HTTP delivery, restart before readiness, duplicate/stale notifications and two consecutive saves during a paused apply.
- [x] Read the full settings snapshot only on revision mismatch; never let an old snapshot revert a newer one.

### Task 4: Expose worker-specific observability and tabs

**Files:** metric entity/repository/sampler and REST routing hunks; lab control request/observation adapters; `static/{index.html,lab.js,lab-records.js}` and focused browser verification.

**Interfaces:** Native live/history/process/log requests accept `worker_id` and execute on that worker. Samples carry worker and incarnation identity. Lab renders one tab per worker with its own status, metrics, processes and journal.

- [x] Verify tagged samples and selected-worker responses through the other API, including unavailable worker behavior.
- [x] Verify worker tab switching and addressable log/process requests in an isolated browser lab, without screenshots.

### Task 5: Route benchmark work to the baseline owner

**Files:** new benchmark owner access/routing support; `OwnerRequestResolver.java`; benchmark service hunks and any durable evidence deletion adaptation; integration tests.

**Interfaces:** Source Run determines the owner for validation and filesystem checks; case/evaluation determines the owner for evidence/log access. Operations spanning multiple owners coordinate per-owner work instead of selecting the ingress disk.

- [x] Verify basket validation/health and judge logs through a foreign API on genuinely separate worker roots.
- [x] Verify unavailable owner and mixed-owner cleanup without deleting baseline Run workspaces or losing pending deletion targets.

### Task 6: Persist conversation ownership outside a Run

**Files:** new `ConversationOwnershipService.java`; `OwnerRequestResolver.java` and routing filter; appended migration; assistant integration tests.

**Interfaces:** The first live access transaction assigns one worker to an authorized conversation. Later chat/model/session deletion requests reuse it. Run-bound context follows its Run owner and conflicting changes are rejected.

- [x] Verify two ingress APIs reuse one owner/session and concurrent first access creates one assignment.
- [x] Verify unauthorized access, conflicting Run context, owner outage and restart without reassignment.

### Task 7: Give the catalogue one owner

**Files:** new `ClusterRoleService.java`; worker startup and request resolver; catalogue/publication guards or routing hunks; appended migration; integration tests.

**Interfaces:** Persist one `catalog` worker assignment. Repair, publication and mirror-backed content reads go to it; DB metadata remains readable elsewhere. The assignment waits for its original worker/PVC.

- [x] Verify repair/publication/content through a foreign ingress use the owner's mirror and existing authorization.
- [x] Verify competing requests serialize locally, unavailable owner returns an explicit failure, and restart preserves the assignment.

### Task 8: Verify Stop and finalize all documentation

**Files:** existing `CommandProcessGroups`, process adapter and Stop finalizer; both execution HTML specs, impact audit, README/schema and verification notes.

**Interfaces:** STOPPING is durable before the owner HTTP call; all Run writer groups exit before CANCELLED. Document the existing implementation where it already meets the decision and fill only proven gaps.

- [x] Recheck shell, Git and ACP paths, background descendants, startup cleanup and stale completion guards.
- [x] Build/test the candidate runtime and panel, run the full lab regression and focused browser checks.
- [x] Update readable and interactive HTML representations and distinguish selected/implemented rules from remaining proposals.
- [x] Verify local links, anchors, filters and responsive layout; refresh idle live lab only after tests and a safe stop of its JVMs.
