# Hidden Checkpoint Rollback Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Make `Rework(discard)` restore workspace state from a checkpoint without moving the run branch onto the hidden checkpoint commit, so the run branch stays linear from `targetBranch`.

**Architecture:** Keep the existing hidden checkpoint model based on `refs/hgdlc/checkpoints/<runId>/<nodeId>/base`, but change rollback semantics in `RevisitWorkspaceService` from `reset --hard <checkpoint-commit>` to tree-based workspace restoration that leaves branch `HEAD` on the run branch lineage. Preserve downstream checkpoint invalidation, audit events, and publish behavior.

**Tech Stack:** Java 21, Spring Boot, JUnit 5, Git CLI integration via `RunGitCommandRunner`

---

## File Structure

**Modify**
- `backend/src/main/java/ru/hgd/sdlc/application/execution/support/RevisitWorkspaceService.java`
  - Replace commit-moving rollback with tree-based restore.
  - Add helper methods for resolving checkpoint tree and restoring index/worktree.
  - Preserve downstream checkpoint invalidation and current audit payload contract.

- `backend/src/test/java/ru/hgd/sdlc/runtime/RuntimeGateDecisionServiceTest.java`
  - Add regression coverage proving discard rollback does not make hidden checkpoint commits part of branch ancestry.
  - Extend existing downstream checkpoint invalidation coverage with ancestry assertions.

- `backend/src/test/java/ru/hgd/sdlc/runtime/RuntimeRegressionFlowTest.java`
  - Add or extend an end-to-end regression around `workspace_rollback_applied` so audit behavior still matches current contract after the rollback implementation changes.

**Reference**
- `backend/src/main/java/ru/hgd/sdlc/application/execution/support/CheckpointService.java`
  - Current checkpoint contract and hidden ref format.

- `backend/src/main/java/ru/hgd/sdlc/application/execution/service/RevisitOrchestrationService.java`
  - Call site and audit expectations for rollback.

---

### Task 1: Lock In the Regression With Failing Tests

**Files:**
- Modify: `backend/src/test/java/ru/hgd/sdlc/runtime/RuntimeGateDecisionServiceTest.java`
- Reference: `backend/src/main/java/ru/hgd/sdlc/application/execution/support/RevisitWorkspaceService.java:63-140`

- [ ] **Step 1: Add a regression test for hidden checkpoint ancestry leakage**

Add a test near the existing rework/checkpoint coverage that exercises this sequence:
- create a flow with `checkpoint_before_run: true`
- start a run on a dedicated `workBranch`
- wait for a gate after at least one AI node checkpoint has been created
- capture `preAttemptSha` and `checkpointRef`
- trigger `requestRework(... keepChanges=false ...)`
- assert the workspace content is restored
- assert the branch history does **not** contain the hidden checkpoint commit

Target assertions to include:

```java
String checkpointSha = targetExecution.getPreAttemptSha();
Assertions.assertNotNull(checkpointSha);

String currentBranch = runGit(workspaceRoot, "branch", "--show-current");
Assertions.assertEquals(run.getWorkBranch(), currentBranch);

String containsOutput = runGitAllowingFailure(workspaceRoot, "branch", "--contains", checkpointSha);
Assertions.assertFalse(
        containsOutput.contains(run.getWorkBranch()),
        "Hidden checkpoint commit must not become part of work branch ancestry after discard rollback"
);
```

- [ ] **Step 2: Reuse or add a small git helper that can capture non-zero output**

If the test base only exposes `runGit(...)` that assumes success, add a local helper in `RuntimeGateDecisionServiceTest` or its base that returns stdout/stderr for commands like:

```java
private CommandProbeResult probeGit(Path root, String... args) {
    ProcessBuilder builder = new ProcessBuilder();
    builder.command(buildGitCommand(root, args));
    ...
}
```

Use it for `git branch --contains <sha>` or `git merge-base --is-ancestor <sha> <branchTip>`.

