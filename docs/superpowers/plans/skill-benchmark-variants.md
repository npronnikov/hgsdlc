# Skill Benchmark Variants Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Add two-sided benchmark variants for skills so Arm A and Arm B each choose their own skill, optional skill version, and coding agent.

**Architecture:** Keep the current benchmark shape with two runtime runs per benchmark run, but make the benchmark arm metadata explicit instead of deriving one shared `coding_agent`. For this first iteration only `SKILL` artifacts are supported in the new variant path; rule support remains unchanged or is rejected when per-arm agents are supplied.

**Tech Stack:** Spring Boot Java 21, JPA, Liquibase SQL changelogs, JUnit 5/Mockito, React + Vite, Ant Design.

---

## Scope

This plan implements only skill benchmarks:

- Arm A: `artifact_type=SKILL`, `artifact_id`, optional `artifact_version_id`, `coding_agent`
- Arm B: `artifact_type=SKILL`, `artifact_id`, optional `artifact_version_id`, `coding_agent`
- Arm A and Arm B may use different coding agents.
- The generated synthetic flow for each arm must use that arm's `coding_agent`.
- Existing rule benchmarks are not expanded. If the request sends per-arm coding agents with `RULE`, backend should reject it with a clear validation error.

This plan does not implement benchmark of existing flows. That should be a later feature because flow benchmarks should launch chosen flow snapshots directly instead of building the current synthetic one-node benchmark flow.

## Important Runtime Constraint

`BenchmarkService` can create two run snapshots with different `FlowModel.codingAgent` values. The runtime must already be able to start a run whose flow coding agent differs from the global runtime setting, or the second arm can still fail with `CODING_AGENT_MISMATCH`.

Before execution, inspect `backend/src/main/java/ru/hgd/sdlc/application/execution/service/AiNodeExecutionService.java` around its flow/runtime coding agent comparison. If it still enforces equality against `runtime.coding_agent`, either:

- include a separate runtime-dispatch task before this plan, or
- accept that this plan only stores and builds per-arm agents while execution is limited by the current runtime process.

## File Map

- Modify `backend/src/main/resources/db/changelog/061-benchmark-skill-variants.sql`
  - Add nullable per-arm coding agent and version columns to `benchmark_cases`.
  - Add nullable `coding_agent_a` and `coding_agent_b` to `benchmark_runs`.
- Modify `backend/src/main/resources/db/changelog/db.changelog-master.yaml`
  - Include the new changelog after `060-run-schedules.sql`.
- Modify `backend/src/main/java/ru/hgd/sdlc/domain/benchmark/BenchmarkCaseEntity.java`
  - Add `artifactVersionId`, `artifactBVersionId`, `codingAgentA`, `codingAgentB`.
- Modify `backend/src/main/java/ru/hgd/sdlc/domain/benchmark/BenchmarkRunEntity.java`
  - Add `codingAgentA`, `codingAgentB`.
  - Keep existing `codingAgent` for backward compatibility and set it to Arm A's agent for old consumers.
- Modify `backend/src/main/java/ru/hgd/sdlc/application/benchmark/command/CreateBenchmarkCaseCommand.java`
  - Add per-arm skill version and coding agent fields.
- Modify `backend/src/main/java/ru/hgd/sdlc/application/benchmark/command/StartBenchmarkRunCommand.java`
  - Replace single `codingAgent` override with optional `codingAgentA` and `codingAgentB`.
  - Keep constructor or accessors compatible only if required by current call sites.
- Modify `backend/src/main/java/ru/hgd/sdlc/application/benchmark/command/RerunBenchmarkRunCommand.java`
  - Add optional per-arm coding agent overrides.
- Modify `backend/src/main/java/ru/hgd/sdlc/adapters/rest/benchmark/BenchmarkController.java`
  - Add JSON fields on create/start/rerun/run responses.
- Modify `backend/src/main/java/ru/hgd/sdlc/adapters/rest/benchmark/BenchmarkRestMapper.java`
  - Map new request fields into commands.
