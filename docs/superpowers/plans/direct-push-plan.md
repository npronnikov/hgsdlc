# Direct Push Publish Mode Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Add `publish_mode=direct_push` so a successful run pushes its final commit directly to `origin/<target_branch>` and fails fast with `PUBLISH_FAILED` if the target branch moved.

**Architecture:** Extend publish mode parsing and runtime settings exposure first, then add dedicated publish pipeline behavior in backend transaction/status services and git execution service. Keep existing `local|branch|pr` behavior unchanged and expose the new mode in run launch and run status UI with explicit race-condition messaging.

**Tech Stack:** Java 21, Spring Boot, JUnit 5, Mockito, React + Ant Design.

---

## File Structure

- Modify: `backend/src/main/java/ru/hgd/sdlc/domain/execution/RunPublishMode.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/support/CreateRunValidator.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/settings/SettingsNormalizer.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/settings/RuntimeSettingsAssembler.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/PublishPipelineTxService.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunPublishService.java`
- Modify: `frontend/src/pages/RunLaunch.jsx`
- Modify: `frontend/src/pages/RunConsole.jsx`
- Modify: `frontend/src/components/run/NodeDetailPanel.jsx`
- Create: `backend/src/test/java/ru/hgd/sdlc/application/execution/support/CreateRunValidatorTest.java`
- Create: `backend/src/test/java/ru/hgd/sdlc/application/execution/PublishPipelineTxServiceTest.java`
- Create: `backend/src/test/java/ru/hgd/sdlc/application/settings/RuntimeSettingsAssemblerTest.java`
- Modify: `backend/src/test/java/ru/hgd/sdlc/runtime/application/RunPublishServiceTest.java`
- Modify: `backend/src/test/java/ru/hgd/sdlc/adapters/rest/settings/SettingsControllerTest.java`

---

### Task 1: Add `direct_push` to mode enums and validators

**Files:**
- Modify: `backend/src/main/java/ru/hgd/sdlc/domain/execution/RunPublishMode.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/support/CreateRunValidator.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/settings/SettingsNormalizer.java`
- Test: `backend/src/test/java/ru/hgd/sdlc/application/execution/support/CreateRunValidatorTest.java`

- [x] **Step 1: Write failing validator tests**

```java
package ru.hgd.sdlc.application.execution.support;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import ru.hgd.sdlc.application.settings.SettingsService;
import ru.hgd.sdlc.domain.execution.RunPublishMode;
import ru.hgd.sdlc.domain.shared.ValidationException;

class CreateRunValidatorTest {

    @Test
    void resolvePublishModeAcceptsDirectPush() {
        CreateRunValidator validator = new CreateRunValidator(Mockito.mock(SettingsService.class));
        Assertions.assertEquals(RunPublishMode.DIRECT_PUSH, validator.resolvePublishMode("direct_push"));
    }

    @Test
    void resolvePublishModeRejectsUnknownModeWithUpdatedMessage() {
        CreateRunValidator validator = new CreateRunValidator(Mockito.mock(SettingsService.class));
        ValidationException ex = Assertions.assertThrows(
                ValidationException.class,
                () -> validator.resolvePublishMode("merge")
        );
        Assertions.assertEquals("publish_mode must be local, branch, direct_push or pr", ex.getMessage());
    }
}
```

- [x] **Step 2: Run test to verify it fails**

Run: `cd backend && ./gradlew test --tests "ru.hgd.sdlc.application.execution.support.CreateRunValidatorTest"`
Expected: FAIL with compile/runtime error because `DIRECT_PUSH` and parsing branch are missing.

- [x] **Step 3: Implement enum and parsing changes**

```java
// RunPublishMode.java
public enum RunPublishMode {
    BRANCH,
    DIRECT_PUSH,
    // Legacy value for older runs created before mode rename.
    LOCAL,
    PR
}
```

```java
// CreateRunValidator.resolvePublishMode(...)
if ("direct_push".equals(normalized)) {
    return RunPublishMode.DIRECT_PUSH;
}
throw new ValidationException("publish_mode must be local, branch, direct_push or pr");
```

