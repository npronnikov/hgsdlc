# ACP Runtime Migration Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** перевести исполнение AI-нод с `subprocess per node` на `ACP process per run`, сохранив текущую flow-semantics: новая ACP session по умолчанию на запуск AI-ноды, `resume_previous_session` только по явной policy rework.

**Architecture:** backend получает отдельный ACP runtime слой с одним process на `run` и session lifecycle на уровне `node execution`; `step-summary.json` остаётся единственным structured handoff между нодами; run-level `ai_session_mode` и `run_session_id` удаляются из домена, REST и UI, а `ask-agent` переписывается как прокси в существующую upstream ACP session.

**Tech Stack:** Java 21, Spring Boot 3.3, Liquibase, JPA, JUnit 5, React + Vite, Ant Design, ACP over stdio JSON-RPC.

---

## Execution notes (read before starting any task)

1. **Single-module compile reality.** `backend` is one Gradle module compiled as a unit. A `--tests X` run cannot be green while any other production OR test file references a symbol you deleted — the module won't compile and nothing runs. Therefore each step that removes a symbol must, in the same step, update every reference (`rg` first), and end with `./gradlew compileJava compileTestJava` *before* `--tests`. The TDD "red" is an assertion failure, never a missing class. Step expectations in this plan are written accordingly.

2. **Symbol-removal ordering.** Remove the data model + accessors (Task 1) only together with their direct readers; the cross-cutting deletions of `AiSessionMode` / `appendSessionCommand` / stdout fallback are sequenced so the module stays compilable at each task boundary. If a later task "owns" the real rewrite of a caller, Task 1 still must leave that caller compiling (temporary delegating accessor, removed in the owning task).

3. **Baseline snapshots WILL break.** Removing `ai_session_mode` / `run_session_id` from responses changes these committed fixtures, and they are NOT optional to update: `RuntimeBaselineSnapshotTest` + `src/test/resources/runtime/baseline/{runs-create,runs-audit,runs-get-completed,runs-get-waiting,runs-list-waiting,runs-nodes-waiting}.json`. After Task 2, regenerate: `./gradlew test -Druntime.snapshot.update=true`, then review the diff. The final `./gradlew test` (Task 9) fails otherwise.

4. **Files not in any task's File Map that reference the legacy symbols** (handle them in the task where you delete the symbol, then re-`rg`): `RunStepService`, `CommandNodeExecutionService`, `BenchmarkService`, `RevisitDecision`, `ReworkSessionPolicyConverter` (stays — verify it's untouched), and tests `ProjectAutonomyControllerTest`, `RuntimeGateDecisionServiceTest`, `RuntimeLifecycleMigrationTest`, `ClaudeCodingAgentStrategyTest`, `CodexCodingAgentStrategyTest`, `CodingAgentPortRulesPolicyTest`, `RunScheduleDispatchJobTest`, `RuntimeIntegrationTestBase`, `RuntimeIntegrationTestConfig`.

5. **Run `ArchitectureTest` whenever you add ACP classes** — the transport/process manager are adapters, not `application` (see Task 4).

---

## File Map

### Backend data model and contracts
- Modify: `backend/src/main/resources/db/changelog/*.sql`
- Modify: `backend/src/main/java/ru/hgd/sdlc/domain/execution/RunEntity.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/domain/execution/NodeExecutionEntity.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/domain/execution/RunScheduleEntity.java`
- Delete: `backend/src/main/java/ru/hgd/sdlc/domain/execution/AiSessionMode.java`
- Delete: `backend/src/main/java/ru/hgd/sdlc/domain/execution/AiSessionModeConverter.java`
- Create: `backend/src/main/java/ru/hgd/sdlc/domain/execution/AcpProcessStatus.java`

### Backend runtime orchestration
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/service/AiNodeExecutionService.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunLifecycleService.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunScheduleService.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/service/RuntimeCommandService.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/service/GateAskService.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/RunStateTxService.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/NodeExecutionTxService.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/support/CreateRunValidator.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/support/GateDecisionPolicyService.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/support/StepSummaryService.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/AgentPromptBuilder.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/port/out/CodingAgentPort.java`
- Delete or replace: `backend/src/main/java/ru/hgd/sdlc/application/execution/AgentSessionCommandMode.java`
- Create: `backend/src/main/java/ru/hgd/sdlc/application/execution/port/out/AcpRuntimePort.java`
- Create: `backend/src/main/java/ru/hgd/sdlc/adapters/plugin/agent/AcpClientSideConnection.java` (transport; ArchUnit forbids stdio I/O in `application`)
- Create: `backend/src/main/java/ru/hgd/sdlc/adapters/plugin/agent/AcpProcessManager.java`
- Create: `backend/src/main/java/ru/hgd/sdlc/adapters/plugin/agent/AcpPromptProxyService.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/settings/AgentTemplateLoader.java` (ACP command defaults)
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/settings/SystemSettingStore.java` (ACP command resolver)

### REST and API
- Modify: `backend/src/main/java/ru/hgd/sdlc/adapters/rest/runtime/RuntimeController.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/adapters/rest/runtime/RuntimeRestMapper.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/adapters/rest/runtime/RunScheduleController.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/adapters/rest/runtime/RunScheduleRestMapper.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/adapters/rest/external/ExternalRuntimeController.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/command/CreateRunCommand.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/command/CreateRunScheduleCommand.java`

### Frontend
- Modify: `frontend/src/pages/RunLaunch.jsx`
- Modify: `frontend/src/pages/Schedule.jsx`
- Modify: `frontend/src/pages/ProductPipelineMvp.jsx`
- Modify: `frontend/src/pages/FlowDebugger.jsx`
- Modify: `frontend/src/components/run/HumanGatePanel.jsx`
- Modify: `frontend/src/hooks/useFlowEditor.js`