- Modify `backend/src/main/java/ru/hgd/sdlc/application/benchmark/BenchmarkService.java`
  - Resolve each skill arm independently.
  - Remove same-agent validation for skill benchmarks.
  - Build `flowA` with `codingAgentA` and `flowB` with `codingAgentB`.
  - Reject per-arm agent usage for non-skill artifacts.
- Modify `frontend/src/pages/Benchmark.jsx`
  - Update New Benchmark Case modal to select Arm A agent, Skill A, Arm B agent, Skill B.
  - Filter each skill selector by its own arm agent.
  - Send the new payload fields.
  - Update Start Run modal to allow optional per-arm agent overrides.
- Modify `frontend/src/pages/BenchmarkLab.jsx`
  - Display `coding_agent_a` and `coding_agent_b` beside each arm.
  - Preserve existing diff/verdict behavior.
- Test `backend/src/test/java/ru/hgd/sdlc/benchmark/application/BenchmarkServiceTest.java`
  - Add service tests for two skill arms with different agents.
- Test `backend/src/test/java/ru/hgd/sdlc/benchmark/BenchmarkControllerTest.java`
  - Add REST serialization test for new case fields.

---

## Task 1: Add Database Columns

**Files:**
- Create: `backend/src/main/resources/db/changelog/061-benchmark-skill-variants.sql`
- Modify: `backend/src/main/resources/db/changelog/db.changelog-master.yaml`

- [ ] **Step 1: Create the changelog**

Create `backend/src/main/resources/db/changelog/061-benchmark-skill-variants.sql`:

```sql
--liquibase formatted sql

--changeset hgd:061-benchmark-skill-variants

ALTER TABLE benchmark_cases ADD COLUMN artifact_version_id UUID;
ALTER TABLE benchmark_cases ADD COLUMN artifact_b_version_id UUID;
ALTER TABLE benchmark_cases ADD COLUMN coding_agent_a VARCHAR(64);
ALTER TABLE benchmark_cases ADD COLUMN coding_agent_b VARCHAR(64);

ALTER TABLE benchmark_runs ADD COLUMN coding_agent_a VARCHAR(64);
ALTER TABLE benchmark_runs ADD COLUMN coding_agent_b VARCHAR(64);

UPDATE benchmark_runs
SET coding_agent_a = coding_agent,
    coding_agent_b = coding_agent
WHERE coding_agent IS NOT NULL;
```

- [ ] **Step 2: Include it in the master changelog**

Append to `backend/src/main/resources/db/changelog/db.changelog-master.yaml` after `060-run-schedules.sql`:

```yaml
  - include:
      file: db/changelog/061-benchmark-skill-variants.sql
```

- [ ] **Step 3: Run backend compile**

Run:

```bash
cd backend && ./gradlew compileJava
```

Expected: compile succeeds. This task should not require Java changes yet, but the changelog should be syntactically included.

- [ ] **Step 4: Commit**

```bash
git add backend/src/main/resources/db/changelog/061-benchmark-skill-variants.sql backend/src/main/resources/db/changelog/db.changelog-master.yaml
git commit -m "feat(benchmark): add skill variant columns"
```

---

## Task 2: Extend Domain Entities And REST DTOs

**Files:**
- Modify: `backend/src/main/java/ru/hgd/sdlc/domain/benchmark/BenchmarkCaseEntity.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/domain/benchmark/BenchmarkRunEntity.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/adapters/rest/benchmark/BenchmarkController.java`

- [ ] **Step 1: Add entity fields**

Add these fields to `BenchmarkCaseEntity` after the existing artifact columns:

```java
@Column(name = "artifact_version_id")
private UUID artifactVersionId;

@Column(name = "artifact_b_version_id")
private UUID artifactBVersionId;

@Column(name = "coding_agent_a", length = 64)
private String codingAgentA;

@Column(name = "coding_agent_b", length = 64)
private String codingAgentB;
```

Add these fields to `BenchmarkRunEntity` after the existing `codingAgent` field:

```java
@Column(name = "coding_agent_a", length = 64)
private String codingAgentA;

@Column(name = "coding_agent_b", length = 64)
private String codingAgentB;
```

