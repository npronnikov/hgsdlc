# AI `env` Variables For Run Launch Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Добавить передачу пользовательских переменных запуска в AI node instruction через `env.<name>` для запусков из `RunLaunch`, debug-режима и API.

**Architecture:** Значения `env` передаются в `create run`, сохраняются в `runs.environment_json`, затем прокидываются в FreeMarker model как отдельный корневой объект `env` (вместе с `run` и `step`). Перед созданием run выполняется preflight-валидация: из всех AI-нод flow извлекаются ссылки на `env.*`, после чего проверяется, что все требуемые ключи переданы.

**Tech Stack:** Spring Boot (Java 21), JPA/Hibernate, Liquibase, FreeMarker, React + Ant Design, JUnit 5, MockMvc.

---

## End-to-End Runtime Logic

1. Пользователь выбирает flow в `RunLaunch` или открывает запуск draft-flow в `FlowDebugger`.
2. Frontend загружает `flow_yaml`, парсит список нод и сканирует **только AI-ноды** на обращения к `env.*` (`env.key` и `env["key"]` / `env['key']`).
3. Если `env`-переменные найдены, UI рендерит динамическую форму `Environment variables` с обязательными полями для каждого найденного ключа.
4. При нажатии `Launch` / `Run draft` UI отправляет объект `env` в payload `/api/runs`.
5. При API-запуске (`/api/runs` и `/api/external/v1/runs/launch`) backend выполняет ту же валидацию: скан AI instructions, сравнение `required vs provided`.
6. Если не все переменные переданы, run **не создается**, API возвращает `400` с явной ошибкой `Missing env variables: ...`.
7. Если валидация прошла, run создается, `env` сохраняется в `runs.environment_json`, а затем доступен в AI instruction template как `env.<name>`.

## Important Details And Constraints

1. Поддерживаем только пространство имен `env` для пользовательских переменных; `run` и `step` остаются read-only runtime model.
2. Сканер должен учитывать только чтение `env.*`, а не объявления FreeMarker-переменных (`<#assign ...>` на левой стороне).
3. Frontend-сканер нужен для UX, но источник истины — backend preflight validation (защита для прямых API-вызовов).
4. Поддержка только для AI-нод: command/human_* ноды не участвуют в извлечении required `env` keys.
5. Если flow не использует `env.*`, форма в UI не показывается, а `env` может быть пустым объектом.
6. Для детерминизма сортировать ключи `env` лексикографически в UI и в тексте ошибки backend.
7. Значения `env` сохраняются как JSON-объект без вложенных служебных полей; в шаблоне доступны как есть.

### Task 1: Persist `env` In Run Entity

**Files:**
- Create: `backend/src/main/resources/db/changelog/059-runtime-run-environment.sql`
- Modify: `backend/src/main/resources/db/changelog/db.changelog-master.yaml`
- Modify: `backend/src/main/java/ru/hgd/sdlc/domain/execution/RunEntity.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/RunStateTxService.java`

- [x] **Step 1: Write failing persistence test for `environment_json` round-trip**

```java
@Test
void runEntityPersistsEnvironmentJson() {
    RunEntity run = RunEntity.builder()
            .id(UUID.randomUUID())
            .projectId(UUID.randomUUID())
            .targetBranch("main")
            .flowCanonicalName("flow@test")
            .flowSnapshotJson("{}")
            .status(RunStatus.CREATED)
            .currentNodeId("n1")
            .featureRequest("req")
            .createdBy("tester")
            .createdAt(Instant.now())
            .environmentJson("{\"ticket\":\"ABC-1\"}")
            .build();
    runRepository.save(run);
    assertThat(runRepository.findById(run.getId()).orElseThrow().getEnvironmentJson())
            .isEqualTo("{\"ticket\":\"ABC-1\"}");
}
```

- [x] **Step 2: Run test and verify FAIL**

Run: `cd backend && ./gradlew test --tests "*RunRepository*"`
Expected: FAIL (missing column/field).

- [x] **Step 3: Add DB column + entity field + tx wiring**

```sql
--changeset hgd:059-runtime-run-environment
ALTER TABLE runs ADD COLUMN environment_json TEXT;
```