### Tests
- Modify: `backend/src/test/java/ru/hgd/sdlc/runtime/RunRepositoryTest.java`
- Modify: `backend/src/test/java/ru/hgd/sdlc/runtime/RuntimeControllerTest.java`
- Modify: `backend/src/test/java/ru/hgd/sdlc/runtime/RunScheduleControllerTest.java`
- Modify: `backend/src/test/java/ru/hgd/sdlc/runtime/ExternalRuntimeControllerTest.java`
- Modify: `backend/src/test/java/ru/hgd/sdlc/runtime/RunScheduleRuntimeIntegrationTest.java`
- Modify: `backend/src/test/java/ru/hgd/sdlc/runtime/RuntimeApiContractTest.java`
- Modify: `backend/src/test/java/ru/hgd/sdlc/application/execution/service/AiNodeExecutionServiceTest.java`
- Modify: `backend/src/test/java/ru/hgd/sdlc/application/execution/support/CreateRunValidatorTest.java`
- Modify: `backend/src/test/java/ru/hgd/sdlc/application/execution/support/GateDecisionPolicyServiceTest.java`
- Create: `backend/src/test/java/ru/hgd/sdlc/application/execution/service/GateAskServiceTest.java`

## Task 1: Persist ACP process and session state

> **Compile-first rule for the whole plan:** `backend` is a single Gradle module — it compiles as one unit. You cannot get a green targeted test while any production or test file in the module still references a deleted symbol. So every step that deletes a symbol (`AiSessionMode`, `run_session_id`, `appendSessionCommand`, …) MUST, in the same step, update all references found by `rg`, and re-run with `compileTestJava` before `--tests`. "Targeted test green while the rest of the module is red" is not achievable here; expectations below reflect that.

**Files:**
- Create: `backend/src/main/java/ru/hgd/sdlc/domain/execution/AcpProcessStatus.java`
- Create: `backend/src/main/resources/db/changelog/065-acp-runtime.sql`
- Modify: `backend/src/main/resources/db/changelog/db.changelog-master.yaml` (register `065-acp-runtime.sql` — mandatory, app runs Hibernate `validate`)
- Modify: `backend/src/main/java/ru/hgd/sdlc/domain/execution/RunEntity.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/domain/execution/NodeExecutionEntity.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/domain/execution/RunScheduleEntity.java`
- Test: `backend/src/test/java/ru/hgd/sdlc/runtime/RunRepositoryTest.java`

- [ ] **Step 1: Add a failing persistence test for ACP fields**

```java
@Test
void persistsAcpProcessStateAndNodeSessionId() {
    RunEntity run = newRun();                 // existing helper that fills required columns
    run.setAcpProcessStatus(AcpProcessStatus.IDLE);
    run.setAcpProcessStartedAt(Instant.now());
    NodeExecutionEntity execution = newExecution(run);
    execution.setAcpSessionId("session-123");
    // save run + execution, flush, clear, reload, assert both round-trip
}
```

Run: `cd backend && ./gradlew compileTestJava` → fails: `AcpProcessStatus`, setters do not exist yet.
(Cannot run `--tests` until the module compiles.)

- [ ] **Step 2: Create `AcpProcessStatus` enum with the fixed state set**

State set is frozen here and referenced everywhere else (lifecycle in Task 8, sweeper in Task 8):

```java
public enum AcpProcessStatus {
    IDLE,       // process alive, no prompt in flight
    ACTIVE,     // a node/ask prompt is in flight
    SUSPENDED,  // killed on keepalive timeout during a long human gate
    STOPPED     // run finished/cancelled, process killed
}
// null column value = process never started (lazy start on first AI node)
```

- [ ] **Step 3: Write `065-acp-runtime.sql` (formatted SQL) and register it in the master changelog**

`backend/src/main/resources/db/changelog/065-acp-runtime.sql`:

```sql
--liquibase formatted sql

--changeset hgd:065-acp-runtime-runs
ALTER TABLE runs ADD COLUMN acp_process_status VARCHAR(32);
ALTER TABLE runs ADD COLUMN acp_process_started_at TIMESTAMP;
ALTER TABLE runs ADD COLUMN acp_process_last_seen_at TIMESTAMP;
ALTER TABLE runs DROP COLUMN ai_session_mode;
ALTER TABLE runs DROP COLUMN run_session_id;

--changeset hgd:065-acp-runtime-node-executions
ALTER TABLE node_executions RENAME COLUMN agent_session_id TO acp_session_id;

--changeset hgd:065-acp-runtime-schedules
ALTER TABLE run_schedules DROP COLUMN ai_session_mode;
```

Append to `db.changelog-master.yaml` (after the `064` include):

```yaml
  - include:
      file: db/changelog/065-acp-runtime.sql
```

Notes:
- `agent_session_id` is **renamed**, not duplicated — it already exists (migration `046`). No new parallel column.
- `pending_rework_session_policy` from `046` was already dropped by `052`; nothing to do here.
- H2 (test profile, PG-compat mode) supports `RENAME COLUMN` and `DROP COLUMN`; no `IF EXISTS` needed since the columns are guaranteed present from earlier migrations.

- [ ] **Step 4: Add ACP fields and remove the old session fields from entities in one compile-safe pass**