- [ ] **Step 3: Extend downstream checkpoint invalidation coverage**

Augment `discardReworkInvalidatesDownstreamCheckpointAndRecreatesItOnNextPass()` with one more assertion after discard:

```java
String ancestryOutput = runGitAllowingFailure(workspaceRoot, "branch", "--contains", firstCheckpointSha);
Assertions.assertFalse(
        ancestryOutput.contains(run.getWorkBranch()),
        "Invalidated downstream checkpoint must not become part of work branch ancestry"
);
```

- [ ] **Step 4: Run the narrow gate decision test slice and confirm failure on current code**

Run:

```bash
cd /Users/nick/IdeaProjects/human-guided-development/backend && ./gradlew test --tests "ru.hgd.sdlc.runtime.RuntimeGateDecisionServiceTest"
```

Expected before implementation:
- Existing tests still pass or mostly pass.
- New regression test fails because current code uses `git reset --hard <preAttemptSha>`, which places the hidden checkpoint commit in branch ancestry.

- [ ] **Step 5: Commit the failing tests**

```bash
git add /Users/nick/IdeaProjects/human-guided-development/backend/src/test/java/ru/hgd/sdlc/runtime/RuntimeGateDecisionServiceTest.java
git commit -m "test(runtime): capture hidden checkpoint ancestry regression"
```

---

### Task 2: Replace Commit-Based Reset With Tree-Based Restore