- [ ] **Step 2: Extend create/start/rerun request records**

In `BenchmarkController.CreateCaseRequest`, add:

```java
@JsonProperty("artifact_version_id") UUID artifactVersionId,
@JsonProperty("artifact_version_id_b") UUID artifactVersionIdB,
@JsonProperty("coding_agent_a") String codingAgentA,
@JsonProperty("coding_agent_b") String codingAgentB
```

In `StartRunRequest` and `RerunRequest`, add:

```java
@JsonProperty("coding_agent_a") String codingAgentA,
@JsonProperty("coding_agent_b") String codingAgentB
```

Keep the old `coding_agent` field temporarily as a fallback input. It should mean "use this agent for both arms" when `coding_agent_a` and `coding_agent_b` are absent.

- [ ] **Step 3: Extend response records**

Add these fields to `CaseResponse`:

```java
@JsonProperty("artifact_version_id") UUID artifactVersionId,
@JsonProperty("artifact_version_id_b") UUID artifactVersionIdB,
@JsonProperty("coding_agent_a") String codingAgentA,
@JsonProperty("coding_agent_b") String codingAgentB
```

Add these fields to `RunResponse`:

```java
@JsonProperty("coding_agent_a") String codingAgentA,
@JsonProperty("coding_agent_b") String codingAgentB
```

Update `from(...)` factories to emit the entity values.

- [ ] **Step 4: Compile**

Run:

```bash
cd backend && ./gradlew compileJava
```

Expected: compile fails until command records and mapper are updated. This is acceptable at this step if the failure points to constructor signature mismatches.

---

## Task 3: Extend Commands And Mapper

**Files:**
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/benchmark/command/CreateBenchmarkCaseCommand.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/benchmark/command/StartBenchmarkRunCommand.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/benchmark/command/RerunBenchmarkRunCommand.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/adapters/rest/benchmark/BenchmarkRestMapper.java`

- [ ] **Step 1: Update `CreateBenchmarkCaseCommand`**

Use this shape:

```java
public record CreateBenchmarkCaseCommand(
        String instruction,
        UUID projectId,
        String name,
        String artifactType,
        String artifactId,
        UUID artifactVersionId,
        String artifactTypeB,
        String artifactIdB,
        UUID artifactVersionIdB,
        String codingAgentA,
        String codingAgentB,
        String createdBy
) {
}
```

- [ ] **Step 2: Update start and rerun commands**

Use this shape for `StartBenchmarkRunCommand`:

```java
public record StartBenchmarkRunCommand(
        UUID caseId,
        String instructionOverride,
        UUID projectIdOverride,
        String codingAgent,
        String codingAgentA,
        String codingAgentB,
        UUID artifactVersionIdOverride,
        UUID artifactVersionIdBOverride,
        String createdBy
) {
}
```

Use the same agent fields for `RerunBenchmarkRunCommand`, preserving its existing `runId` field.

- [ ] **Step 3: Update mapper**

Map `CreateCaseRequest` to the new command:

```java
return new CreateBenchmarkCaseCommand(
        request.instruction(),
        request.projectId(),
        request.name(),
        request.artifactType(),
        request.artifactId(),
        request.artifactVersionId(),
        request.artifactTypeB(),
        request.artifactIdB(),
        request.artifactVersionIdB(),
        request.codingAgentA(),
        request.codingAgentB(),
        actor
);
```

Map start/rerun similarly:

```java
return new StartBenchmarkRunCommand(
        request.caseId(),
        request.instructionOverride(),
        request.projectIdOverride(),
        request.codingAgent(),
        request.codingAgentA(),
        request.codingAgentB(),
        request.artifactVersionIdOverride(),
        request.artifactVersionIdBOverride(),
        actor
);
```

- [ ] **Step 4: Compile**

Run:

```bash
cd backend && ./gradlew compileJava
```

Expected: compile fails only in `BenchmarkService` until it uses the new command fields.

---

## Task 4: Implement Backend Skill Variant Semantics

**Files:**
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/benchmark/BenchmarkService.java`
- Test: `backend/src/test/java/ru/hgd/sdlc/benchmark/application/BenchmarkServiceTest.java`