```java
@Column(name = "environment_json", columnDefinition = "TEXT")
private String environmentJson;
```

```java
public RunEntity createRun(..., String environmentJson, ...) {
    RunEntity entity = RunEntity.builder()
        ...
        .environmentJson(environmentJson)
        .build();
}
```

- [x] **Step 4: Run test and verify PASS**

Run: `cd backend && ./gradlew test --tests "*RunRepository*"`
Expected: PASS.

- [x] **Step 5: Commit**

```bash
git add backend/src/main/resources/db/changelog/059-runtime-run-environment.sql \
        backend/src/main/resources/db/changelog/db.changelog-master.yaml \
        backend/src/main/java/ru/hgd/sdlc/domain/execution/RunEntity.java \
        backend/src/main/java/ru/hgd/sdlc/application/execution/RunStateTxService.java

git commit -m "feat(runtime): persist run env payload"
```

### Task 2: Accept `env` In Internal/External Run Create API

**Files:**
- Modify: `backend/src/main/java/ru/hgd/sdlc/adapters/rest/runtime/RuntimeController.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/adapters/rest/runtime/RuntimeRestMapper.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/adapters/rest/external/ExternalRuntimeController.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/command/CreateRunCommand.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunLifecycleService.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/support/CreateRunValidator.java`

- [x] **Step 1: Write failing API contract tests for `env` payload**

```java
String body = objectMapper.writeValueAsString(Map.of(
    "project_id", project.getId(),
    "target_branch", "main",
    "flow_canonical_name", flow.getCanonicalName(),
    "feature_request", "Implement",
    "ai_session_mode", "isolated_attempt_sessions",
    "publish_mode", "local",
    "env", Map.of("ticket", "ABC-1")
));

mockMvc.perform(post("/api/runs")...)
       .andExpect(status().isCreated());

RunEntity run = runRepository.findById(runId).orElseThrow();
assertThat(run.getEnvironmentJson()).contains("ticket");
```

- [x] **Step 2: Run test and verify FAIL**

Run: `cd backend && ./gradlew test --tests "*RuntimeControllerTest"`
Expected: FAIL (unknown field/not stored).

- [x] **Step 3: Extend REST DTO + command + validation**

```java
public record RunCreateRequest(..., @JsonProperty("env") Map<String, Object> env) {}
```

```java
public record CreateRunCommand(..., Map<String, Object> env, Boolean debugMode) {}
```

```java
if (command.env() != null && command.env().size() > 100) {
    throw new ValidationException("env supports up to 100 keys");
}
```

```java
String environmentJson = jsonPayloads.toJson(command.env() == null ? Map.of() : command.env());
```

- [x] **Step 4: Wire external API `/api/external/v1/runs/launch` with same `env` semantics**

```java
record ExternalLaunchRequest(..., @JsonProperty("env") Map<String, Object> env, ... ) {}
```

- [x] **Step 5: Run tests and verify PASS**

Run: `cd backend && ./gradlew test --tests "*RuntimeControllerTest" --tests "*RuntimeApiContractTest"`
Expected: PASS.

- [x] **Step 6: Commit**

```bash
git add backend/src/main/java/ru/hgd/sdlc/adapters/rest/runtime/RuntimeController.java \
        backend/src/main/java/ru/hgd/sdlc/adapters/rest/runtime/RuntimeRestMapper.java \
        backend/src/main/java/ru/hgd/sdlc/adapters/rest/external/ExternalRuntimeController.java \
        backend/src/main/java/ru/hgd/sdlc/application/execution/command/CreateRunCommand.java \
        backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunLifecycleService.java \
        backend/src/main/java/ru/hgd/sdlc/application/execution/support/CreateRunValidator.java

git commit -m "feat(runtime): accept env in run create APIs"
```

### Task 3: Validate Required `env.*` Variables From AI Instructions

**Files:**
- Create: `backend/src/main/java/ru/hgd/sdlc/application/execution/service/AiInstructionEnvVarScanner.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunLifecycleService.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/support/CreateRunValidator.java`
- Test: `backend/src/test/java/ru/hgd/sdlc/runtime/application/RunLifecycleServiceTest.java`