```java
// RunEntity: remove
//   private AiSessionMode aiSessionMode;  (and its @Column ai_session_mode)
//   private String runSessionId;          (and its @Column run_session_id)
// RunEntity: add
@Enumerated(EnumType.STRING)
@Column(name = "acp_process_status", length = 32)
private AcpProcessStatus acpProcessStatus;
@Column(name = "acp_process_started_at")
private Instant acpProcessStartedAt;
@Column(name = "acp_process_last_seen_at")
private Instant acpProcessLastSeenAt;

// NodeExecutionEntity: rename field agentSessionId -> acpSessionId, @Column(name = "acp_session_id")
// RunScheduleEntity: remove aiSessionMode field + @Column
```

After this step run `rg -n "getAiSessionMode|setAiSessionMode|getRunSessionId|setRunSessionId|getAgentSessionId|setAgentSessionId"` and fix every caller (mappers, services, tests) — they are addressed by Tasks 2/3/7 but must at minimum compile now. If a caller's real rewrite belongs to a later task, leave a temporary delegating accessor only if it keeps the module compiling; otherwise pull that edit forward.

- [ ] **Step 5: Compile the module, then run the targeted persistence test**

Run: `cd backend && ./gradlew compileJava compileTestJava`
Expected: PASS (no references to removed symbols remain in this layer).

Run: `cd backend && ./gradlew test --tests "ru.hgd.sdlc.runtime.RunRepositoryTest"`
Expected: PASS — ACP process fields and `node_executions.acp_session_id` round-trip against the `065` schema.

## Task 2: Remove `ai_session_mode` and `run_session_id` from runtime and schedule contracts

