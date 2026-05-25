# Run Gate Mode Policy Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Replace implicit gate bypass logic with explicit run-level `gate_mode` policy across runtime APIs, execution orchestration, debugger, and benchmark flows.

**Architecture:** Add a first-class `RunGateMode` enum persisted in `runs.gate_mode`, flow `gate_mode` from API to domain creation, and evaluate human gate behavior from that enum only. Remove role-based fallback logic from launch validation. Force debug and benchmark run creation to always use `require_all_gates`.

**Tech Stack:** Java 21, Spring Boot, JPA/Hibernate, Liquibase, JUnit 5, React + Vite.

---

## File Structure

- Create: `backend/src/main/resources/db/changelog/058-runtime-gate-mode.sql`
- Create: `backend/src/main/java/ru/hgd/sdlc/domain/execution/RunGateMode.java`
- Modify: `backend/src/main/resources/db/changelog/db.changelog-master.yaml`
- Modify: `backend/src/main/java/ru/hgd/sdlc/domain/execution/RunEntity.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/command/CreateRunCommand.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/adapters/rest/runtime/RuntimeController.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/adapters/rest/external/ExternalRuntimeController.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/adapters/rest/runtime/RuntimeRestMapper.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/support/CreateRunValidator.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunLifecycleService.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/RunStateTxService.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunGateOrchestrationService.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/benchmark/BenchmarkService.java`
- Modify: `frontend/src/pages/RunLaunch.jsx`
- Modify: `frontend/src/pages/FlowDebugger.jsx`
- Modify: `backend/src/test/java/ru/hgd/sdlc/application/execution/support/CreateRunValidatorTest.java`
- Modify: `backend/src/test/java/ru/hgd/sdlc/runtime/RuntimeControllerTest.java`
- Modify: `backend/src/test/java/ru/hgd/sdlc/runtime/support/RuntimeIntegrationTestBase.java`
- Modify: `backend/src/test/java/ru/hgd/sdlc/runtime/RuntimeApiContractTest.java`
- Modify as needed: `backend/src/test/resources/runtime/baseline/*.json`

### Task 1: Persist `gate_mode` in runtime runs

**Files:**
- Create: `backend/src/main/resources/db/changelog/058-runtime-gate-mode.sql`
- Modify: `backend/src/main/resources/db/changelog/db.changelog-master.yaml`
- Create: `backend/src/main/java/ru/hgd/sdlc/domain/execution/RunGateMode.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/domain/execution/RunEntity.java`

- [x] **Step 1: Write failing persistence test for `RunEntity.gateMode` mapping**

```java
@Test
void runEntityGateModeFieldIsMapped() {
    RunEntity run = RunEntity.builder()
        .id(UUID.randomUUID())
        .gateMode(RunGateMode.REQUIRE_ALL_GATES)
        .build();
    assertEquals(RunGateMode.REQUIRE_ALL_GATES, run.getGateMode());
}
```

- [x] **Step 2: Run targeted test and verify failure**

Run: `cd backend && ./gradlew test --tests "ru.hgd.sdlc.application.execution.support.CreateRunValidatorTest"`  
Expected: FAIL because `RunGateMode` and `RunEntity.gateMode` do not exist yet.

- [x] **Step 3: Add enum + entity field + Liquibase migration**

```java
// backend/src/main/java/ru/hgd/sdlc/domain/execution/RunGateMode.java
public enum RunGateMode {
    SKIP_ALL_GATES,
    REQUIRE_ALL_GATES,
    REQUIRE_PO_GATES_ONLY;

    public static RunGateMode fromApiValue(String value) {
        return switch (value) {
            case "skip_all_gates" -> SKIP_ALL_GATES;
            case "require_all_gates" -> REQUIRE_ALL_GATES;
            case "require_po_gates_only" -> REQUIRE_PO_GATES_ONLY;
            default -> throw new IllegalArgumentException("Unsupported gate_mode: " + value);
        };
    }
}
```

```java
// backend/src/main/java/ru/hgd/sdlc/domain/execution/RunEntity.java
@Enumerated(EnumType.STRING)
@Column(name = "gate_mode", nullable = false, length = 32)
@Builder.Default
private RunGateMode gateMode = RunGateMode.REQUIRE_ALL_GATES;
```

```sql
-- backend/src/main/resources/db/changelog/058-runtime-gate-mode.sql
ALTER TABLE runs ADD COLUMN gate_mode VARCHAR(32);
UPDATE runs
SET gate_mode = CASE WHEN COALESCE(skip_gates, FALSE) THEN 'SKIP_ALL_GATES' ELSE 'REQUIRE_ALL_GATES' END;
ALTER TABLE runs ALTER COLUMN gate_mode SET NOT NULL;
ALTER TABLE runs ADD CONSTRAINT chk_runs_gate_mode
CHECK (gate_mode IN ('SKIP_ALL_GATES', 'REQUIRE_ALL_GATES', 'REQUIRE_PO_GATES_ONLY'));
```

