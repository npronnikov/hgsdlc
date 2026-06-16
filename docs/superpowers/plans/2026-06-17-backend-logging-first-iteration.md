# Backend Logging First Iteration Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Add rolling backend application logs under `./logs/app.log`, move run-scoped orchestration logs into `workspaceRoot/<runId>/.hgsdlc/logs/`, and tighten failure logging without changing node log behavior.

**Architecture:** Backend application logging is configured once at process startup through Spring Boot logging configuration and writes to a process-local `./logs` directory. Run-scoped subprocess logs continue to be created by orchestration services, but all checkout/work-branch/git-head-style files are normalized under each run’s `.hgsdlc/logs` directory and propagated through runtime payloads, audit events, and failure messages.

**Tech Stack:** Spring Boot, Logback, SLF4J, JUnit 5, Spring Boot Test, existing runtime integration snapshot tests.

---

## File Map

- Modify: `backend/src/main/resources/application.yml`
  Responsibility: expose any small logging properties that belong in application config rather than Java code.
- Create: `backend/src/main/resources/logback-spring.xml`
  Responsibility: define rolling file appender for `./logs/app.log` and keep console output.
- Modify: `backend/src/main/java/ru/hgd/sdlc/adapters/rest/GlobalExceptionHandler.java`
  Responsibility: log unhandled 5xx failures before returning generic API errors.
- Modify: `backend/src/main/java/ru/hgd/sdlc/adapters/rest/webhook/InboundWebhookReceiverController.java`
  Responsibility: log unhandled webhook 5xx failures before returning generic flat errors.
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/support/RunWorkspaceBootstrap.java`
  Responsibility: create `.hgsdlc/logs` before the first run-scoped subprocess needs it.
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/support/RunWorkspacePaths.java`
  Responsibility: centralize a helper for resolving run-scoped runtime log directories.
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/support/WorkBranchService.java`
  Responsibility: write `checkout`, `work-branch`, and `git-head` logs into `.hgsdlc/logs` and emit updated paths.
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/service/RuntimeCommandService.java`
  Responsibility: normalize async failure log messages with explicit `run_id` and operation names.
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunLifecycleService.java`
  Responsibility: keep recovery/runtime tick failures aligned with the new message format.
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunScheduleDispatchJob.java`
  Responsibility: raise lock conflict to `WARN` and normalize schedule failure logs.
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/publication/PublicationPrPollService.java`
  Responsibility: cover scheduled publication polling failures if they currently bubble without normalized logging.
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/auth/ApiKeyCleanupJob.java`
  Responsibility: decide whether to keep informational completion logging only or add failure logging around the scheduled job body.
- Modify: `backend/src/test/resources/application-test.yml`
  Responsibility: make test logging deterministic if the new file appender needs test-specific overrides.
- Modify: `backend/src/test/resources/runtime/baseline/runs-audit.json`
  Responsibility: update expected runtime log paths for newly emitted events.
- Modify: `backend/src/test/resources/runtime/baseline/runs-audit-query.json`
  Responsibility: update expected runtime log paths in the query snapshot.
- Modify: `backend/src/test/java/ru/hgd/sdlc/runtime/RuntimeBaselineSnapshotTest.java`
  Responsibility: keep baseline assertions aligned if helper normalization needs changes.
- Create or Modify: targeted tests under `backend/src/test/java/...`
  Responsibility: cover file logging config, exception logging, and run-scoped log relocation.

### Task 1: Add process-local rolling `app.log`

**Files:**
- Create: `backend/src/main/resources/logback-spring.xml`
- Modify: `backend/src/main/resources/application.yml`
- Test: `backend/src/test/java/...` new focused logging configuration test

- [ ] **Step 1: Write a failing logging configuration test**

Test intent:
- start the Spring context with a temporary working directory
- emit one backend log line from a test logger
- assert that `logs/app.log` is created relative to the process working directory or explicit test override

Suggested command:

```bash
cd backend && ./gradlew test --tests "*Logging*Test"
```