**Files:**
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/command/CreateRunCommand.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/command/CreateRunScheduleCommand.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/support/CreateRunValidator.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunLifecycleService.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunScheduleService.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/RunStateTxService.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/adapters/rest/runtime/RuntimeController.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/adapters/rest/runtime/RuntimeRestMapper.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/adapters/rest/runtime/RunScheduleController.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/adapters/rest/runtime/RunScheduleRestMapper.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/adapters/rest/external/ExternalRuntimeController.java`
- Test: `backend/src/test/java/ru/hgd/sdlc/application/execution/support/CreateRunValidatorTest.java`
- Test: `backend/src/test/java/ru/hgd/sdlc/runtime/RuntimeControllerTest.java`
- Test: `backend/src/test/java/ru/hgd/sdlc/runtime/RunScheduleControllerTest.java`
- Test: `backend/src/test/java/ru/hgd/sdlc/runtime/ExternalRuntimeControllerTest.java`

- [ ] **Step 1: Add failing contract tests that omit `ai_session_mode`**

```java
@Test
void createRunAcceptsRequestWithoutAiSessionMode() {
    String body = """
        {"project_id":"%s","target_branch":"main","flow_canonical_name":"demo","feature_request":"test","publish_mode":"branch"}
        """.formatted(projectId);
}
```

Run: `cd backend && ./gradlew test --tests "ru.hgd.sdlc.runtime.RuntimeControllerTest" --tests "ru.hgd.sdlc.runtime.RunScheduleControllerTest" --tests "ru.hgd.sdlc.runtime.ExternalRuntimeControllerTest"`
Expected: FAIL because validators and DTOs still require `ai_session_mode`.

- [ ] **Step 2: Shrink create command records to the fields that survive ACP migration**

```java
public record CreateRunCommand(
        UUID projectId,
        String targetBranch,
        String flowCanonicalName,
        String featureRequest,
        String publishMode,
        String gateMode,
        String workBranch,
        String prCommitStrategy,
        Map<String, Object> env,
        List<RunOutboundHookEntry> outboundHooks,
        Boolean debugMode,
        UUID scheduleId,
        Instant scheduledFor
) {}
```

- [ ] **Step 3: Remove validation and mapper branches for deleted fields**

```java
if (command.publishMode() == null || command.publishMode().isBlank()) {
    throw new ValidationException("publish_mode is required");
}
// no command.aiSessionMode() validation
```

- [ ] **Step 4: Stop emitting deleted fields in REST responses and audit payloads**

```java
public record RunCreateResponse(
        @JsonProperty("run_id") UUID runId,
        @JsonProperty("status") String status,
        @JsonProperty("flow_canonical_name") String flowCanonicalName,
        @JsonProperty("resource_version") long resourceVersion
) {}
```

- [ ] **Step 5: Re-run targeted API and validator tests**

Run: `cd backend && ./gradlew test --tests "ru.hgd.sdlc.application.execution.support.CreateRunValidatorTest" --tests "ru.hgd.sdlc.runtime.RuntimeControllerTest" --tests "ru.hgd.sdlc.runtime.RunScheduleControllerTest" --tests "ru.hgd.sdlc.runtime.ExternalRuntimeControllerTest"`
Expected: PASS with requests that do not send `ai_session_mode` and responses that do not expose `run_session_id`.

- [ ] **Step 6: Regenerate baseline snapshots that embed the removed fields**

The committed fixtures still contain `ai_session_mode` / `run_session_id`; `RuntimeBaselineSnapshotTest` will fail until regenerated.

Run: `cd backend && ./gradlew test -Druntime.snapshot.update=true --tests "ru.hgd.sdlc.runtime.RuntimeBaselineSnapshotTest"`
Then review the diff of `src/test/resources/runtime/baseline/*.json` — confirm the only removals are `ai_session_mode` / `run_session_id`, then re-run without the flag.
Expected: snapshots no longer reference the removed fields; test green.

## Task 3: Collapse rework policy to node-level `session_policy`

**Files:**
- Delete: `backend/src/main/java/ru/hgd/sdlc/domain/execution/AiSessionMode.java`
- Delete: `backend/src/main/java/ru/hgd/sdlc/domain/execution/AiSessionModeConverter.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/support/GateDecisionPolicyService.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/service/AiNodeExecutionService.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/domain/execution/ReworkSessionPolicy.java`
- Test: `backend/src/test/java/ru/hgd/sdlc/application/execution/support/GateDecisionPolicyServiceTest.java`

- [ ] **Step 1: Add failing tests that reject run-level session branching**

```java
@Test
void resumePreviousSessionRequiresPriorAiExecutionOnly() {
    assertThatThrownBy(() -> service.resolveReworkPlan(run, flowModel, command, transitionTarget))
            .hasMessageContaining("previous AI session");
}
```

Run: `cd backend && ./gradlew test --tests "ru.hgd.sdlc.application.execution.support.GateDecisionPolicyServiceTest"`
Expected: FAIL because the current implementation still branches on `ai_session_mode=shared_run_session`.

- [ ] **Step 2: Remove `shared_run_session` logic from gate decision policy**

```java
if (sessionPolicy == ReworkSessionPolicy.RESUME_PREVIOUS_SESSION) {
    ensureResumeSessionExists(run, flowModel, transitionTarget, false);
}
return new ReworkPlan(keepChanges, effectiveMode, command.sessionPolicy(), sessionPolicy);
```

- [ ] **Step 3: Rewrite AI-node session selection around explicit start mode only**

```java
record AcpSessionSelection(
        AcpSessionStartMode startMode,
        String sessionId,
        String source
) {}
```

- [ ] **Step 4: Delete all code paths that reference `AiSessionMode`**

Run: `cd /Users/nick/IdeaProjects/human-guided-development && rg -n "AiSessionMode|ai_session_mode|run_session_id|shared_run_session" backend/src/main/java`
Expected: matches remain only in migration notes or compatibility comments you intentionally keep.

- [ ] **Step 5: Re-run rework policy tests**

Run: `cd backend && ./gradlew test --tests "ru.hgd.sdlc.application.execution.support.GateDecisionPolicyServiceTest" --tests "ru.hgd.sdlc.application.execution.service.AiNodeExecutionServiceTest"`
Expected: PASS for `new_session` default and `resume_previous_session` only when a prior AI attempt exists.

## Task 4: Introduce an ACP runtime abstraction and process manager

> **Architecture (ArchUnit) constraint:** `application` must not do process spawning / stdio I/O — `ArchitectureTest` forbids it. So only the **port** lives in `application/execution/port/out`. The transport (`AcpClientSideConnection`), the process manager and the prompt proxy are **adapters** and live under `adapters/plugin/agent` (next to `DefaultProcessExecutionAdapter`-style infra). Add `backend/src/test/java/ru/hgd/sdlc/architecture/ArchitectureTest.java` to the verification set for this task.

**Files:**
- Create: `backend/src/main/java/ru/hgd/sdlc/application/execution/port/out/AcpRuntimePort.java`
- Create: `backend/src/main/java/ru/hgd/sdlc/adapters/plugin/agent/AcpClientSideConnection.java`
- Create: `backend/src/main/java/ru/hgd/sdlc/adapters/plugin/agent/AcpProcessManager.java` (implements `AcpRuntimePort`)
- Create: `backend/src/main/java/ru/hgd/sdlc/adapters/plugin/agent/AcpPromptProxyService.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/settings/SettingsService.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/settings/SystemSettingStore.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/settings/AgentTemplateLoader.java`
- Create: `backend/src/test/java/ru/hgd/sdlc/adapters/plugin/agent/AcpProcessManagerTest.java`
- Test: `backend/src/test/java/ru/hgd/sdlc/architecture/ArchitectureTest.java`

- [ ] **Step 0: Add per-provider ACP-command config and seed defaults**

ACP spawn command is a new settings family parallel to `runtime.agent_launch_command.<agent>`. Reuse the existing key-prefix + `AgentTemplateLoader.defaultAgent...` pattern.

```java
// SettingsService
public static final String AGENT_ACP_COMMAND_KEY_PREFIX = "runtime.agent_acp_command.";

// AgentTemplateLoader
public String agentAcpCommandKey(String codingAgent) {
    return SettingsService.AGENT_ACP_COMMAND_KEY_PREFIX + normalizeCodingAgent(codingAgent);
}
public String defaultAgentAcpCommand(String codingAgent) {
    return switch (normalizeCodingAgent(codingAgent)) {
        case "claude"   -> "npx -y @agentclientprotocol/claude-agent-acp";
        case "qwen"     -> "qwen --acp";
        case "gigacode" -> "gigacode --acp";
        case "codex"    -> "npx -y @zed-industries/codex-acp";
        default         -> "qwen --acp";
    };
}

// SystemSettingStore: getRuntimeAgentAcpCommand(agent) -> repo override or defaultAgentAcpCommand(agent)
```

No DB seed migration needed — defaults are resolved in `AgentTemplateLoader` exactly like `defaultAgentLaunchCommand` (override-or-default), so this stays consistent with how launch/init commands already work. The command is the spawn line only; `{{MODEL}}`/`{{PROMPT}}` are NOT substituted (prompt goes via `session/prompt`, model is a session param).

- [ ] **Step 1: Add a failing unit test for run-scoped process reuse**

```java
@Test
void ensureProcessReturnsSameHandleForSameRun() {
    RunProcessHandle first = manager.ensureProcess(run, workspace);
    RunProcessHandle second = manager.ensureProcess(run, workspace);
    assertThat(second.processId()).isEqualTo(first.processId());
}
```

Run: `cd backend && ./gradlew test --tests "ru.hgd.sdlc.adapters.plugin.agent.AcpProcessManagerTest"`
Expected: FAIL (does not compile) because ACP runtime classes do not exist yet.

- [ ] **Step 2: Implement a small ACP stdio connection layer from the existing design note**

```java
// adapters/plugin/agent — owns the OS process + stdio, spawned from runtime.agent_acp_command.<agent>
final class AcpClientSideConnection {
    // process is spawned by AcpProcessManager via the resolved ACP command
    // (settingsService.getRuntimeAgentAcpCommand(codingAgent)), then:
    void initialize() { /* JSON-RPC initialize over stdio */ }
    String newSession(Path cwd, List<String> additionalDirectories) { /* send session/new */ }
    String resumeSession(String sessionId, Path cwd, List<String> additionalDirectories) { /* send session/resume */ }
    PromptTurnResult prompt(String sessionId, List<ContentBlock> prompt, SessionUpdateListener listener) { /* stream session/update */ }
}
```

- [ ] **Step 3: Define the minimal runtime port before writing adapters**

```java
public interface AcpRuntimePort {
    RunProcessHandle ensureProcess(RunEntity run, Path workspaceRoot);
    SessionHandle startNewSession(UUID runId, Path cwd, List<String> additionalDirectories);
    SessionHandle resumeSession(UUID runId, String sessionId, Path cwd, List<String> additionalDirectories);
    PromptTurnResult prompt(UUID runId, String sessionId, List<ContentBlock> prompt, SessionUpdateListener listener);
    void suspendProcess(UUID runId);
    void stopProcess(UUID runId);
}
```

- [ ] **Step 4: Implement a process manager that owns one live process per run, bounded by concurrency**

```java
private final ConcurrentMap<UUID, RunProcessHandle> processes = new ConcurrentHashMap<>();
// runtime.acp.max_concurrent_runs caps live processes; ensureProcess() rejects/queues when full.
// spawn uses settingsService.getRuntimeAgentAcpCommand(run flow coding_agent).
```

`AcpProcessManager` responsibilities (keyed strictly by `runId`):
- `ensureProcess(run, workspace)` — returns the existing handle or spawns a new one via the resolved ACP command; enforces `runtime.acp.max_concurrent_runs`.
- `suspendProcess(runId)` / `stopProcess(runId)` — SIGTERM + remove from map (lifecycle wired in Task 8).

- [ ] **Step 5: Re-run the new ACP process manager test, then compile and verify architecture**

Run: `cd backend && ./gradlew compileJava compileTestJava`
Run: `cd backend && ./gradlew test --tests "ru.hgd.sdlc.adapters.plugin.agent.AcpProcessManagerTest" --tests "ru.hgd.sdlc.architecture.ArchitectureTest"`
Expected: PASS — deterministic `runId -> process handle` mapping, and no `application`-layer dependency on process/stdio infra (ArchUnit green).

## Task 5: Migrate AI-node execution from CLI sessions to ACP sessions

**Files:**
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/service/AiNodeExecutionService.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/NodeExecutionTxService.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/port/out/CodingAgentPort.java`
- Delete or replace: `backend/src/main/java/ru/hgd/sdlc/application/execution/AgentSessionCommandMode.java`
- Modify: `backend/src/test/java/ru/hgd/sdlc/application/execution/service/AiNodeExecutionServiceTest.java`
- Modify: `backend/src/test/java/ru/hgd/sdlc/runtime/RuntimeRegressionFlowTest.java`