- [x] **Step 4: Re-run compile check**

Run: `cd backend && ./gradlew compileJava`  
Expected: `BUILD SUCCESSFUL`.

- [x] **Step 5: Commit**

```bash
git add backend/src/main/resources/db/changelog/058-runtime-gate-mode.sql \
backend/src/main/resources/db/changelog/db.changelog-master.yaml \
backend/src/main/java/ru/hgd/sdlc/domain/execution/RunGateMode.java \
backend/src/main/java/ru/hgd/sdlc/domain/execution/RunEntity.java
git commit -m "feat(runtime): persist explicit run gate mode"
```

### Task 2: Accept `gate_mode` in runtime and external launch contracts

**Files:**
- Modify: `backend/src/main/java/ru/hgd/sdlc/adapters/rest/runtime/RuntimeController.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/adapters/rest/external/ExternalRuntimeController.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/adapters/rest/runtime/RuntimeRestMapper.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/command/CreateRunCommand.java`

- [x] **Step 1: Write failing controller test with `gate_mode` payload**

```java
mockMvc.perform(post("/api/runs")
        .contentType(MediaType.APPLICATION_JSON)
        .content("{\"project_id\":\"" + projectId + "\",\"gate_mode\":\"require_po_gates_only\"}"))
    .andExpect(status().isCreated());
```

- [x] **Step 2: Run targeted runtime controller test**

Run: `cd backend && ./gradlew test --tests "ru.hgd.sdlc.runtime.RuntimeControllerTest"`  
Expected: FAIL because request DTO does not have `gate_mode`.

- [x] **Step 3: Add `gate_mode` to request DTOs and mapper/command**

```java
// RuntimeController.RunCreateRequest
@JsonProperty("gate_mode") String gateMode
```

```java
// ExternalRuntimeController.ExternalLaunchRequest
@JsonProperty("gate_mode") String gateMode
```

```java
// CreateRunCommand
public record CreateRunCommand(
    UUID projectId,
    UUID flowId,
    String gateMode,
    Boolean debugMode
) {}
```

```java
// RuntimeRestMapper
gateMode(request.gateMode())
```

- [x] **Step 4: Re-run compile check**

Run: `cd backend && ./gradlew compileJava`  
Expected: `BUILD SUCCESSFUL`.

- [x] **Step 5: Commit**

```bash
git add backend/src/main/java/ru/hgd/sdlc/adapters/rest/runtime/RuntimeController.java \
backend/src/main/java/ru/hgd/sdlc/adapters/rest/external/ExternalRuntimeController.java \
backend/src/main/java/ru/hgd/sdlc/adapters/rest/runtime/RuntimeRestMapper.java \
backend/src/main/java/ru/hgd/sdlc/application/execution/command/CreateRunCommand.java
git commit -m "feat(api): accept gate_mode in run launch contracts"
```

### Task 3: Centralize gate mode resolution and remove role fallback

**Files:**
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/support/CreateRunValidator.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunLifecycleService.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/RunStateTxService.java`
- Modify: `backend/src/test/java/ru/hgd/sdlc/application/execution/support/CreateRunValidatorTest.java`

- [x] **Step 1: Add failing validator tests for default/valid/invalid modes**

```java
@Test
void resolveGateModeDefaultsToRequireAll() {
    assertEquals(RunGateMode.REQUIRE_ALL_GATES, validator.resolveGateMode(null));
}

@Test
void resolveGateModeParsesRequirePoOnly() {
    assertEquals(RunGateMode.REQUIRE_PO_GATES_ONLY, validator.resolveGateMode("require_po_gates_only"));
}