Expected: FAIL because no file appender writes `./logs/app.log`.

- [ ] **Step 2: Add `logback-spring.xml` with console + rolling file appenders**

Implementation notes:
- use a `LOG_DIR` property defaulting to `logs`
- keep a plain text pattern readable in terminal and file
- configure rolling files for `app.log` with size or time-based rotation
- ensure parent directory creation is handled by Logback when `logs/` does not exist

Core configuration shape:

```xml
<property name="LOG_DIR" value="${LOG_DIR:-logs}"/>
<appender name="APP_FILE" class="ch.qos.logback.core.rolling.RollingFileAppender">
  <file>${LOG_DIR}/app.log</file>
</appender>
<root level="INFO">
  <appender-ref ref="CONSOLE"/>
  <appender-ref ref="APP_FILE"/>
</root>
```

- [ ] **Step 3: Keep `application.yml` minimal**

Implementation notes:
- do not add runtime-setting-based log path wiring
- only keep logger level overrides that already exist
- add small comments only if needed to explain that app logging is configured in `logback-spring.xml`

- [ ] **Step 4: Run focused tests**

Run:

```bash
cd backend && ./gradlew test --tests "*Logging*Test"
```

Expected: PASS and the test confirms `./logs/app.log` resolution.

- [ ] **Step 5: Commit**

```bash
git add backend/src/main/resources/application.yml backend/src/main/resources/logback-spring.xml backend/src/test/java
git commit -m "feat(logging): add rolling backend app log"
```

### Task 2: Relocate run-scoped orchestration logs into `.hgsdlc/logs`