- [ ] **Step 1: Add a failing service test for different skill agents**

Add a test named:

```java
@Test
void startRunBuildsEachSkillArmWithItsOwnCodingAgent() {
    // Arrange benchmark case:
    // artifactType=SKILL, artifactId=skill-a, artifactBType=SKILL, artifactBId=skill-b
    // codingAgentA=claude, codingAgentB=codex
    //
    // Mock skillRepository so skill-a resolves to canonical "skill-a@1.0"
    // and skill-b resolves to canonical "skill-b@1.0".
    //
    // Capture both runStateTxService.createRun(...) calls.
    //
    // Assert:
    // - BenchmarkRunEntity.codingAgent == "claude"
    // - BenchmarkRunEntity.codingAgentA == "claude"
    // - BenchmarkRunEntity.codingAgentB == "codex"
    // - captured flow JSON for run A contains "coding_agent":"claude"
    // - captured flow JSON for run B contains "coding_agent":"codex"
    // - flow A node skill_refs contains "skill-a@1.0"
    // - flow B node skill_refs contains "skill-b@1.0"
}
```

Use Mockito `ArgumentCaptor<String>` for the `flowSnapshotJson` argument passed to `runStateTxService.createRun(...)`.

- [ ] **Step 2: Add a failing validation test for missing arm B agent**

Add:

```java
@Test
void createCaseRejectsSkillVariantWithoutBothCodingAgents() {
    // Call service.createCase with artifactType=SKILL, artifactId=skill-a,
    // artifactTypeB=SKILL, artifactIdB=skill-b, codingAgentA=claude, codingAgentB=null.
    // Expect ValidationException:
    // "coding_agent_a and coding_agent_b are required for skill benchmark variants"
}
```

- [ ] **Step 3: Implement create-case persistence**

In `BenchmarkService.createCase(...)`:

- Normalize `codingAgentA` and `codingAgentB`.
- If `artifactType` is `SKILL` and both arms are present, require both agents.
- Set:

```java
.artifactVersionId(command.artifactVersionId())
.artifactBVersionId(command.artifactVersionIdB())
.codingAgentA(normalizedCodingAgentA)
.codingAgentB(normalizedCodingAgentB)
```

- If artifact type is `RULE` and either `codingAgentA` or `codingAgentB` is present, throw:

```java
throw new ValidationException("per-arm coding agents are currently supported only for SKILL benchmarks");
```

- [ ] **Step 4: Implement per-arm start logic**

In `BenchmarkService.startRun(...)`:

- Resolve Arm A skill using `artifactVersionIdOverride` if provided, otherwise `benchCase.getArtifactVersionId()`, otherwise latest by reference.
- Resolve Arm B skill using `artifactVersionIdBOverride` if provided, otherwise `benchCase.getArtifactBVersionId()`, otherwise latest by reference.
- Determine agents:

```java
String agentA = resolveArmAgent(command.codingAgentA(), command.codingAgent(), benchCase.getCodingAgentA(), resolvedA.codingAgent(), "a");
String agentB = resolveArmAgent(command.codingAgentB(), command.codingAgent(), benchCase.getCodingAgentB(), resolvedB != null ? resolvedB.codingAgent() : null, "b");
```

The fallback order is:

1. explicit arm override,
2. legacy `coding_agent` override,
3. case arm agent,
4. resolved skill provider,
5. `"claude"`.

- Build flows:

```java
FlowModel flowA = buildFlow(benchmarkRunId, "a", instruction, ArtifactType.SKILL, resolvedA.canonicalName(), agentA);
FlowModel flowB = buildFlow(benchmarkRunId, "b", instruction, ArtifactType.SKILL, resolvedB.canonicalName(), agentB);
```

- Persist run:

```java
.codingAgent(agentA)
.codingAgentA(agentA)
.codingAgentB(agentB)
```

- [ ] **Step 5: Keep rule behavior stable**