- [x] **Step 1: Write failing tests for missing env vars**

```java
@Test
void createRunFailsWhenRequiredEnvMissing() {
    // flow AI instruction: "Work with ${env.ticket} and ${env[\"team\"]}"
    // request env contains only ticket
    assertThatThrownBy(() -> service.createRun(command, user))
        .isInstanceOf(ValidationException.class)
        .hasMessageContaining("Missing env variables")
        .hasMessageContaining("team");
}
```

- [x] **Step 2: Run test and verify FAIL**

Run: `cd backend && ./gradlew test --tests "*RunLifecycleServiceTest"`
Expected: FAIL (validation not implemented).

- [x] **Step 3: Implement AI-only scanner + preflight validation**

```java
// Matches: env.foo and env["foo"] or env['foo']
private static final Pattern DOT = Pattern.compile("\\benv\\.([A-Za-z_][A-Za-z0-9_]*)");
private static final Pattern BRACKET = Pattern.compile("\\benv\\[(?:\"([^\"]+)\"|'([^']+)')\\]");

public Set<String> collectRequiredEnvVars(FlowModel flow) {
    return flow.getNodes().stream()
        .filter(node -> NodeKind.AI.equals(normalizeNodeKind(node)))
        .map(NodeModel::getInstruction)
        .filter(Objects::nonNull)
        .flatMap(instruction -> extract(instruction).stream())
        .collect(Collectors.toCollection(TreeSet::new));
}
```

```java
Set<String> required = aiInstructionEnvVarScanner.collectRequiredEnvVars(flowModel);
Set<String> provided = normalizeEnvKeys(command.env());
Set<String> missing = subtract(required, provided);
if (!missing.isEmpty()) {
    throw new ValidationException("Missing env variables: " + String.join(", ", missing));
}
```

- [x] **Step 4: Run tests and verify PASS**

Run: `cd backend && ./gradlew test --tests "*RunLifecycleServiceTest"`
Expected: PASS.

- [x] **Step 5: Commit**

```bash
git add backend/src/main/java/ru/hgd/sdlc/application/execution/service/AiInstructionEnvVarScanner.java \
        backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunLifecycleService.java \
        backend/src/main/java/ru/hgd/sdlc/application/execution/support/CreateRunValidator.java \
        backend/src/test/java/ru/hgd/sdlc/runtime/application/RunLifecycleServiceTest.java

git commit -m "feat(runtime): validate required env vars for ai instructions"
```

### Task 4: Expose `env` In Template Model For AI Instruction Rendering

**Files:**
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/service/StepContextResolver.java`
- Test: `backend/src/test/java/ru/hgd/sdlc/runtime/application/service/StepContextResolverTest.java`
- Test: `backend/src/test/java/ru/hgd/sdlc/runtime/application/service/InstructionTemplateRendererTest.java`

- [x] **Step 1: Write failing tests for `${env.*}` rendering**

```java
Map<String, Object> model = resolver.resolve(runWithEnv("{\"ticket\":\"ABC-1\"}"), flow);
assertThat(((Map<?, ?>) model.get("env")).get("ticket")).isEqualTo("ABC-1");
```

```java
String rendered = renderer.renderInstruction("Ticket: ${env.ticket}", model);
assertThat(rendered).contains("Ticket: ABC-1");
```

- [x] **Step 2: Run tests and verify FAIL**

Run: `cd backend && ./gradlew test --tests "*StepContextResolverTest" --tests "*InstructionTemplateRendererTest"`
Expected: FAIL (`env` missing in model).

- [x] **Step 3: Add `env` object to model**

```java
return Map.of(
    "step", step,
    "run", buildRunModel(run),
    "env", parseEnvironmentModel(run)
);
```

```java
private Map<String, Object> parseEnvironmentModel(RunEntity run) {
    if (run == null || run.getEnvironmentJson() == null || run.getEnvironmentJson().isBlank()) {
        return Map.of();
    }
    Object parsed = objectMapper.readValue(run.getEnvironmentJson(), new TypeReference<Object>() {});
    return parsed instanceof Map<?, ?> m ? castStringObjectMap(m) : Map.of();
}
```

- [x] **Step 4: Run tests and verify PASS**

Run: `cd backend && ./gradlew test --tests "*StepContextResolverTest" --tests "*InstructionTemplateRendererTest"`
Expected: PASS.

- [x] **Step 5: Commit**

```bash
git add backend/src/main/java/ru/hgd/sdlc/application/execution/service/StepContextResolver.java \
        backend/src/test/java/ru/hgd/sdlc/runtime/application/service/StepContextResolverTest.java \
        backend/src/test/java/ru/hgd/sdlc/runtime/application/service/InstructionTemplateRendererTest.java