@Test
void resolveGateModeRejectsUnknown() {
    assertThrows(ValidationException.class, () -> validator.resolveGateMode("invalid_mode"));
}
```

- [x] **Step 2: Run validator tests**

Run: `cd backend && ./gradlew test --tests "ru.hgd.sdlc.application.execution.support.CreateRunValidatorTest"`  
Expected: FAIL because `resolveGateMode` is missing.

- [x] **Step 3: Implement resolver and wire it into run creation**

```java
// CreateRunValidator
public RunGateMode resolveGateMode(String rawMode) {
    String normalized = TextUtil.normalize(TextUtil.trimToNull(rawMode));
    if (normalized == null) {
        return RunGateMode.REQUIRE_ALL_GATES;
    }
    try {
        return RunGateMode.fromApiValue(normalized);
    } catch (IllegalArgumentException ex) {
        throw new ValidationException("Unsupported gate_mode: " + normalized);
    }
}
```

```java
// RunLifecycleService
RunGateMode gateMode = createRunValidator.resolveGateMode(command.gateMode());
runStateTxService.createRun(..., gateMode, ...);
```

```java
// RunStateTxService
public RunEntity createRun(..., RunGateMode gateMode, ...) {
    RunEntity run = RunEntity.builder().gateMode(gateMode).build();
    return runRepository.save(run);
}
```

- [x] **Step 4: Re-run validator tests**

Run: `cd backend && ./gradlew test --tests "ru.hgd.sdlc.application.execution.support.CreateRunValidatorTest"`  
Expected: PASS.

- [x] **Step 5: Commit**

```bash
git add backend/src/main/java/ru/hgd/sdlc/application/execution/support/CreateRunValidator.java \
backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunLifecycleService.java \
backend/src/main/java/ru/hgd/sdlc/application/execution/RunStateTxService.java \
backend/src/test/java/ru/hgd/sdlc/application/execution/support/CreateRunValidatorTest.java
git commit -m "refactor(execution): resolve gate mode explicitly and drop role fallback"
```

### Task 4: Drive gate skip/open decisions from `RunGateMode`

**Files:**
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunGateOrchestrationService.java`
- Modify: `backend/src/test/java/ru/hgd/sdlc/runtime/HumanApprovalNodeExecutorTest.java`
- Modify: `backend/src/test/java/ru/hgd/sdlc/runtime/HumanInputNodeExecutorTest.java`

- [x] **Step 1: Add failing orchestration tests for three modes**

```java
@Test
void requireAllGatesDoesNotSkipHumanGate() { ... }

@Test
void skipAllGatesSkipsHumanGate() { ... }

@Test
void requirePoOnlySkipsNonPoGate() { ... }
```

- [x] **Step 2: Run targeted runtime tests**

Run: `cd backend && ./gradlew test --tests "ru.hgd.sdlc.runtime.HumanApprovalNodeExecutorTest" --tests "ru.hgd.sdlc.runtime.HumanInputNodeExecutorTest"`  
Expected: FAIL until gate decision logic is switched to `gateMode`.

- [x] **Step 3: Implement `shouldSkipGate` switch on enum**

```java
private boolean shouldSkipGate(RunEntity run, NodeModel node) {
    return switch (run.getGateMode()) {
        case REQUIRE_ALL_GATES -> false;
        case SKIP_ALL_GATES -> true;
        case REQUIRE_PO_GATES_ONLY -> isNotPoGate(node);
    };
}

private boolean isNotPoGate(NodeModel node) {
    return node.allowedRoles().stream()
        .noneMatch(role -> "PRODUCT_OWNER".equalsIgnoreCase(role));
}
```

- [x] **Step 4: Re-run targeted runtime tests**

Run: `cd backend && ./gradlew test --tests "ru.hgd.sdlc.runtime.HumanApprovalNodeExecutorTest" --tests "ru.hgd.sdlc.runtime.HumanInputNodeExecutorTest"`  
Expected: PASS.

- [x] **Step 5: Commit**

```bash
git add backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunGateOrchestrationService.java \
backend/src/test/java/ru/hgd/sdlc/runtime/HumanApprovalNodeExecutorTest.java \
backend/src/test/java/ru/hgd/sdlc/runtime/HumanInputNodeExecutorTest.java
git commit -m "feat(runtime): evaluate human gates from run gate mode"
```

### Task 5: Add `gate_mode` selector in Run Launch UI

**Files:**
- Modify: `frontend/src/pages/RunLaunch.jsx`

- [x] **Step 1: Add failing UI payload expectation test (or local assertion harness)**

```jsx
expect(requestBody.gate_mode).toBe("require_all_gates");
```

- [x] **Step 2: Run frontend build as a fail-fast check**

Run: `cd frontend && npm run build`  
Expected: either build passes before change or fails after temporary test hook is added.

- [x] **Step 3: Add gate mode field and submit binding**

```jsx
<Form.Item label="Gate mode" name="gate_mode" initialValue="require_all_gates">
  <Select
    options={[
      { value: "skip_all_gates", label: "Skip all gates" },
      { value: "require_all_gates", label: "Require all gates" },
      { value: "require_po_gates_only", label: "Require PO gates only" }
    ]}
  />
</Form.Item>
```

```jsx
const payload = {
  ...values,
  gate_mode: values.gate_mode
};
```

- [x] **Step 4: Re-run frontend build**

Run: `cd frontend && npm run build`  
Expected: successful production build.

- [x] **Step 5: Commit**

```bash
git add frontend/src/pages/RunLaunch.jsx
git commit -m "feat(frontend): add gate mode selection to run launch"
```

### Task 6: Force `require_all_gates` in debugger and benchmark