Do not remove existing rule tests unless the product explicitly drops rule benchmarks. For rule benchmarks with no per-arm agent fields, keep existing single-agent inference and same-agent validation.

- [ ] **Step 6: Run focused backend tests**

Run:

```bash
cd backend && ./gradlew test --tests "ru.hgd.sdlc.application.benchmark.BenchmarkServiceTest"
```

Expected: all `BenchmarkServiceTest` tests pass.

- [ ] **Step 7: Commit**

```bash
git add backend/src/main/java/ru/hgd/sdlc/application/benchmark/BenchmarkService.java backend/src/test/java/ru/hgd/sdlc/benchmark/application/BenchmarkServiceTest.java
git commit -m "feat(benchmark): run skill arms with separate agents"
```

---

## Task 5: Update REST Coverage

**Files:**
- Modify: `backend/src/test/java/ru/hgd/sdlc/benchmark/BenchmarkControllerTest.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/adapters/rest/benchmark/BenchmarkController.java`

- [ ] **Step 1: Add REST test for create case serialization**

Add a test named:

```java
@Test
void createSkillVariantCaseReturnsArmAgents() throws Exception {
    String token = loginAsTestUser();
    UUID projectId = createProject(token);

    String body = objectMapper.writeValueAsString(Map.of(
            "name", "Skill variant " + UUID.randomUUID(),
            "instruction", "Implement feature X",
            "project_id", projectId.toString(),
            "artifact_type", "SKILL",
            "artifact_id", "skill-a",
            "artifact_type_b", "SKILL",
            "artifact_id_b", "skill-b",
            "coding_agent_a", "claude",
            "coding_agent_b", "codex"
    ));

    mockMvc.perform(post("/api/benchmark/cases")
                    .header("Authorization", "Bearer " + token)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(body))
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.data.artifact_type").value("SKILL"))
            .andExpect(jsonPath("$.data.artifact_id").value("skill-a"))
            .andExpect(jsonPath("$.data.artifact_type_b").value("SKILL"))
            .andExpect(jsonPath("$.data.artifact_id_b").value("skill-b"))
            .andExpect(jsonPath("$.data.coding_agent_a").value("claude"))
            .andExpect(jsonPath("$.data.coding_agent_b").value("codex"));
}
```

If the service validates actual skill existence on create, adjust this test to use existing seeded test skills or move this coverage to a mapper/unit test.

- [ ] **Step 2: Run controller test**

Run:

```bash
cd backend && ./gradlew test --tests "ru.hgd.sdlc.benchmark.BenchmarkControllerTest"
```

Expected: all controller tests pass.

- [ ] **Step 3: Commit**

```bash
git add backend/src/main/java/ru/hgd/sdlc/adapters/rest/benchmark/BenchmarkController.java backend/src/test/java/ru/hgd/sdlc/benchmark/BenchmarkControllerTest.java
git commit -m "test(benchmark): cover skill variant API fields"
```

---

## Task 6: Update Benchmark List UI

**Files:**
- Modify: `frontend/src/pages/Benchmark.jsx`

- [ ] **Step 1: Replace shared coding-agent state with per-arm selectors**

In the New Benchmark Case modal, remove the single `coding_agent` form item for skill mode. Add:

```jsx
<Form.Item
  label="Arm A coding agent"
  name="coding_agent_a"
  rules={[{ required: artifactType === 'SKILL', message: 'Arm A coding agent is required' }]}
>
  <Select allowClear placeholder="Select agent for A" options={CODING_AGENT_OPTIONS} />
</Form.Item>

<Form.Item
  label="Skill A"
  name="artifact_id"
  rules={[{ required: artifactType === 'SKILL', message: 'Skill A is required' }]}
>
  <Select
    showSearch
    placeholder="Select skill for A"
    filterOption={(input, opt) => (opt?.label ?? '').toLowerCase().includes(input.toLowerCase())}
    options={skillOptionsA}
  />
</Form.Item>

<Form.Item
  label="Arm B coding agent"
  name="coding_agent_b"
  rules={[{ required: artifactType === 'SKILL', message: 'Arm B coding agent is required' }]}
>
  <Select allowClear placeholder="Select agent for B" options={CODING_AGENT_OPTIONS} />
</Form.Item>

<Form.Item
  label="Skill B"
  name="artifact_id_b"
  rules={[{ required: artifactType === 'SKILL', message: 'Skill B is required' }]}
>
  <Select
    showSearch
    placeholder="Select skill for B"
    filterOption={(input, opt) => (opt?.label ?? '').toLowerCase().includes(input.toLowerCase())}
    options={skillOptionsB}
  />
</Form.Item>
```