- [ ] **Step 1: Add failing service tests for default new-session and rework resume**

```java
@Test
void defaultAiNodeExecutionStartsNewAcpSession() { }

@Test
void reworkResumePreviousSessionUsesPriorExecutionSessionId() { }
```

Run: `cd backend && ./gradlew test --tests "ru.hgd.sdlc.application.execution.service.AiNodeExecutionServiceTest"`
Expected: FAIL because execution still uses CLI-oriented `AgentSessionCommandMode`.

- [ ] **Step 2: Store ACP session ids via transaction service**

```java
nodeExecutionTxService.assignAcpSession(run.getId(), execution.getId(), handle.sessionId(), selection.startMode());
```

- [ ] **Step 3: Replace CLI session selection with ACP session selection**

```java
SessionHandle handle = switch (selection.startMode()) {
    case NEW_SESSION -> acpRuntimePort.startNewSession(run.getId(), projectRoot, additionalDirs);
    case RESUME_SESSION -> acpRuntimePort.resumeSession(run.getId(), selection.sessionId(), projectRoot, additionalDirs);
};
```

- [ ] **Step 4: Keep prompt building, artifact materialization, and token parsing outside the ACP transport**

```java
PromptTurnResult result = acpRuntimePort.prompt(run.getId(), handle.sessionId(), promptBlocks, listener);
```

- [ ] **Step 5: Re-run AI-node service and regression tests**

Run: `cd backend && ./gradlew test --tests "ru.hgd.sdlc.application.execution.service.AiNodeExecutionServiceTest" --tests "ru.hgd.sdlc.runtime.RuntimeRegressionFlowTest"`
Expected: PASS for default new-session semantics and explicit rework resume semantics.

## Task 6: Make `step-summary.json` the only structured handoff