**Files:**
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/support/RunWorkspacePaths.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/support/RunWorkspaceBootstrap.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/support/WorkBranchService.java`
- Test: `backend/src/test/java/ru/hgd/sdlc/runtime/RuntimeBaselineSnapshotTest.java`
- Test data: `backend/src/test/resources/runtime/baseline/runs-audit.json`
- Test data: `backend/src/test/resources/runtime/baseline/runs-audit-query.json`

- [ ] **Step 1: Write or update a failing runtime snapshot assertion**

Test intent:
- run the existing runtime baseline flow
- assert that `checkout` and `work-branch` paths now point to `workspace/<runId>/.hgsdlc/logs/...`

Run:

```bash
cd backend && ./gradlew test --tests "ru.hgd.sdlc.runtime.RuntimeBaselineSnapshotTest"
```

Expected: FAIL because snapshots still expect root-level `<runId>.checkout.*` and `<runId>.work-branch.*`.

- [ ] **Step 2: Add a dedicated helper for runtime log directory resolution**

Implementation notes:
- add `resolveRuntimeLogsRoot(RunEntity run)` or equivalent in `RunWorkspacePaths`
- return `resolveRunScopeRoot(resolveRunWorkspaceRoot(run)).resolve("logs")`
- keep node execution path behavior unchanged

Target shape:

```java
public Path resolveRuntimeLogsRoot(RunEntity run) {
    Path path = resolveRunScopeRoot(resolveRunWorkspaceRoot(run)).resolve("logs");
    workspaceFs.createDirectories(path);
    return path;
}
```

- [ ] **Step 3: Create the runtime logs directory before checkout/work-branch logging**

Implementation notes:
- in `RunWorkspaceBootstrap.ensureWorkspacePrepared`, create `.hgsdlc/logs` before `workBranchService.runGitCheckout(...)`
- avoid relying on the later `createDirectories(runScopeRoot.resolve("logs"))` call

- [ ] **Step 4: Rewrite `WorkBranchService` log destinations and propagated paths**

Implementation notes:
- replace `workspaceParent.resolve(runId + ".checkout...")` with `runtimeLogsRoot.resolve("checkout...")`
- replace `workspaceParent.resolve(runId + ".work-branch...")` with `runtimeLogsRoot.resolve("work-branch...")`
- keep `git-head.*` in the same runtime logs directory through the shared helper
- update all payloads, thrown messages, and audit event details that embed old paths

- [ ] **Step 5: Update baseline snapshots and rerun runtime tests**

Run:

```bash
cd backend && ./gradlew test --tests "ru.hgd.sdlc.runtime.RuntimeBaselineSnapshotTest"
```

Expected: PASS with new `.hgsdlc/logs` paths and unchanged node log assertions.

- [ ] **Step 6: Commit**

```bash
git add backend/src/main/java/ru/hgd/sdlc/application/execution/support/RunWorkspacePaths.java backend/src/main/java/ru/hgd/sdlc/application/execution/support/RunWorkspaceBootstrap.java backend/src/main/java/ru/hgd/sdlc/application/execution/support/WorkBranchService.java backend/src/test/java/ru/hgd/sdlc/runtime/RuntimeBaselineSnapshotTest.java backend/src/test/resources/runtime/baseline/runs-audit.json backend/src/test/resources/runtime/baseline/runs-audit-query.json
git commit -m "refactor(logging): relocate run runtime logs"
```

### Task 3: Log unhandled 5xx failures explicitly

**Files:**
- Modify: `backend/src/main/java/ru/hgd/sdlc/adapters/rest/GlobalExceptionHandler.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/adapters/rest/webhook/InboundWebhookReceiverController.java`
- Test: new focused MVC or controller tests under `backend/src/test/java/...`

- [ ] **Step 1: Write failing tests for generic 500 logging**

Test intent:
- trigger the generic `Exception` handler in REST and webhook paths
- assert response remains generic
- assert an `ERROR` log entry with stack trace is emitted

Run:

```bash
cd backend && ./gradlew test --tests "*ExceptionHandler*Test" --tests "*Webhook*Test"
```

Expected: FAIL because generic handlers currently return 500 without logging.

- [ ] **Step 2: Add explicit `log.error` calls before generic 500 responses**

Implementation notes:
- introduce `private static final Logger log = LoggerFactory.getLogger(...)`
- log compact event-style messages such as `request_failed path=... error_code=internal_error`
- include the exception object as the last argument so the stack trace is written

Target shape:

```java
log.error("request_failed error_code=internal_error handler=global_exception", ex);
return error(HttpStatus.INTERNAL_SERVER_ERROR, "internal_error", "Internal server error");
```

- [ ] **Step 3: Keep 4xx handlers unchanged unless the touched code needs normalization**

Implementation notes:
- do not widen scope into broad validation/auth logging rewrites
- only adjust touched messages if needed for consistency

- [ ] **Step 4: Run focused tests**

Run:

```bash
cd backend && ./gradlew test --tests "*ExceptionHandler*Test" --tests "*Webhook*Test"
```

Expected: PASS and tests confirm generic 500 logging with stack traces.

- [ ] **Step 5: Commit**

```bash
git add backend/src/main/java/ru/hgd/sdlc/adapters/rest/GlobalExceptionHandler.java backend/src/main/java/ru/hgd/sdlc/adapters/rest/webhook/InboundWebhookReceiverController.java backend/src/test/java
git commit -m "fix(logging): log unhandled api failures"
```

### Task 4: Normalize async and scheduled failure logging

**Files:**
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/service/RuntimeCommandService.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunLifecycleService.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunScheduleDispatchJob.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/publication/PublicationPrPollService.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/auth/ApiKeyCleanupJob.java` if a `try/catch` wrapper is required for scheduled failures
- Test: focused unit tests for failure logging where practical

- [ ] **Step 1: Identify which async/scheduled entry points already catch-and-log and which still need wrapping**

Expected findings:
- `RuntimeCommandService` already catches exceptions but messages need normalization
- `RunLifecycleService` already logs runtime tick failures
- `RunScheduleDispatchJob` logs failure and currently uses `DEBUG` for lock conflict
- scheduled jobs without catch blocks may need a local wrapper to guarantee structured error logs

- [ ] **Step 2: Normalize touched log messages to explicit `key=value` fields**