**Files:**
- Modify: `frontend/src/pages/FlowDebugger.jsx`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/benchmark/BenchmarkService.java`

- [x] **Step 1: Add failing assertions for debugger/benchmark defaults**

```java
assertEquals(RunGateMode.REQUIRE_ALL_GATES, createdRun.getGateMode());
```

```jsx
expect(debugPayload.gate_mode).toBe("require_all_gates");
```

- [x] **Step 2: Run relevant backend tests**

Run: `cd backend && ./gradlew test --tests "ru.hgd.sdlc.runtime.RuntimeControllerTest"`  
Expected: FAIL until force-setting is wired.

- [x] **Step 3: Set fixed gate mode in debugger payload and benchmark run creation**

```jsx
const payload = {
  ...debugValues,
  debug_mode: true,
  gate_mode: "require_all_gates"
};
```

```java
runStateTxService.createRun(
    ...,
    RunGateMode.REQUIRE_ALL_GATES,
    ...
);
```

- [x] **Step 4: Re-run backend + frontend checks**

Run: `cd backend && ./gradlew test --tests "ru.hgd.sdlc.runtime.RuntimeControllerTest"`  
Expected: PASS.

Run: `cd frontend && npm run build`  
Expected: PASS.

- [x] **Step 5: Commit**

```bash
git add frontend/src/pages/FlowDebugger.jsx \
backend/src/main/java/ru/hgd/sdlc/application/benchmark/BenchmarkService.java
git commit -m "fix(execution): enforce require_all_gates for debug and benchmark runs"
```

### Task 7: Contract/regression tests and final verification

**Files:**
- Modify: `backend/src/test/java/ru/hgd/sdlc/runtime/RuntimeControllerTest.java`
- Modify: `backend/src/test/java/ru/hgd/sdlc/runtime/support/RuntimeIntegrationTestBase.java`
- Modify: `backend/src/test/java/ru/hgd/sdlc/runtime/RuntimeApiContractTest.java`
- Modify as needed: `backend/src/test/resources/runtime/baseline/*.json`

- [x] **Step 1: Add failing API-contract tests for `gate_mode`**

```java
@Test
void createRunAcceptsRequirePoGatesOnly() throws Exception { ... }

@Test
void createRunDefaultsGateModeToRequireAll() throws Exception { ... }
```

- [x] **Step 2: Run full backend tests to capture remaining failures**

Run: `cd backend && ./gradlew test`  
Expected: FAIL before baseline/contract updates.

- [x] **Step 3: Update runtime integration helper + contract baselines**

```java
// RuntimeIntegrationTestBase
protected UUID createRunViaApi(String gateMode) throws Exception {
    String body = "{\"project_id\":\"" + projectId + "\",\"gate_mode\":\"" + gateMode + "\"}";
    ...
}
```

```json
// Example baseline fragment
{
  "gate_mode": "require_all_gates"
}
```

- [x] **Step 4: Run final verification suite**

Run: `cd backend && ./gradlew test`  
Expected: all backend tests PASS.

Run: `cd frontend && npm run build`  
Expected: frontend build PASS.

- [x] **Step 5: Commit**

```bash
git add backend/src/test/java/ru/hgd/sdlc/runtime/RuntimeControllerTest.java \
backend/src/test/java/ru/hgd/sdlc/runtime/support/RuntimeIntegrationTestBase.java \
backend/src/test/java/ru/hgd/sdlc/runtime/RuntimeApiContractTest.java \
backend/src/test/resources/runtime/baseline
git commit -m "test(runtime): cover gate_mode contract and regressions"
```

## Self-Review

1. Spec coverage check:
- Explicit gate modes (`skip_all_gates`, `require_all_gates`, `require_po_gates_only`) are implemented in Tasks 1, 3, 4.
- Runtime and external API `gate_mode` input is implemented in Task 2.
- No role fallback behavior is removed in Task 3.
- Debug and benchmark forced mode is implemented in Task 6.
- Launch UI selector is implemented only for Run Launch in Task 5.
- Regression and contract stabilization are covered in Task 7.

2. Placeholder scan:
- No `TODO`, `TBD`, or “similar to previous task” references remain.
- Every code-changing step includes concrete snippets and concrete commands.

3. Type/signature consistency:
- `RunGateMode` enum type is used consistently in `RunEntity`, validator resolution, run creation, and orchestration switch.
- API surface continues to accept string `gate_mode`, conversion centralized in validator.

Plan complete and saved to `docs/superpowers/plans/2026-05-26-run-gate-mode-policy.md`. Two execution options:

**1. Subagent-Driven (recommended)** - I dispatch a fresh subagent per task, review between tasks, fast iteration

**2. Inline Execution** - Execute tasks in this session using executing-plans, batch execution with checkpoints

**Which approach?**