**Files:**
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/support/StepSummaryService.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/AgentPromptBuilder.java`
- Modify: `backend/src/main/resources/runtime/prompt-template.md`
- Modify: `backend/src/main/resources/runtime/prompt-texts.en.yaml`
- Modify: `backend/src/main/resources/runtime/prompt-texts.ru.yaml`
- Test: `backend/src/test/java/ru/hgd/sdlc/runtime/application/AgentPromptBuilderTest.java`
- Test: `backend/src/test/java/ru/hgd/sdlc/runtime/RuntimeRegressionFlowTest.java`

- [ ] **Step 1: Add a failing test that no longer accepts stdout fallback**

```java
@Test
void extractStepSummaryIgnoresStdoutFallback() {
    String stdout = """
        STEP_SUMMARY:
        ```json
        {"route":"on_success"}
        ```
        """;
    assertThat(stepSummaryService.extractStepSummary(run, execution, stdout)).isNull();
}
```

Run: `cd backend && ./gradlew test --tests "ru.hgd.sdlc.runtime.application.AgentPromptBuilderTest" --tests "ru.hgd.sdlc.runtime.RuntimeRegressionFlowTest"`
Expected: FAIL because `StepSummaryService` still parses `STEP_SUMMARY:` from stdout.

- [ ] **Step 2: Remove `extractStepSummaryFromStdout`**

```java
public String extractStepSummary(RunEntity run, NodeExecutionEntity execution, String ignoredStdout) {
    return extractStepSummaryFromFile(run, execution);
}
```

- [ ] **Step 3: Strengthen the prompt contract so the agent must write the file**

```md
Write the step summary JSON to the exact file path shown in the prompt context before finishing.
Do not print the summary JSON to stdout as a fallback transport.
```

- [ ] **Step 4: Keep schema validation unchanged, but make missing file a hard failure in the caller**

Run: `cd backend && ./gradlew test --tests "ru.hgd.sdlc.runtime.RuntimeRegressionFlowTest"`
Expected: PASS only when the file-backed summary path is exercised.

## Task 7: Rewrite `ask-agent` as a proxy into the existing ACP session

> **Three constraints baked in:** (a) ask-agent runs **read-only** — it must not let the agent mutate the workspace while paused at a gate; (b) `GateAskService` is in `application`, so it prompts through `AcpRuntimePort` (the port), never the adapter directly; (c) the streaming call from the UI must carry the Bearer token, so it goes through an auth-aware `apiStream` helper, not a raw `fetch`.

**Files:**
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/service/GateAskService.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/port/out/AcpRuntimePort.java` (add read-only prompt)
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/service/RuntimeCommandService.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/adapters/rest/runtime/RuntimeController.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/adapters/rest/runtime/RuntimeRestMapper.java`
- Modify: `frontend/src/api/request.js` (add `apiStream` — same prefix + Bearer token, returns the streaming `Response`)
- Modify: `frontend/src/components/run/HumanGatePanel.jsx`
- Create: `backend/src/test/java/ru/hgd/sdlc/application/execution/service/GateAskServiceTest.java`
- Modify: `backend/src/test/java/ru/hgd/sdlc/runtime/RuntimeControllerTest.java`

- [ ] **Step 1: Add failing tests for upstream session reuse and read-only enforcement**

```java
@Test
void askAgentUsesUpstreamNodeExecutionSessionId() { }   // resolves gate -> upstream AI node execution -> acp_session_id

@Test
void askAgentPromptsReadOnly() { }                       // port called with readOnly=true; no write turn

@Test
void askAgentStreamEndpointEmitsIncrementalUpdates() { }
```

Run: `cd backend && ./gradlew compileTestJava` then `./gradlew test --tests "ru.hgd.sdlc.application.execution.service.GateAskServiceTest" --tests "ru.hgd.sdlc.runtime.RuntimeControllerTest"`
Expected: FAIL — `GateAskService` currently shells out through `ProcessExecutionPort`.

- [ ] **Step 2: Add a read-only prompt to the port and route ask-agent through it**

```java
// AcpRuntimePort — read-only turn blocks the agent's write/file tools for the duration of the prompt
PromptTurnResult promptReadOnly(UUID runId, String sessionId, List<ContentBlock> prompt, SessionUpdateListener listener);