- [ ] **Step 2: Add per-arm option memos**

Use separate form watchers:

```jsx
const caseFormCodingAgentA = Form.useWatch('coding_agent_a', caseForm);
const caseFormCodingAgentB = Form.useWatch('coding_agent_b', caseForm);
```

Build options:

```jsx
const skillOptionsA = useMemo(() => {
  const selectedAgent = normalizeCodingAgent(caseFormCodingAgentA);
  return skills
    .filter((s) => !selectedAgent || normalizeCodingAgent(s.coding_agent) === selectedAgent)
    .map((s) => ({
      value: s.skill_id,
      label: `${s.skill_id}${s.name ? ` - ${s.name}` : ''}${s.coding_agent ? ` [${s.coding_agent}]` : ''}`,
    }));
}, [skills, caseFormCodingAgentA]);

const skillOptionsB = useMemo(() => {
  const selectedAgent = normalizeCodingAgent(caseFormCodingAgentB);
  return skills
    .filter((s) => !selectedAgent || normalizeCodingAgent(s.coding_agent) === selectedAgent)
    .map((s) => ({
      value: s.skill_id,
      label: `${s.skill_id}${s.name ? ` - ${s.name}` : ''}${s.coding_agent ? ` [${s.coding_agent}]` : ''}`,
    }));
}, [skills, caseFormCodingAgentB]);
```

- [ ] **Step 3: Send new create payload**

In `handleCreateCase`, send:

```jsx
body: JSON.stringify({
  instruction: values.instruction,
  project_id: values.project_id,
  name: values.name || null,
  artifact_type: 'SKILL',
  artifact_id: values.artifact_id || null,
  artifact_type_b: 'SKILL',
  artifact_id_b: values.artifact_id_b || null,
  coding_agent_a: normalizeCodingAgent(values.coding_agent_a),
  coding_agent_b: normalizeCodingAgent(values.coding_agent_b),
})
```

- [ ] **Step 4: Update case display**

Where the table/mobile card shows `Run A` and `Run B`, include agents:

```jsx
<span className="benchmark-table-artifact-label">Run A:</span>
<span className="benchmark-table-artifact-value">{`${bc.artifact_id} [${bc.coding_agent_a || 'agent?'}]`}</span>
```

Use the same format for B.

- [ ] **Step 5: Frontend build**

Run:

```bash
cd frontend && npm run build
```

Expected: build succeeds.

- [ ] **Step 6: Commit**

```bash
git add frontend/src/pages/Benchmark.jsx
git commit -m "feat(benchmark): select per-arm skill agents"
```

---

## Task 7: Update Start Run And Rerun UI

**Files:**
- Modify: `frontend/src/pages/Benchmark.jsx`
- Modify: `frontend/src/pages/BenchmarkLab.jsx`

- [ ] **Step 1: Start Run modal uses per-arm defaults**

When opening Start Run, initialize:

```jsx
runForm.setFieldsValue({
  coding_agent_a: benchCase.coding_agent_a || inferCaseCodingAgent(benchCase),
  coding_agent_b: benchCase.coding_agent_b || inferCaseCodingAgent(benchCase),
  project_id: benchCase.project_id,
  instruction: benchCase.instruction,
});
```

- [ ] **Step 2: Replace single start-run coding-agent field**

In the Start Run form, use:

```jsx
<Form.Item label="Arm A coding agent" name="coding_agent_a">
  <Select options={CODING_AGENT_OPTIONS} />
</Form.Item>
<Form.Item label="Arm B coding agent" name="coding_agent_b">
  <Select options={CODING_AGENT_OPTIONS} />
</Form.Item>
```

