# Fixed Worker Ownership Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [x]`) syntax for tracking.

**Goal:** Keep every assigned Run on its original worker, including CREATED, and document owner-scoped cleanup accurately.

**Architecture:** Worker selection happens once when a Run is created. Heartbeat expiry excludes the worker from new assignments but does not change existing assignments. Each cleanup pass queries only the current worker's Run rows and operates on that worker's filesystem.

**Tech Stack:** Java 21, Spring Boot, PostgreSQL, Python unittest, self-contained HTML.

**Spec:** `docs/spec/execution/run_lifecycle/worker-execution-design.html`; `docs/spec/execution/run_lifecycle/worker-execution-lab-design.html`.

## Global Constraints

- Existing Run ownership and workspace paths remain stable across heartbeat loss and restart.
- Preserve unrelated uncommitted changes and existing lab data.
- Do not create screenshots or recordings.
- Use disposable PostgreSQL/JVM fixtures for regression checks.

## Review Focus

- A stale heartbeat while checkout is paused must not change worker_id, assignment_version, or workspace_root.
- A stopped owner must leave CREATED unstarted until the same worker returns with its PVC.
- A returning owner must resume its own CREATED and preserve one valid readiness result.
- Cleanup must exclude foreign Run rows using worker_id before examining their files.
- Purge deletion tickets must survive deletion of Run rows and owner unavailability.

---

### Task 1: Keep Run ownership fixed in both lab implementations

**Files:** runtime `WorkerRegistryService.java`, `RunWorkerApplicationService.java`; legacy engine registry/queue/repository; integration tests and lab help text.

**Interfaces:** Creation retains initial assignment version 1. Remove reassignment entrypoints; queue discovery selects only the local worker's Run IDs.

- [x] Replace the transfer regression with checks for unchanged assignment during stale heartbeat and owner outage, followed by recovery on the same PVC.
- [x] Remove automatic reassignment and the unused mutation paths in both lab implementations.
- [x] Build and run the focused integration checks against disposable PostgreSQL.

### Task 2: Make automatic cleanup query by worker_id

**Files:** runtime `WorkspaceCleanupOwnership.java`, cleanup hunk in `runtime.patch`, `runtime_parity_test.py`.

**Interfaces:** `WorkspaceCleanupOwnership.candidates()` returns `List<RunCleanupCandidate>` selected with `WHERE worker_id = currentWorkerId`. Existing path and registration guards remain in force.

- [x] Verify owner-local cleanup with foreign Run directories and owner-local metadata retention.
- [x] Replace the global candidate query with an owner-filtered query and retain path validation before deletion.
- [x] Run cleanup and durable purge regression checks.

### Task 3: Update specifications and the saved audit

**Files:** both execution HTML specifications, `worker-execution-impact-audit.html`, lab README/schema/current verification notes.

**Interfaces:** Readable HTML and the embedded interactive source describe the same fixed-owner behavior. The audit marks purge and automatic cleanup as specified and links their contracts.

- [x] Replace CREATED transfer prose, examples, diagrams/model cases, and acceptance criteria with waiting for the original owner.
- [x] State the exact worker_id filter for retention and distinguish it from global purge ticket coordination.
- [x] Verify source links, embedded model checks, audit filters, and responsive layout without screenshots.