// GateAskService (application) — resolve gate -> upstream AI node execution -> its acp_session_id, then:
String sessionId = requireUpstreamAcpSessionId(gate, upstreamAiExecution);
return acpRuntimePort.promptReadOnly(run.getId(), sessionId, promptBlocks, listener);
```

Resolve the session from the **upstream AI node execution** of the gate (not the gate's own execution). Delete the old `ProcessExecutionPort` / `buildCommand` / `--resume` path in `GateAskService`.

- [ ] **Step 3: Add a streaming endpoint that matches the current Spring MVC stack**

```java
@PostMapping(value = "/gates/{gateId}/ask/stream", produces = "application/x-ndjson")
public StreamingResponseBody askGateStream(@PathVariable UUID gateId, @RequestBody GateAskRequest request) {
    return outputStream -> gateAskService.stream(gateId, request.question(), request.selectedDiff(), outputStream);
}
```

Keep the existing blocking `POST /gates/{gateId}/ask` as-is OR delegate it to the same read-only proxy and collect the full result — do not leave two divergent execution paths.

- [ ] **Step 4: Add an auth-aware `apiStream` helper and consume it in `HumanGatePanel.jsx`**

```js
// frontend/src/api/request.js — mirrors apiRequest auth/prefix but returns the raw Response for streaming
export async function apiStream(path, options = {}) {
  const token = localStorage.getItem('authToken');
  const headers = { 'Content-Type': 'application/json', ...options.headers };
  if (token) headers.Authorization = `Bearer ${token}`;
  const response = await fetch(`/api${path}`, { ...options, headers });
  if (!response.ok) throw new Error(await response.text() || response.statusText);
  return response;
}
```

```js
// HumanGatePanel.jsx — replace the blocking apiRequest('/gates/:id/ask') call
const response = await apiStream(`/gates/${gateId}/ask/stream`, {
  method: 'POST',
  body: JSON.stringify(payload),
});
const reader = response.body.getReader();
// decode ndjson lines, append incremental chunks to the chat bubble
```

No raw `fetch` without the Bearer token; the request must reuse the same auth path as `apiRequest`.

- [ ] **Step 5: Re-run gate ask service and controller tests**

Run: `cd backend && ./gradlew test --tests "ru.hgd.sdlc.application.execution.service.GateAskServiceTest" --tests "ru.hgd.sdlc.runtime.RuntimeControllerTest"`
Expected: PASS — ask-agent prompts the upstream AI-node ACP session read-only and streams ndjson to the authenticated UI.

## Task 8: Align run lifecycle and frontend launch/schedule UX with the fixed ACP model

> **Lifecycle model (frozen):** process is per-run and lazy. `null` → first AI node calls `ensureProcess` → `IDLE`→`ACTIVE` per prompt → back to `IDLE` between nodes → `SUSPENDED` on keepalive timeout at a long human gate → respawn on resume → `STOPPED` on finish/cancel. Session is per-node (`node_executions.acp_session_id`); after a `SUSPENDED`→respawn the next node resumes its own node session, not a run session.

**Files:**
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunLifecycleService.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/RunStateTxService.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/support/AgentWorkspaceQuarantineService.java`
- Create: `backend/src/main/java/ru/hgd/sdlc/application/execution/service/AcpProcessKeepaliveJob.java` (sweeper; mirror `RunScheduleDispatchJob`)
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/settings/SettingsService.java` (+`SystemSettingStore`: `runtime.acp.keepalive_seconds`, `runtime.acp.max_concurrent_runs`)
- Modify: `frontend/src/pages/RunLaunch.jsx`
- Modify: `frontend/src/pages/Schedule.jsx`
- Modify: `frontend/src/pages/ProductPipelineMvp.jsx`
- Modify: `frontend/src/pages/FlowDebugger.jsx`
- Modify: `frontend/src/components/run/HumanGatePanel.jsx`
- Modify: `frontend/src/hooks/useFlowEditor.js`
- Test: `backend/src/test/java/ru/hgd/sdlc/runtime/application/RunLifecycleServiceTest.java`
- Test: `backend/src/test/java/ru/hgd/sdlc/runtime/application/RunScheduleServiceTest.java`
- Test: `backend/src/test/java/ru/hgd/sdlc/runtime/RunScheduleRuntimeIntegrationTest.java`
- Create: `backend/src/test/java/ru/hgd/sdlc/runtime/application/AcpProcessKeepaliveJobTest.java`

- [ ] **Step 1: Add failing lifecycle tests for lazy start, suspend, resume, and stop**

```java
@Test
void firstAiNodeStartsProcessLazily() { }          // null -> IDLE on first ensureProcess, not at run creation

@Test
void finishRunStopsAcpProcess() { }                // any state -> STOPPED, removed from manager

@Test
void keepaliveTimeoutSuspendsIdleProcessAtGate() { } // AcpProcessKeepaliveJob: IDLE + last_seen older than keepalive -> SUSPENDED