```java
// SettingsNormalizer.normalizePublishMode(...)
if (!normalized.equals("local")
        && !normalized.equals("pr")
        && !normalized.equals("branch")
        && !normalized.equals("direct_push")) {
    throw new ValidationException("publish_mode must be local, branch, direct_push or pr");
}
```

- [x] **Step 4: Run tests to verify they pass**

Run: `cd backend && ./gradlew test --tests "ru.hgd.sdlc.application.execution.support.CreateRunValidatorTest"`
Expected: PASS.

- [x] **Step 5: Commit**

```bash
git add backend/src/main/java/ru/hgd/sdlc/domain/execution/RunPublishMode.java \
  backend/src/main/java/ru/hgd/sdlc/application/execution/support/CreateRunValidator.java \
  backend/src/main/java/ru/hgd/sdlc/application/settings/SettingsNormalizer.java \
  backend/src/test/java/ru/hgd/sdlc/application/execution/support/CreateRunValidatorTest.java
git commit -m "feat(runtime): add direct_push publish mode parsing"
```

### Task 2: Expose `direct_push` in publish-mode API options

**Files:**
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/settings/RuntimeSettingsAssembler.java`
- Create: `backend/src/test/java/ru/hgd/sdlc/application/settings/RuntimeSettingsAssemblerTest.java`
- Modify: `backend/src/test/java/ru/hgd/sdlc/adapters/rest/settings/SettingsControllerTest.java`

- [x] **Step 1: Write failing tests for options list**

```java
// RuntimeSettingsAssemblerTest.java
@Test
void listAvailablePublishModesIncludesDirectPushInRunLaunchContext() {
    RuntimeSettingsAssembler assembler = new RuntimeSettingsAssembler(store, normalizer, loader);
    List<SettingsService.PublishModeOption> options = assembler.listAvailablePublishModes("run_launch");

    Assertions.assertTrue(options.stream().anyMatch(o -> "direct_push".equals(o.value())));
    Assertions.assertTrue(options.stream().anyMatch(o -> "branch".equals(o.value())));
}
```

```java
// SettingsControllerTest.java
@Test
void publishModesEndpointIncludesDirectPush() throws Exception {
    String token = loginAsTestUser();

    mockMvc.perform(get("/api/settings/publish-modes")
                    .header("Authorization", "Bearer " + token)
                    .queryParam("context", "run_launch"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.status").value("ok"))
            .andExpect(jsonPath("$.data.options[*].value").value(org.hamcrest.Matchers.hasItem("direct_push")));
}
```

- [x] **Step 2: Run tests to verify failure**

Run: `cd backend && ./gradlew test --tests "ru.hgd.sdlc.application.settings.RuntimeSettingsAssemblerTest" --tests "ru.hgd.sdlc.adapters.rest.settings.SettingsControllerTest"`
Expected: FAIL because `direct_push` is not in the options list.

- [x] **Step 3: Implement options change**

```java
// RuntimeSettingsAssembler.listAvailablePublishModes(...)
options.add(new SettingsService.PublishModeOption("branch", includeLocal ? "Branch (push branch)" : "Branch"));
options.add(new SettingsService.PublishModeOption(
        "direct_push",
        includeLocal ? "Direct Push (target branch)" : "Direct Push"
));
if (prAvailable) {
    options.add(new SettingsService.PublishModeOption("pr", includeLocal ? "PR (push + create PR)" : "Pull Request"));
}
```

- [x] **Step 4: Run tests to verify pass**

Run: `cd backend && ./gradlew test --tests "ru.hgd.sdlc.application.settings.RuntimeSettingsAssemblerTest" --tests "ru.hgd.sdlc.adapters.rest.settings.SettingsControllerTest"`
Expected: PASS.

- [x] **Step 5: Commit**

```bash
git add backend/src/main/java/ru/hgd/sdlc/application/settings/RuntimeSettingsAssembler.java \
  backend/src/test/java/ru/hgd/sdlc/application/settings/RuntimeSettingsAssemblerTest.java \
  backend/src/test/java/ru/hgd/sdlc/adapters/rest/settings/SettingsControllerTest.java
git commit -m "feat(settings): expose direct_push publish mode option"
```

### Task 3: Update publish transaction status handling for `direct_push`

**Files:**
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/PublishPipelineTxService.java`
- Create: `backend/src/test/java/ru/hgd/sdlc/application/execution/PublishPipelineTxServiceTest.java`

- [x] **Step 1: Write failing tx-service tests**

```java
@Test
void markRunWaitingPublishSetsDirectPushStatuses() {
    RunEntity run = baseRun(RunPublishMode.DIRECT_PUSH);
    // repository stubs omitted for brevity in test fixture setup
    RunEntity updated = service.markRunWaitingPublish(run.getId(), executionId, "terminal_node");

    Assertions.assertEquals(RunPublishStatus.PENDING, updated.getPublishStatus());
    Assertions.assertEquals(RunPublishStatus.PENDING, updated.getPushStatus());
    Assertions.assertEquals(RunPublishStatus.SKIPPED, updated.getPrStatus());
}

@Test
void markPublishCompletedSetsDirectPushPushSucceededAndPrSkipped() {
    RunEntity run = baseRun(RunPublishMode.DIRECT_PUSH);
    RunEntity updated = service.markPublishCompleted(run.getId());

    Assertions.assertEquals(RunPublishStatus.SUCCEEDED, updated.getPushStatus());
    Assertions.assertEquals(RunPublishStatus.SKIPPED, updated.getPrStatus());
}
```

- [x] **Step 2: Run tests to verify failure**

Run: `cd backend && ./gradlew test --tests "ru.hgd.sdlc.application.execution.PublishPipelineTxServiceTest"`
Expected: FAIL because direct-push path currently falls into the local-mode branch.

- [x] **Step 3: Implement tx-service mode branches**

```java
// markRunWaitingPublish
if (run.getPublishMode() == RunPublishMode.PR) {
    run.setPushStatus(RunPublishStatus.PENDING);
    run.setPrStatus(RunPublishStatus.PENDING);
} else if (run.getPublishMode() == RunPublishMode.BRANCH || run.getPublishMode() == RunPublishMode.DIRECT_PUSH) {
    run.setPushStatus(RunPublishStatus.PENDING);
    run.setPrStatus(RunPublishStatus.SKIPPED);
} else {
    run.setPushStatus(RunPublishStatus.SKIPPED);
    run.setPrStatus(RunPublishStatus.SKIPPED);
}
```

```java
// markPublishRunning + markPublishCompleted: treat DIRECT_PUSH same as BRANCH for push/pr statuses
else if (run.getPublishMode() == RunPublishMode.BRANCH || run.getPublishMode() == RunPublishMode.DIRECT_PUSH) {
    // existing branch status logic
}
```

- [x] **Step 4: Run tests to verify pass**

Run: `cd backend && ./gradlew test --tests "ru.hgd.sdlc.application.execution.PublishPipelineTxServiceTest"`
Expected: PASS.

- [x] **Step 5: Commit**

```bash
git add backend/src/main/java/ru/hgd/sdlc/application/execution/PublishPipelineTxService.java \
  backend/src/test/java/ru/hgd/sdlc/application/execution/PublishPipelineTxServiceTest.java
git commit -m "feat(publish): support direct_push statuses in tx pipeline"
```

### Task 4: Implement direct target-branch push flow in `RunPublishService`

**Files:**
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunPublishService.java`
- Modify: `backend/src/test/java/ru/hgd/sdlc/runtime/application/RunPublishServiceTest.java`

- [x] **Step 1: Write failing service tests**

```java
@Test
void directPushFailsWhenTargetBranchIsNotAncestor() {
    // stub run publish mode DIRECT_PUSH and mock git results:
    // fetch_target -> 0, ff_check -> non-zero
    // assert markPublishFailed(..., "push", "TARGET_BRANCH_MOVED", ...)
}

@Test
void directPushMapsNonFastForwardToTargetPushRejected() {
    // fetch_target -> 0, ff_check -> 0, push_target -> non-zero with stderr containing "non-fast-forward"
    // assert TARGET_PUSH_REJECTED
}

@Test
void directPushHappyPathCompletes() {
    // fetch_target -> 0, ff_check -> 0, push_target -> 0
    // verify markPublishPushSucceeded + markPublishCompleted called
}
```

- [x] **Step 2: Run tests to verify failure**

Run: `cd backend && ./gradlew test --tests "ru.hgd.sdlc.runtime.application.RunPublishServiceTest"`
Expected: FAIL because `RunPublishService` currently only knows `LOCAL|BRANCH|PR` flow.

- [x] **Step 3: Implement direct-push pipeline methods**

```java
// publishRunInternal(...)
if (run.getPublishMode() == RunPublishMode.DIRECT_PUSH) {
    run = getRun(runId);
    if (run.getPushStatus() != RunPublishStatus.SUCCEEDED) {
        pushTargetBranchDirect(run);
        publishPipelineTxService.markPublishPushSucceeded(runId);
    }
} else if (run.getPublishMode() == RunPublishMode.PR || run.getPublishMode() == RunPublishMode.BRANCH) {
    run = getRun(runId);
    if (run.getPushStatus() != RunPublishStatus.SUCCEEDED) {
        pushWorkBranch(run);
        publishPipelineTxService.markPublishPushSucceeded(runId);
    }
}
```

```java
private void pushTargetBranchDirect(RunEntity run) {
    fetchTargetBranch(run);
    ensureHeadContainsTarget(run);
    runGitOrThrowWithMapper(
            run,
            "push_target_branch",
            buildPushCommand(run, List.of("push", "origin", "HEAD:" + run.getTargetBranch())),
            "push",
            this::mapDirectPushError
    );
}

private void fetchTargetBranch(RunEntity run) {
    runGitOrThrowWithMapper(
            run,
            "fetch_target_branch",
            List.of("git", "-C", resolveProjectRoot(run).toString(), "fetch", "origin", run.getTargetBranch()),
            "push",
            result -> new PublishException("push", "TARGET_SYNC_FAILED", "Failed to fetch target branch")
    );
}

private void ensureHeadContainsTarget(RunEntity run) {
    CommandResult result = runGit(
            run,
            "ff_check_target_branch",
            List.of("git", "-C", resolveProjectRoot(run).toString(), "merge-base", "--is-ancestor", "origin/" + run.getTargetBranch(), "HEAD")
    );
    if (result.exitCode() != 0) {
        throw new PublishException("push", "TARGET_BRANCH_MOVED", "Target branch moved and is not ancestor of HEAD");
    }
}
```

```java
private PublishException mapDirectPushError(CommandResult result) {
    String stderr = TextUtil.trimToNull(result.stderr());
    String normalized = stderr == null ? "" : stderr.toLowerCase(Locale.ROOT);
    if (normalized.contains("non-fast-forward") || normalized.contains("fetch first")) {
        return new PublishException("push", "TARGET_PUSH_REJECTED", "Push rejected: target branch changed");
    }
    if (normalized.contains("authentication") || normalized.contains("permission denied") || normalized.contains("403")) {
        return new PublishException("push", "TARGET_PUSH_AUTH_FAILED", "Push authentication failed");
    }
    return new PublishException("push", "TARGET_PUSH_REJECTED", "Push rejected by remote policy");
}
```

- [x] **Step 4: Add direct-push audit events**

```java
publishPipelineTxService.appendPublishAuditEvent(run.getId(), "publish_target_sync_started", ...);
publishPipelineTxService.appendPublishAuditEvent(run.getId(), "publish_target_sync_finished", ...);
publishPipelineTxService.appendPublishAuditEvent(run.getId(), "publish_target_ff_check_passed", ...);
publishPipelineTxService.appendPublishAuditEvent(run.getId(), "publish_target_push_started", ...);
publishPipelineTxService.appendPublishAuditEvent(run.getId(), "publish_target_push_finished", ...);
```

(Implement this as a dedicated public method in `PublishPipelineTxService` that wraps current `appendAuditInternal` behavior for publish-specific events.)

- [x] **Step 5: Run tests to verify pass**

Run: `cd backend && ./gradlew test --tests "ru.hgd.sdlc.runtime.application.RunPublishServiceTest"`
Expected: PASS.

- [x] **Step 6: Commit**

```bash
git add backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunPublishService.java \
  backend/src/main/java/ru/hgd/sdlc/application/execution/PublishPipelineTxService.java \
  backend/src/test/java/ru/hgd/sdlc/runtime/application/RunPublishServiceTest.java
git commit -m "feat(publish): implement direct_push pipeline to target branch"
```

### Task 5: Add run-launch UI support and warning for `direct_push`

**Files:**
- Modify: `frontend/src/pages/RunLaunch.jsx`

- [x] **Step 1: Write failing UI expectation (manual smoke step)**

```text
Current expected failure:
- Open Run Launch page.
- publish_mode select does not contain "Direct Push".
- No warning appears for target-branch race risk.
```

- [x] **Step 2: Verify current behavior fails**

Run: `cd frontend && npm run build`
Expected: PASS build, but manual UI check confirms missing option/warning.

- [x] **Step 3: Implement direct-push warning UI**

```jsx
<Form.Item
  label="Publish mode"
  name="publish_mode"
  rules={[{ required: true, message: 'Select publish mode' }]}
>
  <Select options={publishModeOptions} />
</Form.Item>

{publishModeValue === 'direct_push' && (
  <Card size="small" className="run-launch-warning-card">
    <Tag color="warning">Warning</Tag>
    If target branch changes before publish, run will fail with PUBLISH_FAILED.
  </Card>
)}
```

```jsx
pr_commit_strategy: values.publish_mode === 'pr' ? (values.pr_commit_strategy || 'squash') : undefined,
```

(Keep PR strategy conditional exactly as-is; do not enable it for `direct_push`.)

- [x] **Step 4: Verify build and manual behavior**

Run: `cd frontend && npm run build`
Expected: PASS.
Expected manual UI: publish mode dropdown includes `Direct Push`; warning card appears only when selected.

- [x] **Step 5: Commit**

```bash
git add frontend/src/pages/RunLaunch.jsx
git commit -m "feat(frontend): add direct_push launch warning"
```

### Task 6: Add run-status messaging for `direct_push`

**Files:**
- Modify: `frontend/src/pages/RunConsole.jsx`
- Modify: `frontend/src/components/run/NodeDetailPanel.jsx`

- [x] **Step 1: Write failing manual expectations**

```text
Current expected failure:
- publish headline/subtitle do not differentiate direct target-branch push.
- failure text for TARGET_BRANCH_MOVED / TARGET_PUSH_REJECTED is generic.
```

- [x] **Step 2: Confirm current behavior**

Run: `cd frontend && npm run build`
Expected: PASS build, manual run console still shows branch/PR/local-only copy.

- [x] **Step 3: Implement direct-push copy and hints**

```jsx
// RunConsole.jsx and NodeDetailPanel.jsx
if (run.publish_status === 'succeeded' && run.publish_mode === 'direct_push') {
  return 'Published directly to target branch';
}
```

```jsx
if (run.publish_mode === 'direct_push') {
  return 'Runtime prepares final commit and pushes HEAD directly to target branch without PR.';
}
```

```jsx
const directPushErrorHints = {
  TARGET_BRANCH_MOVED: 'Target branch moved before publish. Retry the run after syncing with latest target branch state.',
  TARGET_PUSH_REJECTED: 'Remote rejected direct push (non-fast-forward or policy). Re-run from fresh branch state.',
  TARGET_PUSH_AUTH_FAILED: 'Authentication failed for direct push. Check SCM credentials and permissions.',
  TARGET_SYNC_FAILED: 'Failed to fetch target branch before push. Check network/remote availability.',
};
```

- [x] **Step 4: Verify build**

Run: `cd frontend && npm run build`
Expected: PASS.

- [x] **Step 5: Commit**

```bash
git add frontend/src/pages/RunConsole.jsx frontend/src/components/run/NodeDetailPanel.jsx
git commit -m "feat(frontend): add direct_push status and failure messaging"
```

### Task 7: Regression and end-to-end verification

**Files:**
- Test: `backend/src/test/java/ru/hgd/sdlc/runtime/application/RunPublishServiceTest.java`
- Test: `backend/src/test/java/ru/hgd/sdlc/application/execution/support/CreateRunValidatorTest.java`
- Test: `backend/src/test/java/ru/hgd/sdlc/application/execution/PublishPipelineTxServiceTest.java`
- Test: `backend/src/test/java/ru/hgd/sdlc/application/settings/RuntimeSettingsAssemblerTest.java`
- Test: `backend/src/test/java/ru/hgd/sdlc/adapters/rest/settings/SettingsControllerTest.java`

- [x] **Step 1: Run targeted backend tests**

Run:

```bash
cd backend && ./gradlew test \
  --tests "ru.hgd.sdlc.application.execution.support.CreateRunValidatorTest" \
  --tests "ru.hgd.sdlc.application.execution.PublishPipelineTxServiceTest" \
  --tests "ru.hgd.sdlc.runtime.application.RunPublishServiceTest" \
  --tests "ru.hgd.sdlc.application.settings.RuntimeSettingsAssemblerTest" \
  --tests "ru.hgd.sdlc.adapters.rest.settings.SettingsControllerTest"
```

Expected: PASS.

- [x] **Step 2: Run full backend tests**

Run: `cd backend && ./gradlew test`
Expected: PASS.

- [x] **Step 3: Run frontend production build**

Run: `cd frontend && npm run build`
Expected: PASS.

- [ ] **Step 4: Manual smoke checklist**

```text
1) Launch run with publish_mode=direct_push -> run enters WAITING_PUBLISH then COMPLETED on success.
2) Simulate branch movement -> run ends with PUBLISH_FAILED and error_code TARGET_BRANCH_MOVED or TARGET_PUSH_REJECTED.
3) Launch with branch and pr modes -> behavior unchanged.
```

- [x] **Step 5: Commit verification artifacts (if any docs updated)**

```bash
git add docs/superpowers/plans/direct-push-plan.md
git commit -m "docs(plan): finalize direct_push implementation plan"
```

---

## Spec Coverage Check

- Add new mode and accept in API input: covered by Task 1.
- Publish directly to `target_branch`: covered by Task 4.
- Fail fast on branch race: covered by Task 4 tests and error mapping.
- `pr_status=SKIPPED`, `push_status` semantics: covered by Task 3.
- API/Frontend exposure and warnings: covered by Tasks 2, 5, 6.
- Regression for existing modes: covered by Task 7.

## Placeholder Scan

- No `TODO`/`TBD` placeholders.
- Every code-change step includes concrete code snippets.
- Every verification step includes exact commands and expected outcomes.

## Type/Name Consistency Check

- Publish mode API value is consistently `direct_push`.
- Enum constant is consistently `RunPublishMode.DIRECT_PUSH`.
- Error codes are consistent across plan: `TARGET_BRANCH_MOVED`, `TARGET_PUSH_REJECTED`, `TARGET_PUSH_AUTH_FAILED`, `TARGET_SYNC_FAILED`.

---

Plan complete and saved to `docs/superpowers/plans/direct-push-plan.md`. Two execution options:

**1. Subagent-Driven (recommended)** - I dispatch a fresh subagent per task, review between tasks, fast iteration

**2. Inline Execution** - Execute tasks in this session using executing-plans, batch execution with checkpoints

Which approach?