git commit -m "feat(runtime): expose env template model for ai nodes"
```

### Task 5: Flow Scan And Dynamic `env` Form In Frontend

**Files:**
- Create: `frontend/src/utils/envVariables.js`
- Modify: `frontend/src/pages/RunLaunch.jsx`
- Modify: `frontend/src/pages/FlowDebugger.jsx`
- Optional Modify: `frontend/src/styles.css` (если нужна легкая стилизация блока с env-полями)

- [x] **Step 1: Add reusable parser for required `env` keys from AI node instructions**

```js
export function collectRequiredEnvVarsFromNodes(nodes = []) {
  const required = new Set();
  const dot = /\benv\.([A-Za-z_][A-Za-z0-9_]*)/g;
  const bracket = /\benv\[(?:"([^"]+)"|'([^']+)')\]/g;

  nodes.forEach((node) => {
    const kind = String(node?.type || node?.node_kind || '').trim().toLowerCase();
    if (kind !== 'ai') return;
    const instruction = String(node?.instruction || '');
    for (const m of instruction.matchAll(dot)) required.add(m[1]);
    for (const m of instruction.matchAll(bracket)) required.add(m[1] || m[2]);
  });

  return [...required].sort();
}
```

- [x] **Step 2: Wire scan-on-flow-select in `RunLaunch`**

```js
useEffect(() => {
  if (!selectedFlowId) {
    setRequiredEnvVars([]);
    form.setFieldValue('env', {});
    return;
  }
  // already loaded: flowDetails.flow_yaml
  const { rawNodes } = parseFlowSnapshot(flowDetails.flow_yaml);
  const keys = collectRequiredEnvVarsFromNodes(rawNodes);
  setRequiredEnvVars(keys);
}, [selectedFlowId]);
```

- [x] **Step 3: Render dynamic `Environment variables` section in `RunLaunch`**

```js
{requiredEnvVars.length > 0 && (
  <Card title="Environment variables">
    {requiredEnvVars.map((key) => (
      <Form.Item
        key={key}
        label={`env.${key}`}
        name={['env', key]}
        rules={[{ required: true, message: `Enter value for env.${key}` }]}
      >
        <Input />
      </Form.Item>
    ))}
  </Card>
)}
```

- [x] **Step 4: Wire scan-on-flow-select in `FlowDebugger` run modal**

```js
// before opening run modal or when debug flow changes:
const keys = collectRequiredEnvVarsFromNodes(draftFlowNodes);
setRequiredEnvVars(keys);
runDraftForm.setFieldValue('env', {});
```

- [x] **Step 5: Render dynamic `Environment variables` in debug modal and include in launch payload**

```js
body: JSON.stringify({
  project_id: selectedProject.id,
  target_branch: normalizedTargetBranch,
  flow_canonical_name: debugCanonicalName,
  feature_request: featureRequest.trim(),
  ai_session_mode: 'isolated_attempt_sessions',
  publish_mode: normalizedPublishMode,
  pr_commit_strategy: normalizedPublishMode === 'pr' ? 'squash' : undefined,
  work_branch: resolvedWorkBranch,
  gate_mode: 'require_all_gates',
  debug_mode: true,
  env: buildEnvObject(values.env || {})
})
```

- [x] **Step 6: Verify frontend build**

Run: `cd frontend && npm run build`
Expected: BUILD SUCCESS.

- [ ] **Step 7: Manual UI acceptance checks (no dedicated frontend test runner)**

Run:
- Open `RunLaunch`, select flow with `env.*` in AI instruction.
- Verify env-form appears with all required keys.
- Switch to flow without `env.*`, verify env-form disappears.
- Open `FlowDebugger`, start draft run, verify same behavior in modal.

Expected:
- Dynamic form is deterministic and consistent with selected flow.
- Launch request contains `env` object only with filled keys.

- [x] **Step 8: Commit**

```bash
git add frontend/src/utils/envVariables.js \
        frontend/src/pages/RunLaunch.jsx \
        frontend/src/pages/FlowDebugger.jsx

