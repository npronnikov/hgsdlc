# Idempotent Approval Commits Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Make approval Git commits safely reusable after an atomic database rollback or a partial multi-repository Git failure.

**Architecture:** Append an exact deterministic approval-operation trailer built from canonical run, gate, and takeover-session identifiers. Reuse only a clean current HEAD whose parsed trailer exactly matches; during IDE synchronization preserve that HEAD only when it is based directly on the fetched remote SHA, otherwise retain the existing reset behavior.

**Tech Stack:** Java 21, Spring Boot, JUnit 5, Mockito, temporary real Git repositories, Gradle.

---

### Task 1: Real-Git regression coverage

**Files:**
- Create: `backend/src/test/java/ru/hgd/sdlc/application/execution/support/GateApproveCommitServiceGitIntegrationTest.java`

- [x] **Step 1: Write a failing rollback/retry test**

Create a temporary Git repository, call `commitApproveRepositories`, simulate the database completion throwing, retry the Git call, and assert one matching approval commit plus the same returned SHA.

- [x] **Step 2: Run it to verify RED**

Run: `./gradlew test --tests "ru.hgd.sdlc.application.execution.support.GateApproveCommitServiceGitIntegrationTest"`

Expected: FAIL because retry creates a second `--allow-empty` commit.

- [x] **Step 3: Add partial multi-repository and non-reuse tests**

Use two temporary repositories and a delegating real command runner that fails repository N once. Assert repository 1 is reused on retry, repository N commits once, mismatched session markers are not reused, and dirty/new work creates a new commit.

### Task 2: Exact operation marker and HEAD reuse

**Files:**
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/support/GateApproveCommitService.java`
- Modify: `backend/src/test/java/ru/hgd/sdlc/application/execution/support/GateApproveCommitServiceTest.java`

- [x] **Step 1: Require a valid takeover session for takeover gates**

For `TAKEOVER_IN_PROGRESS`, parse `takeover_session_id` as a UUID and reject missing or malformed values. Build the stable marker as canonical lowercase UUID components: `<run-id>:<gate-id>:<session-id|direct>`.

- [x] **Step 2: Append and parse the exact trailer**

Append `HGSDLC-Approval-Operation: <marker>` after the rendered message. Read HEAD with `git show -s --format=%B HEAD` and match a whole trailer line, never a substring.

- [x] **Step 3: Reuse only clean matching HEAD**

Before `git add`/`git commit`, read porcelain status and current HEAD metadata. Return `RepositoryCommitResult(alias, "reused", actualHeadSha)` when clean and exact; otherwise follow the current commit path.

- [x] **Step 4: Run unit and real-Git tests to verify GREEN**

Run: `./gradlew test --tests "ru.hgd.sdlc.application.execution.support.GateApproveCommitServiceTest" --tests "ru.hgd.sdlc.application.execution.support.GateApproveCommitServiceGitIntegrationTest"`

Expected: BUILD SUCCESSFUL.

### Task 3: Preserve reusable HEAD across IDE synchronization

**Files:**
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/service/HumanTakeoverService.java`
- Modify: `backend/src/test/java/ru/hgd/sdlc/runtime/application/HumanTakeoverServiceTest.java`

- [x] **Step 1: Write a failing synchronization test**

Assert that a clean exact-marker approval HEAD based directly on the fetched remote SHA is not reset, while mismatched or stale marker heads still reset.

- [x] **Step 2: Add the preservation predicate**

Expose a read-only `GateApproveCommitService` query that validates status, exact marker, actual HEAD SHA, and parent/base relationship. Skip reset only for that safe predicate.

- [x] **Step 3: Run takeover tests**

Run: `./gradlew test --tests "ru.hgd.sdlc.runtime.application.HumanTakeoverServiceTest"`

Expected: BUILD SUCCESSFUL.

### Task 4: Documentation and final verification

**Files:**
- Modify: `docs/spec/execution/acp_runtime.md`
- Modify: `docs/spec/execution/gate_decision/design.md`
- Modify: `backend/src/main/resources/assistant/skills/run-actions-and-symptoms.md`

- [x] **Step 1: Document accurate retry semantics**

Describe exact operation trailers, clean-HEAD reuse, partial multi-repository recovery, and when new/mismatched work creates a new approval commit.

- [x] **Step 2: Run the full Task 6 focused regression**

Run GateApproveCommitService unit/integration, HumanTakeoverService, RunStateTxService takeover completion, runtime gate decision, and schedule regression tests.

Expected: BUILD SUCCESSFUL with zero failures.

- [x] **Step 3: Verify and amend**

Run `git diff --check`, stage only Task 6 files, and amend `fix(gate): atomically return takeover to review`.