Send:

```jsx
body: JSON.stringify({
  case_id: runModalCase.id,
  instruction_override: values.instruction || null,
  project_id_override: values.project_id || null,
  coding_agent_a: normalizeCodingAgent(values.coding_agent_a),
  coding_agent_b: normalizeCodingAgent(values.coding_agent_b),
})
```

- [ ] **Step 3: Lab rerun sends per-arm agents**

In `BenchmarkLab.jsx`, find the rerun action payload and replace any single `coding_agent` field with:

```jsx
coding_agent_a: selectedRun?.coding_agent_a || selectedRun?.coding_agent || null,
coding_agent_b: selectedRun?.coding_agent_b || selectedRun?.coding_agent || null,
```

- [ ] **Step 4: Lab displays arm agents**

Near existing Arm A/Arm B artifact labels, render:

```jsx
<Tag>{selectedRun?.coding_agent_a || selectedRun?.coding_agent || 'agent?'}</Tag>
```

and:

```jsx
<Tag>{selectedRun?.coding_agent_b || selectedRun?.coding_agent || 'agent?'}</Tag>
```

- [ ] **Step 5: Frontend build**

Run:

```bash
cd frontend && npm run build
```

Expected: build succeeds.

- [ ] **Step 6: Commit**

```bash
git add frontend/src/pages/Benchmark.jsx frontend/src/pages/BenchmarkLab.jsx
git commit -m "feat(benchmark): rerun skill variants per arm"
```

---

## Task 8: End-To-End Verification

**Files:**
- No new files.

- [ ] **Step 1: Run focused backend tests**

```bash
cd backend && ./gradlew test --tests "ru.hgd.sdlc.application.benchmark.BenchmarkServiceTest" --tests "ru.hgd.sdlc.benchmark.BenchmarkControllerTest"
```

Expected: all selected tests pass.

- [ ] **Step 2: Run full backend tests if time allows**

```bash
cd backend && ./gradlew test
```

Expected: all tests pass.

- [ ] **Step 3: Run frontend build**

```bash
cd frontend && npm run build
```

Expected: build succeeds.

- [ ] **Step 4: Manual smoke**

Start backend and frontend:

```bash
cd backend && ./gradlew bootRun
cd frontend && npm run dev
```

In the browser:

1. Open Benchmark.
2. Click New Benchmark Case.
3. Select `SKILL`.
4. Select Arm A agent `claude` and a Claude skill.
5. Select Arm B agent `codex` and a Codex skill.
6. Create the case.
7. Start run.
8. Confirm Benchmark Lab shows Arm A and Arm B with different agents.
9. Open each runtime run and confirm its flow snapshot has the expected `coding_agent`.

- [ ] **Step 5: Final commit if verification required fixes**

```bash
git status -sb
git add backend frontend
git commit -m "fix(benchmark): verify skill variant flow"
```

Only commit if verification produced additional fixes.

---

## Acceptance Criteria

- New Benchmark Case can create a skill benchmark with separate Arm A and Arm B coding agents.
- Arm A skill selector is filtered by Arm A coding agent.
- Arm B skill selector is filtered by Arm B coding agent.
- Backend persists per-arm agent fields on benchmark cases and runs.
- Start Run creates two runtime runs where each flow snapshot has the correct arm-specific `coding_agent`.
- Existing single-agent rule benchmark tests still pass.
- REST responses include `coding_agent_a` and `coding_agent_b`.
- Frontend build succeeds.
- Focused benchmark backend tests pass.

## Self-Review

- Spec coverage: the plan covers skill-only Arm A/Arm B artifact IDs, optional version IDs, and coding agents.
- Placeholder scan: no implementation task relies on "TBD" or unspecified validation behavior.
- Type consistency: JSON names use existing `_b` convention for B-side fields and add explicit `coding_agent_a` / `coding_agent_b`.
- Known gap: runtime per-agent dispatch may need a prerequisite change if `AiNodeExecutionService` still enforces global `runtime.coding_agent` equality.