git commit -m "feat(frontend): collect and submit env vars for ai runs"
```

### Task 6: Integration And Contract Regression Coverage

**Files:**
- Modify: `backend/src/test/java/ru/hgd/sdlc/runtime/RuntimeControllerTest.java`
- Modify: `backend/src/test/java/ru/hgd/sdlc/runtime/RuntimeApiContractTest.java`
- Modify: `backend/src/test/java/ru/hgd/sdlc/runtime/support/RuntimeIntegrationTestBase.java`
- Create: `backend/src/test/java/ru/hgd/sdlc/runtime/ExternalRuntimeControllerTest.java`
- Modify: `docs/spec/execution/runtime_variables/spec.md`

- [x] **Step 1: Add integration tests for success and missing env**

```java
// success: env provided
UUID runId = createRunViaApi(token, project.getId(), flow.getCanonicalName(), "Request", "isolated_attempt_sessions", null,
        Map.of("ticket", "ABC-1"));

// fail: missing env
mockMvc.perform(post("/api/runs")...)
       .andExpect(status().isBadRequest())
       .andExpect(jsonPath("$.error").value(containsString("Missing env variables")));
```

- [x] **Step 2: Add external API test with `env`**

```java
mockMvc.perform(post("/api/external/v1/runs/launch")
        .header("X-API-Key", apiKey)
        .contentType(MediaType.APPLICATION_JSON)
        .content(bodyWithEnv))
    .andExpect(status().isCreated());
```

- [x] **Step 3: Update helper overload for createRun with `env`**

```java
protected UUID createRunViaApi(..., String gateMode, Map<String, Object> env) throws Exception {
    ...
    if (env != null) payload.put("env", env);
}
```

- [x] **Step 4: Update runtime variables spec with new root object**

```md
Template model roots:
- `step`
- `run`
- `env`
```

- [x] **Step 5: Add API contract assertion for missing env validation error**

```java
mockMvc.perform(post("/api/runs")...)
       .andExpect(status().isBadRequest())
       .andExpect(jsonPath("$.error").value(containsString("Missing env variables:")));
```

- [x] **Step 6: Run full backend verification**

Run: `cd backend && ./gradlew test`
Expected: all tests PASS.

- [ ] **Step 7: Commit**

```bash
git add backend/src/test/java/ru/hgd/sdlc/runtime/RuntimeControllerTest.java \
        backend/src/test/java/ru/hgd/sdlc/runtime/RuntimeApiContractTest.java \
        backend/src/test/java/ru/hgd/sdlc/runtime/support/RuntimeIntegrationTestBase.java \
        backend/src/test/java/ru/hgd/sdlc/runtime/ExternalRuntimeControllerTest.java \
        docs/spec/execution/runtime_variables/spec.md

git commit -m "test(runtime): cover env run variables end-to-end"
```

### Task 7: Final Verification And Rollout Safety

**Files:**
- Modify: `frontend/src/utils/errorMessages.js`
- Optional Modify: `docs/agent/create-flow-instruction.md`

- [ ] **Step 1: Map backend validation to user-friendly frontend message**

```js
{ re: /Missing env variables:/i, msg: 'Flow requires env variables. Fill all env.* fields before launch.' }
```

- [ ] **Step 2: Run targeted smoke checks manually**

Run:
- `cd backend && ./gradlew test --tests "*RuntimeControllerTest" --tests "*RuntimeApiContractTest"`
- `cd frontend && npm run build`

Expected:
- backend tests PASS
- frontend build PASS

- [ ] **Step 3: Commit**

```bash
git add frontend/src/utils/errorMessages.js docs/agent/create-flow-instruction.md
git commit -m "docs(runtime): describe env variables for ai instruction templates"
```