Implementation notes:
- prefer messages like `async_run_failed operation=start_run run_id=...`
- prefer messages like `schedule_dispatch_failed schedule_id=...`
- change lock conflict from `DEBUG` to `WARN` per spec

Target shapes:

```java
log.error("async_run_failed operation=start_run run_id={}", runId, ex);
log.error("async_run_failed operation=process_run_step run_id={}", runId, ex);
log.warn("schedule_lock_conflict schedule_id={}", schedule.getId());
log.error("schedule_dispatch_failed schedule_id={}", schedule.getId(), ex);
```

- [ ] **Step 3: Add wrappers only where failure would otherwise rely on framework default logging**

Implementation notes:
- keep the change tight
- avoid unrelated refactors or cross-cutting AOP

- [ ] **Step 4: Run focused tests and then the backend suite slice**

Run:

```bash
cd backend && ./gradlew test --tests "*RuntimeCommandService*Test" --tests "*RunScheduleDispatchJob*Test"
cd backend && ./gradlew test
```

Expected: PASS or intentional test updates if log text assertions changed.

- [ ] **Step 5: Commit**

```bash
git add backend/src/main/java/ru/hgd/sdlc/application/execution/service/RuntimeCommandService.java backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunLifecycleService.java backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunScheduleDispatchJob.java backend/src/main/java/ru/hgd/sdlc/application/publication/PublicationPrPollService.java backend/src/main/java/ru/hgd/sdlc/application/auth/ApiKeyCleanupJob.java backend/src/test/java
git commit -m "fix(logging): normalize async and scheduled failures"
```

### Task 5: Final verification and cleanup

**Files:**
- Modify: any touched files from prior tasks
- Verify: `backend/build/reports/tests/test/index.html` if needed locally

- [ ] **Step 1: Run the full backend suite**

Run:

```bash
cd backend && ./gradlew test
```

Expected: PASS.

- [ ] **Step 2: Verify no run-scoped runtime logs are written at workspace root in integration coverage**

Verification checklist:
- no `<runId>.checkout.*` files remain in emitted payloads or snapshots
- node attempt logs still live under `.hgsdlc/nodes/...`
- `git-head.*` remains under `.hgsdlc/logs/`

- [ ] **Step 3: Verify `./logs/app.log` behavior manually if needed**

Run:

```bash
cd backend && ./gradlew bootRun
```

Expected:
- backend starts successfully
- `backend/logs/app.log` or process-local `logs/app.log` exists depending on launch cwd
- log rotation configuration is active for subsequent growth

- [ ] **Step 4: Commit any final test fixture adjustments**

```bash
git add backend
git commit -m "test(logging): cover first iteration logging design"
```

## Self-Review

- Spec coverage:
  - `./logs/app.log` startup-safe logging: Task 1
  - run-scoped orchestration log relocation: Task 2
  - generic 5xx logging: Task 3
  - async/scheduled failure logging: Task 4
  - no viewer and no historical migration: enforced by scope and snapshot-only updates
- Placeholder scan:
  - no `TODO` or `TBD` markers remain
  - each task names concrete files and commands
- Consistency:
  - `./logs/app.log` is used consistently for app logging
  - `.hgsdlc/logs/` is used consistently for runtime subprocess logs
  - node log behavior is explicitly left unchanged

## Risks

- Logback path resolution depends on the process working directory, so tests and local run instructions must be explicit about cwd.
- Snapshot tests will fail noisily after path relocation; update only expectations for newly emitted events, not historical semantics.
- Some scheduled jobs may already be logged by framework defaults; adding explicit wrappers should stay minimal to avoid duplicate noise.

## Acceptance Check

- `app.log` is created under `./logs/` without consulting runtime settings.
- Rolling file logging is enabled.
- Generic 500 handlers log stack traces.
- `checkout`, `work-branch`, and `git-head` logs land in `workspaceRoot/<runId>/.hgsdlc/logs/`.
- Existing node log behavior remains unchanged.
- Backend tests and updated runtime baseline snapshots pass.