**Files:**
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/support/RevisitWorkspaceService.java`
- Reference: `backend/src/main/java/ru/hgd/sdlc/application/execution/support/CheckpointService.java:125-258`

- [ ] **Step 1: Resolve the checkpoint tree from `preAttemptSha`**

In `rollbackToExecution(...)`, replace the direct `git reset --hard <preAttemptSha>` step with a helper that first resolves the tree SHA:

```java
private String resolveCheckpointTreeSha(UUID runId, String checkpointCommitSha, Path workingDirectory, Path operationRoot) {
    CommandResult result = runGitCommand(
            runId,
            List.of("git", "rev-parse", "--verify", checkpointCommitSha + "^{tree}"),
            workingDirectory,
            operationRoot.resolve("revisit_tree_resolve.stdout.log"),
            operationRoot.resolve("revisit_tree_resolve.stderr.log")
    );
    ensureCommandSuccess("git rev-parse checkpoint^{tree}", checkpointCommitSha, targetNodeId, result);
    return TextUtil.trimToNull(result.stdout()).split("\\R", 2)[0].trim();
}
```

Keep the record contract unchanged: `RevisitWorkspaceResult.preAttemptSha()` should still return the checkpoint commit SHA, not the tree SHA.

- [ ] **Step 2: Restore staged and working tree state from the checkpoint source without moving branch HEAD**

Implement a helper such as:

```java
private void restoreWorkspaceFromCheckpoint(
        UUID runId,
        String checkpointCommitSha,
        Path workingDirectory,
        Path operationRoot,
        String targetNodeId
) {
    CommandResult restoreResult = runGitCommand(
            runId,
            List.of("git", "restore", "--source=" + checkpointCommitSha, "--staged", "--worktree", "."),
            workingDirectory,
            operationRoot.resolve("revisit_restore.stdout.log"),
            operationRoot.resolve("revisit_restore.stderr.log")
    );
    ensureCommandSuccess("git restore --source", checkpointCommitSha, targetNodeId, restoreResult);
}
```

Notes for implementation:
- keep `.hgsdlc/` excluded from tracked/untracked cleanup exactly as now;
- do not run any command that updates branch refs;
- do not introduce `checkout`, `reset --hard`, or `switch --detach`.

- [ ] **Step 3: Preserve cleanup semantics for untracked files**

Retain the existing cleanup step after restore:

```java
List.of("git", "clean", "-fd", "-e", ".hgsdlc/")
```

This ensures untracked files created after the checkpoint are removed even if `git restore` only handles tracked state.

- [ ] **Step 4: Add a defensive branch-head invariant check**

Add a lightweight helper after restore:

```java
private void ensureStillOnWorkBranch(UUID runId, RunEntity run, Path workingDirectory, Path operationRoot, String checkpointSha, String targetNodeId) {
    CommandResult branchResult = runGitCommand(
            runId,
            List.of("git", "branch", "--show-current"),
            workingDirectory,
            operationRoot.resolve("revisit_branch.stdout.log"),
            operationRoot.resolve("revisit_branch.stderr.log")
    );
    ensureCommandSuccess("git branch --show-current", checkpointSha, targetNodeId, branchResult);
    String branch = TextUtil.trimToNull(branchResult.stdout());
    if (!run.getWorkBranch().equals(branch)) {
        throw new RunStepService.NodeFailureException(
                "REVISIT_WORKSPACE_RESET_FAILED",
                "Rollback left work branch context: expected " + run.getWorkBranch() + ", actual " + branch,
                false
        );
    }
}
```

This is not the primary mechanism. It is a regression guard to make future breakage obvious.

- [ ] **Step 5: Keep audit and invalidation behavior unchanged**

Do not change:
- `RevisitWorkspaceResult`
- `workspace_rollback_applied` payload shape
- downstream checkpoint invalidation loop
- `revisit_requested` payload shape

This keeps the API contract and analytics snapshots stable.

- [ ] **Step 6: Run the narrow gate decision test slice and verify the regression is fixed**

Run:

```bash
cd /Users/nick/IdeaProjects/human-guided-development/backend && ./gradlew test --tests "ru.hgd.sdlc.runtime.RuntimeGateDecisionServiceTest"
```

Expected after implementation:
- new ancestry regression test passes;
- downstream checkpoint invalidation test still passes;
- no assertion shows `workBranch` contains the hidden checkpoint commit.

- [ ] **Step 7: Commit the rollback implementation**

```bash
git add /Users/nick/IdeaProjects/human-guided-development/backend/src/main/java/ru/hgd/sdlc/application/execution/support/RevisitWorkspaceService.java /Users/nick/IdeaProjects/human-guided-development/backend/src/test/java/ru/hgd/sdlc/runtime/RuntimeGateDecisionServiceTest.java
git commit -m "fix(runtime): keep hidden checkpoints out of branch ancestry"
```

---

### Task 3: Protect End-to-End Runtime Behavior

**Files:**
- Modify: `backend/src/test/java/ru/hgd/sdlc/runtime/RuntimeRegressionFlowTest.java`
- Reference: `backend/src/main/java/ru/hgd/sdlc/application/execution/service/RevisitOrchestrationService.java`

- [ ] **Step 1: Add an end-to-end assertion around rollback audit continuity**

Use an existing regression scenario that triggers discard rollback and extend it to assert:
- `workspace_rollback_applied` is still emitted;
- `revisit_requested` is still emitted;
- rollback does not break run completion.

The audit scan can follow the existing pattern:

```java
boolean hasWorkspaceRollbackApplied = false;
for (JsonNode event : events) {
    if ("workspace_rollback_applied".equals(event.path("event_type").asText())) {
        hasWorkspaceRollbackApplied = true;
    }
}
Assertions.assertTrue(hasWorkspaceRollbackApplied, "Expected workspace_rollback_applied event");
```

- [ ] **Step 2: Add a branch-linearity assertion in the same end-to-end flow if the test exposes workspace root**

Where the test has access to `RunEntity.getWorkspaceRoot()` and `RunEntity.getWorkBranch()`, add:

```java
String branchName = runGit(workspaceRoot, "branch", "--show-current");
Assertions.assertEquals(run.getWorkBranch(), branchName);
```

If the test already captures checkpoint SHA from node execution state, also add:

```java
String containsOutput = runGitAllowingFailure(workspaceRoot, "branch", "--contains", checkpointSha);
Assertions.assertFalse(containsOutput.contains(run.getWorkBranch()));
```

If the flow does not expose checkpoint SHA cleanly, keep this assertion in `RuntimeGateDecisionServiceTest` only and use `RuntimeRegressionFlowTest` strictly for audit continuity.

- [ ] **Step 3: Run the focused regression suite**

Run:

```bash
cd /Users/nick/IdeaProjects/human-guided-development/backend && ./gradlew test --tests "ru.hgd.sdlc.runtime.RuntimeRegressionFlowTest"
```

Expected:
- existing rollback audit assertions still pass;
- no new regressions in revisit flow orchestration.

- [ ] **Step 4: Commit the end-to-end regression coverage**

```bash
git add /Users/nick/IdeaProjects/human-guided-development/backend/src/test/java/ru/hgd/sdlc/runtime/RuntimeRegressionFlowTest.java
git commit -m "test(runtime): cover discard rollback branch linearity"
```

---

### Task 4: Run Final Verification

**Files:**
- Verify only

- [ ] **Step 1: Run the targeted backend tests together**

Run:

```bash
cd /Users/nick/IdeaProjects/human-guided-development/backend && ./gradlew test --tests "ru.hgd.sdlc.runtime.RuntimeGateDecisionServiceTest" --tests "ru.hgd.sdlc.runtime.RuntimeRegressionFlowTest"
```

Expected:
- `BUILD SUCCESSFUL`
- no failures in rollback/rework/checkpoint scenarios.

- [ ] **Step 2: Run the broader backend suite if time allows**

Run:

```bash
cd /Users/nick/IdeaProjects/human-guided-development/backend && ./gradlew test
```

Expected:
- full suite passes;
- no regressions in publish, runtime API contract, or baseline snapshot tests.

- [ ] **Step 3: Manual sanity check in a runtime workspace**

Reproduce the original shape manually in a disposable run workspace:

```bash
git -C /tmp/workspace/<runId> log --oneline <workBranch>
git -C /tmp/workspace/<runId> branch --contains <checkpointSha>
git -C /tmp/workspace/<runId> branch --show-current
```

Expected after fix:
- `branch --contains <checkpointSha>` does not list `run/<runId>`;
- `branch --show-current` returns `run/<runId>`;
- `git log <workBranch>` contains `hgdlc(approve)` and publish commits as appropriate, but no `hgdlc(checkpoint)`.

- [ ] **Step 4: Commit final polish if verification required follow-up edits**

```bash
git add backend/src/main/java/ru/hgd/sdlc/application/execution/support/RevisitWorkspaceService.java backend/src/test/java/ru/hgd/sdlc/runtime/RuntimeGateDecisionServiceTest.java backend/src/test/java/ru/hgd/sdlc/runtime/RuntimeRegressionFlowTest.java
git commit -m "test(runtime): verify hidden checkpoint rollback behavior"
```

---

## Self-Review

**Spec coverage**
- Root cause addressed: rollback no longer moves work branch to checkpoint commit.
- Hidden checkpoint contract preserved.
- Branch-linearity requirement covered by tests.
- Audit and downstream invalidation behavior explicitly preserved.

**Placeholder scan**
- No `TODO`/`TBD`.
- All touched files and verification commands are explicit.

**Type consistency**
- Uses existing `preAttemptSha`, `checkpointRef`, `RunGitCommandRunner`, `RevisitWorkspaceResult`.
- Keeps `workspace_rollback_applied` and `revisit_requested` audit model unchanged.

---

Plan complete and saved to `docs/superpowers/plans/2026-06-17-checkpoint-rollback-hidden-ref.md`. Two execution options:

**1. Subagent-Driven (recommended)** - I dispatch a fresh subagent per task, review between tasks, fast iteration

**2. Inline Execution** - Execute tasks in this session using executing-plans, batch execution with checkpoints

Which approach?