@Test
void resumeAfterSuspendRespawnsAndResumesNodeSession() { } // SUSPENDED -> respawn -> node session/resume
```

Run: `cd backend && ./gradlew compileTestJava` (will fail until tx methods exist), then the targeted tests.
Expected: FAIL because lifecycle code does not know about ACP process state yet.

- [ ] **Step 2: Add ACP process transitions on `RunStateTxService` and drive them from `RunLifecycleService`**

```java
// RunStateTxService — persist runs.acp_process_status + timestamps
runStateTxService.markAcpProcessStarted(runId, clockPort.now());   // -> IDLE, sets started_at
runStateTxService.touchAcpProcess(runId, clockPort.now());         // updates last_seen_at (called around each prompt)
runStateTxService.markAcpProcessSuspended(runId, clockPort.now());
runStateTxService.markAcpProcessStopped(runId, clockPort.now());
```

Wire into existing lifecycle hooks: lazy `ensureProcess` + `markAcpProcessStarted` on first AI node (Task 5 already calls the port); `markAcpProcessStopped` + `acpRuntimePort.stopProcess` on run finish/cancel/fail.

- [ ] **Step 3: Implement the keepalive sweeper and concurrency bound**

```java
// AcpProcessKeepaliveJob (@Scheduled, like RunScheduleDispatchJob)
// find runs where acp_process_status = IDLE and acp_process_last_seen_at < now - keepalive_seconds
//   -> acpRuntimePort.suspendProcess(runId) + markAcpProcessSuspended(...)
// max_concurrent_runs is enforced in AcpProcessManager.ensureProcess (Task 4).
```

Settings defaults (resolver-or-default in `SystemSettingStore`, no migration): `runtime.acp.keepalive_seconds = 600`, `runtime.acp.max_concurrent_runs = 6`.

- [ ] **Step 4: Remove `ai_session_mode` from launch and schedule forms**

```js
form.setFieldsValue({
  project_id: initialProjectId || undefined,
  target_branch: initialProject?.default_branch || 'main',
  gate_mode: 'require_all_gates',
  publish_mode: 'branch',
  pr_commit_strategy: 'squash',
});
```

- [ ] **Step 5: Keep only real user-facing session controls in flow editing and rework UI**

```js
lines.push(`      session_policy: ${data.onRework.sessionPolicy || 'resume_previous_session'}`);
```

Scope clarification (do NOT change behavior here): "new session by default" applies to **normal forward** AI-node execution — every forward run of a node gets a fresh `session/new`. `session_policy` lives only on the **rework edge** and keeps its current default (`resume_previous_session`) so a loop-back resumes the node's prior session. The only thing removed from these forms is run-level `ai_session_mode`.

- [ ] **Step 6: Build the frontend and re-run lifecycle tests**

Run: `cd backend && ./gradlew test --tests "ru.hgd.sdlc.runtime.application.RunLifecycleServiceTest" --tests "ru.hgd.sdlc.runtime.application.AcpProcessKeepaliveJobTest" --tests "ru.hgd.sdlc.runtime.RunScheduleRuntimeIntegrationTest"`
Expected: PASS for ACP process lifecycle (lazy start, keepalive suspend, resume, stop).

Run: `cd frontend && npm run build`
Expected: PASS with no remaining `ai_session_mode` form wiring.

## Task 9: Remove legacy CLI session code and verify the migration end-to-end

**Files:**
- Modify: `backend/src/main/java/ru/hgd/sdlc/adapters/plugin/agent/*.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/shared/port/out/ProcessExecutionPort.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/adapters/plugin/shared/DefaultProcessExecutionAdapter.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/domain/benchmark/BenchmarkRunEntity.java`
- Modify: `backend/src/test/java/ru/hgd/sdlc/runtime/RuntimeApiContractTest.java`
- Modify: `backend/src/test/java/ru/hgd/sdlc/runtime/RuntimeLifecycleMigrationTest.java`

- [ ] **Step 1: Add a failing grep-based guard test for dead symbols**

Run: `cd /Users/nick/IdeaProjects/human-guided-development && rg -n "AiSessionMode|run_session_id|shared_run_session|agent_session_id" backend/src/main/java frontend/src`
Expected: FAIL until all legacy symbols are removed or renamed.

- [ ] **Step 2: Remove CLI resume flags from agent adapters**

```java
public String buildAgentCommand(Path promptPath) {
    return baseCommand + " --output-format text -p " + shellQuote(promptPath.toString());
}
```

- [ ] **Step 3: Rename public payload fields from `agent_session_id` to `acp_session_id` where the session remains user-visible**

```java
@JsonProperty("acp_session_id") String acpSessionId
```

- [ ] **Step 4: Run the full backend suite and frontend build**

Run: `cd backend && ./gradlew test`
Expected: PASS.

Run: `cd frontend && npm run build`
Expected: PASS.

- [ ] **Step 5: Run a final dead-code sweep**

Run: `cd /Users/nick/IdeaProjects/human-guided-development && rg -n "AiSessionMode|run_session_id|shared_run_session|agent_session_id" backend/src/main/java frontend/src`
Expected: no matches in production code, except intentional compatibility comments or migration docs.

## Risks

- ACP process state can leak across runs if `AcpProcessManager` is not keyed strictly by `runId`. Mitigation: enforce `ConcurrentMap<UUID, RunProcessHandle>` and lifecycle tests for cancel/finish.
- `ask-agent` can accidentally bind to the gate execution instead of the upstream AI execution. Mitigation: service test that resolves gate -> upstream node execution -> `acp_session_id`.
- Frontend and backend can drift during contract cleanup. Mitigation: update controller tests before UI edits and keep `npm run build` as a gate in Task 8 and Task 9.
- Removing stdout fallback can expose latent prompt issues. Mitigation: strengthen `AgentPromptBuilder` wording before deleting the parser.

## Acceptance Criteria

- [ ] `RunEntity` stores ACP process lifecycle state instead of `ai_session_mode` / `run_session_id`.
- [ ] `NodeExecutionEntity` stores `acp_session_id`.
- [ ] Runtime and schedule create APIs no longer require or return `ai_session_mode`.
- [ ] Rework keeps only `new_session` and `resume_previous_session`.
- [ ] Exactly one live ACP process exists per run, started lazily on the first AI node (no process for AI-free flows).
- [ ] Default AI-node execution starts a fresh ACP session (`session/new`) per forward node run.
- [ ] `resume_previous_session` resumes the prior successful AI-node session for the same node.
- [ ] ACP spawn command is configurable per provider via `runtime.agent_acp_command.<agent>` with sane defaults (claude/qwen/gigacode/codex).
- [ ] An idle process at a human gate is suspended after `runtime.acp.keepalive_seconds` and resumed on gate resolution.
- [ ] Live ACP processes are bounded by `runtime.acp.max_concurrent_runs`.
- [ ] ACP transport/process classes live in `adapters/plugin`; `ArchitectureTest` passes.
- [ ] `step-summary.json` is the only structured post-node handoff.
- [ ] `ask-agent` prompts the existing upstream ACP session and streams updates to the UI.
- [ ] `cd backend && ./gradlew test` passes.
- [ ] `cd frontend && npm run build` passes.

## Self-Review

- Spec coverage: все ключевые зоны исходного плана покрыты отдельными задачами: БД/домен, create/schedule contracts, rework policy, ACP runtime abstraction, AI-node execution, `step-summary.json`, `ask-agent`, lifecycle/UI cleanup, финальная зачистка и проверка.
- Placeholder scan: из плана убраны `TBD` и общие формулировки без действия; каждый блок содержит конкретные файлы, команды и ожидаемый результат.
- Type consistency: везде используется одна терминология: `AcpProcessStatus`, `acp_session_id`, `AcpRuntimePort`, `resume_previous_session`, `new_session`.

Plan complete and saved to `plan.md`. Two execution options:

**1. Subagent-Driven (recommended)** - I dispatch a fresh subagent per task, review between tasks, fast iteration

**2. Inline Execution** - Execute tasks in this session using executing-plans, batch execution with checkpoints

Which approach?
