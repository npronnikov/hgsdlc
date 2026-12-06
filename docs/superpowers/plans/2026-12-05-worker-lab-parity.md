# Worker Lab Parity Implementation Plan

> **For agentic workers:** Execute these steps in the current session. The user has approved implementation; preserve the existing checkout and unrelated changes.

**Goal:** Apply the accepted worker review changes to the runtime lab and its two specifications.

**Architecture:** Keep using the copied backend and its production services. Extend the existing cluster patch and overlay for managed command groups, owner routing, accepted rework snapshots, and owner-local workspace cleanup.

**Tech Stack:** Java 21, Spring Boot, PostgreSQL, native POSIX spawn/cgroup v2, Python integration tests, packed HTML specs.

**Spec:** `docs/spec/execution/run_lifecycle/worker-execution-design.html`; `worker-execution-lab-design.html` in the same directory.

## Global Constraints

- Workspace paths remain `…/<run_id>/assignment-<version>`.
- Cleanup uses the production retention, benchmark protection and `.hgsdlc` preservation rules.
- Review finalization recovery remains a documented limitation.
- Benchmark placement and legacy-run cutover remain specification changes only in this task.
- Use an isolated temporary PostgreSQL and lab JVMs; preserve the running platform.

## Review Focus

- Crash between command spawn and registration must leave no writer after worker readiness.
- Successful commands must retain stdout/stderr and stop background children before completing.
- Requests entering a different worker must execute live filesystem/session operations on the owner.
- Accepted rework must survive restart without rereading mutable discussion.
- Cleanup must preserve metadata and exclude another worker's assignments.

### Task 1: Managed command groups

Files: cluster `AcpProcessGroups.java`, `NativeAcpProcess.java`, new `CommandProcessGroups.java`, `WorkerTestControls.java`, `RunWorkerApplicationService.java`, `runtime.patch` (process adapter/configuration).

- [x] Add regression cases for command output, cancel, and crash before registration.
- [x] Reuse durable group tickets and native spawn for run-scoped process execution; confirm group termination before returning or cancelling.
- [x] Rebuild the copied backend and run the focused integration cases.

### Task 2: Owner routing

Files: cluster `OwnerWorkspaceRoutingFilter.java`, new `OwnerRequestResolver.java`, integration tests.

- [x] Cover logs, Gate chat, debug/failure snapshot operations and saved assistant context.
- [x] Route live operations using persisted Run ownership, reject unavailable/stale destinations, and preserve streaming and authentication.
- [x] Verify owner execution headers and unavailable-owner behavior on the isolated cluster.

### Task 3: Accepted rework snapshot

Files: cluster `ClusterGateService.java`, new `AcceptedReworkSnapshot.java`, `runtime.patch` (Gate decision), integration tests.

- [x] Freeze effective rework command, instruction and selected discussion at acceptance.
- [x] Apply the durable snapshot after restart; remove live discussion rereads from that path.
- [x] Verify queued and restarted application uses the accepted bytes and replay identity.

### Task 4: Production cleanup and specifications

Files: `runtime.patch` (cleanup service), cluster owner-path guard, integration tests, both specification HTML files.

- [x] Adapt production cleanup candidate selection and path validation to owner assignments.
- [x] Verify retention deletes project files, preserves `.hgsdlc`, and excludes foreign assignments.
- [x] Update normative spec behavior and retain explicit Gate finalization/crash limitations.
- [x] Run the full lab integration suite, patch/diff checks, and HTML source/reader checks.
