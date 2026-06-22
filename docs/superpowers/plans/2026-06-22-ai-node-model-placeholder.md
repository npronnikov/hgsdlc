# AI Node Model Placeholder Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Add optional `model` on AI nodes so flow YAML can pass a per-node model into agent launch commands through `{{MODEL}}`, and update default launch templates to include that placeholder.

**Architecture:** The backend remains CLI-agnostic: it only carries `node.model` from YAML/UI into `CodingAgentPort.applyCommandTemplate(...)` and replaces `{{MODEL}}` just like `{{PROMPT}}` and `{{PROJECT_ROOT}}`. The frontend only edits and persists the new field, while backend and frontend default launch templates are updated together so Settings stay in sync.

**Tech Stack:** Java 21, Spring Boot, Jackson, JUnit 5, Mockito, React, Vite, Ant Design

---

## Scope Notes

- Spec mismatch 1: `codex` already has a model in [backend/src/main/resources/runtime/agent-settings-json/codex.settings.json](/Users/nick/IdeaProjects/human-guided-development/backend/src/main/resources/runtime/agent-settings-json/codex.settings.json:1) and [frontend/src/pages/Settings.jsx](/Users/nick/IdeaProjects/human-guided-development/frontend/src/pages/Settings.jsx:59). This plan does not remove that source; it only exposes and wires `{{MODEL}}`.
- Spec mismatch 2: empty `{{MODEL}}` can yield broken commands such as `--model` without a value or `CODEX_MODEL=` overriding a default. That behavior must be documented as accepted admin responsibility for this iteration.
- User-added scope: default launch commands must be updated in both backend and frontend. Init commands stay unchanged.

## File Map

- Modify: [backend/src/main/java/ru/hgd/sdlc/application/catalog/workflow/result/NodeModel.java](/Users/nick/IdeaProjects/human-guided-development/backend/src/main/java/ru/hgd/sdlc/application/catalog/workflow/result/NodeModel.java)
  Responsibility: flow node DTO used by YAML parsing, snapshots, and execution.
- Modify: [backend/src/main/resources/schemas/node-ai.schema.json](/Users/nick/IdeaProjects/human-guided-development/backend/src/main/resources/schemas/node-ai.schema.json)
  Responsibility: JSON schema validation for AI nodes in flow YAML.
- Modify: [backend/src/main/java/ru/hgd/sdlc/application/execution/port/out/CodingAgentPort.java](/Users/nick/IdeaProjects/human-guided-development/backend/src/main/java/ru/hgd/sdlc/application/execution/port/out/CodingAgentPort.java)
  Responsibility: materialize prompt/rules/skills and resolve runtime shell commands.
- Modify: [backend/src/main/java/ru/hgd/sdlc/application/execution/service/AiNodeExecutionService.java](/Users/nick/IdeaProjects/human-guided-development/backend/src/main/java/ru/hgd/sdlc/application/execution/service/AiNodeExecutionService.java)
  Responsibility: construct `MaterializationRequest` for AI execution.
- Modify: [backend/src/main/java/ru/hgd/sdlc/application/settings/AgentTemplateLoader.java](/Users/nick/IdeaProjects/human-guided-development/backend/src/main/java/ru/hgd/sdlc/application/settings/AgentTemplateLoader.java)
  Responsibility: backend defaults for launch/init command templates.
- Modify: [frontend/src/components/flow/NodeEditPanel.jsx](/Users/nick/IdeaProjects/human-guided-development/frontend/src/components/flow/NodeEditPanel.jsx)
  Responsibility: AI node editor UI.
- Modify: [frontend/src/pages/Settings.jsx](/Users/nick/IdeaProjects/human-guided-development/frontend/src/pages/Settings.jsx)
  Responsibility: frontend defaults for launch/init command templates and settings reset flows.
- Modify: [backend/src/test/java/ru/hgd/sdlc/application/execution/service/AiNodeExecutionServiceTest.java](/Users/nick/IdeaProjects/human-guided-development/backend/src/test/java/ru/hgd/sdlc/application/execution/service/AiNodeExecutionServiceTest.java)
  Responsibility: verify `node.model` is forwarded into materialization.
- Modify: [backend/src/test/java/ru/hgd/sdlc/runtime/application/CodingAgentPortRulesPolicyTest.java](/Users/nick/IdeaProjects/human-guided-development/backend/src/test/java/ru/hgd/sdlc/runtime/application/CodingAgentPortRulesPolicyTest.java)
  Responsibility: verify `CodingAgentPort` materialization still works and covers template substitution.
- Modify: [backend/src/test/java/ru/hgd/sdlc/application/settings/SettingsServiceTest.java](/Users/nick/IdeaProjects/human-guided-development/backend/src/test/java/ru/hgd/sdlc/application/settings/SettingsServiceTest.java)
  Responsibility: verify backend defaults exposed via settings service.
- Modify: [backend/src/test/java/ru/hgd/sdlc/application/settings/AgentTemplateLoaderTest.java](/Users/nick/IdeaProjects/human-guided-development/backend/src/test/java/ru/hgd/sdlc/application/settings/AgentTemplateLoaderTest.java)
  Responsibility: verify exact backend default launch template strings.

### Task 1: Add `model` to AI node contract

**Files:**
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/catalog/workflow/result/NodeModel.java`
- Modify: `backend/src/main/resources/schemas/node-ai.schema.json`
- Test: `backend/src/test/java/ru/hgd/sdlc/benchmark/application/BenchmarkServiceTest.java` (existing schema validation coverage)

- [ ] **Step 1: Add the new DTO field**

```java
private String instruction;

@JsonProperty("model")
private String model;

@JsonProperty("skill_refs")
private List<String> skillRefs;
```

- [ ] **Step 2: Add the new schema property**

```json
"instruction": { "type": "string" },
"model": {
  "type": "string",
  "description": "LLM model identifier passed as {{MODEL}} placeholder in the agent launch command. Overrides the model set in the launch command template."
},
"routing_type": { "type": "string", "enum": ["static", "dynamic"] },
```

- [ ] **Step 3: Compile backend to catch DTO/schema-adjacent mistakes**

Run: `cd backend && ./gradlew compileJava`
Expected: `BUILD SUCCESSFUL`

- [ ] **Step 4: Run focused schema validation coverage**

Run: `cd backend && ./gradlew test --tests "ru.hgd.sdlc.benchmark.application.BenchmarkServiceTest"`
Expected: tests pass, including AI node schema validation paths.

- [ ] **Step 5: Commit**

```bash
git add backend/src/main/java/ru/hgd/sdlc/application/catalog/workflow/result/NodeModel.java backend/src/main/resources/schemas/node-ai.schema.json
git commit -m "feat(flow): add model field to ai nodes"
```

### Task 2: Wire `model` into runtime command materialization

**Files:**
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/port/out/CodingAgentPort.java:41-52`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/port/out/CodingAgentPort.java:170-179`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/port/out/CodingAgentPort.java:353-389`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/service/AiNodeExecutionService.java:130-140`
- Test: `backend/src/test/java/ru/hgd/sdlc/application/execution/service/AiNodeExecutionServiceTest.java`
- Test: `backend/src/test/java/ru/hgd/sdlc/runtime/application/CodingAgentPortRulesPolicyTest.java`

- [ ] **Step 1: Extend `MaterializationRequest` with `model`**

```java
public record MaterializationRequest(
    RunEntity run,
    FlowModel flowModel,
    NodeModel node,
    NodeExecutionEntity execution,
    List<Map<String, Object>> resolvedContext,
    Path projectRoot,
    Path nodeExecutionRoot,
    List<AgentPromptBuilder.WorkflowProgressEntry> workflowProgress,
    AgentSessionCommandMode sessionCommandMode,
    String sessionId,
    String model
) {}
```

- [ ] **Step 2: Pass `request.model()` into launch and init template resolution**

```java
String launchCommand = resolveLaunchCommand(
    promptPackage.prompt(),
    promptPath,
    projectRoot,
    request.sessionCommandMode(),
    request.sessionId(),
    request.model()
);
```

```java
private String resolveInitCommand(String prompt, Path promptPath, Path projectRoot, String model) {
    String template = settingsService.getRuntimeAgentInitCommand(codingAgent());
    return applyCommandTemplate(template, prompt, promptPath, projectRoot, model);
}
```

- [ ] **Step 3: Add `{{MODEL}}` substitution**

```java
private String applyCommandTemplate(String template, String prompt, Path promptPath, Path projectRoot, String model) {
    return template
        .replace("{{PROMPT_FILE}}", shellQuote(promptPath == null ? "" : promptPath.toString()))
        .replace("{{PROMPT}}", shellQuote(prompt))
        .replace("{{PROJECT_ROOT}}", shellQuote(projectRoot == null ? "" : projectRoot.toString()))
        .replace("{{MODEL}}", model == null ? "" : model);
}
```

- [ ] **Step 4: Forward `node.getModel()` from AI execution service**

```java
agentInvocationContext = strategy.materializeWorkspace(new CodingAgentPort.MaterializationRequest(
        run,
        flowModel,
        node,
        execution,
        resolvedContext,
        runWorkspacePaths.resolveProjectRoot(run),
        runWorkspacePaths.resolveNodeExecutionRoot(run, execution),
        workflowProgress,
        agentSessionSelection.commandMode(),
        agentSessionSelection.sessionId(),
        node.getModel()));
```

- [ ] **Step 5: Add a focused service test for request forwarding**

```java
ArgumentCaptor<CodingAgentPort.MaterializationRequest> captor =
        ArgumentCaptor.forClass(CodingAgentPort.MaterializationRequest.class);

Mockito.verify(codingAgentPort).materializeWorkspace(captor.capture());
Assertions.assertEquals("o4-mini", captor.getValue().model());
```

- [ ] **Step 6: Add a template substitution assertion in the port test**

```java
Mockito.when(settingsService.getRuntimeAgentLaunchCommand("qwen"))
        .thenReturn("qwen --model {{MODEL}} --approval-mode yolo {{PROMPT}}");
...
Assertions.assertTrue(String.join(" ", context.command()).contains("--model sonnet-4"));
```

- [ ] **Step 7: Run focused backend tests**

Run: `cd backend && ./gradlew test --tests "ru.hgd.sdlc.application.execution.service.AiNodeExecutionServiceTest" --tests "ru.hgd.sdlc.runtime.application.CodingAgentPortRulesPolicyTest"`
Expected: `BUILD SUCCESSFUL`

- [ ] **Step 8: Commit**

```bash
git add backend/src/main/java/ru/hgd/sdlc/application/execution/port/out/CodingAgentPort.java backend/src/main/java/ru/hgd/sdlc/application/execution/service/AiNodeExecutionService.java backend/src/test/java/ru/hgd/sdlc/application/execution/service/AiNodeExecutionServiceTest.java backend/src/test/java/ru/hgd/sdlc/runtime/application/CodingAgentPortRulesPolicyTest.java
git commit -m "feat(execution): pass ai node model into command templates"
```

### Task 3: Add AI node editor field in frontend

**Files:**
- Modify: `frontend/src/components/flow/NodeEditPanel.jsx:402-416`
- Test: `frontend/src/components/flow/NodeEditPanel.jsx` via build verification

- [ ] **Step 1: Insert the new field below `Instruction`**

```jsx
<div>
  <Text className="muted">Model (optional)</Text>
  <div className="field-control">
    <Input
      value={selectedNode.data.model || ''}
      disabled={isReadOnly}
      placeholder="e.g. claude-opus-4-8 - substituted as {{MODEL}} in launch command"
      onChange={(event) => updateSelectedNode({ model: event.target.value || null })}
    />
  </div>
</div>
```

- [ ] **Step 2: Keep serialization behavior null-safe**

```jsx
onChange={(event) => updateSelectedNode({ model: event.target.value || null })}
```

Expected: empty input clears the field to `null`, not `''`.

- [ ] **Step 3: Build frontend**

Run: `cd frontend && npm run build`
Expected: Vite build completes without JSX or lint-time transform errors.

- [ ] **Step 4: Commit**

```bash
git add frontend/src/components/flow/NodeEditPanel.jsx
git commit -m "feat(frontend): add ai node model field"
```

### Task 4: Update default launch templates everywhere

**Files:**
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/settings/AgentTemplateLoader.java:46-58`
- Modify: `frontend/src/pages/Settings.jsx:39-45`
- Modify: `backend/src/test/java/ru/hgd/sdlc/application/settings/AgentTemplateLoaderTest.java`
- Modify: `backend/src/test/java/ru/hgd/sdlc/application/settings/SettingsServiceTest.java`

- [ ] **Step 1: Update backend default launch templates**

```java
if ("claude".equals(normalized)) {
    return "claude --model {{MODEL}} --dangerously-skip-permissions --output-format stream-json --verbose -p {{PROMPT}}";
}
if ("codex".equals(normalized)) {
    return "CODEX_MODEL={{MODEL}} codex exec --yolo --json {{PROMPT}}";
}
return "qwen --model {{MODEL}} --approval-mode yolo --channel CI --output-format stream-json --include-partial-messages {{PROMPT}}";
```

- [ ] **Step 2: Update frontend default launch templates to match backend**

```jsx
if (n === 'claude') return 'claude --model {{MODEL}} --dangerously-skip-permissions --output-format stream-json --verbose -p {{PROMPT}}';
if (n === 'codex') return 'CODEX_MODEL={{MODEL}} codex exec --yolo --json {{PROMPT}}';
return 'qwen --model {{MODEL}} --approval-mode yolo --channel CI --output-format stream-json --include-partial-messages {{PROMPT}}';
```

- [ ] **Step 3: Update exact-string backend tests**

```java
Assertions.assertEquals(
        "claude --model {{MODEL}} --dangerously-skip-permissions --output-format stream-json --verbose -p {{PROMPT}}",
        loader.defaultAgentLaunchCommand("claude")
);
```

```java
Assertions.assertEquals(
        "qwen --model {{MODEL}} --approval-mode yolo --channel CI --output-format stream-json --include-partial-messages {{PROMPT}}",
        service.getRuntimeAgentLaunchCommand("qwen")
);
```

- [ ] **Step 4: Run default-template tests**

Run: `cd backend && ./gradlew test --tests "ru.hgd.sdlc.application.settings.AgentTemplateLoaderTest" --tests "ru.hgd.sdlc.application.settings.SettingsServiceTest"`
Expected: `BUILD SUCCESSFUL`

- [ ] **Step 5: Commit**

```bash
git add backend/src/main/java/ru/hgd/sdlc/application/settings/AgentTemplateLoader.java frontend/src/pages/Settings.jsx backend/src/test/java/ru/hgd/sdlc/application/settings/AgentTemplateLoaderTest.java backend/src/test/java/ru/hgd/sdlc/application/settings/SettingsServiceTest.java
git commit -m "feat(settings): add model placeholder to default agent commands"
```

### Task 5: Run final verification and capture the accepted limitation

**Files:**
- Modify: `docs/superpowers/plans/2026-06-22-ai-node-model-placeholder.md` only if verification reveals a needed correction
- Review: `backend/src/main/resources/runtime/agent-settings-json/codex.settings.json`
- Review: `frontend/src/pages/Settings.jsx`

- [ ] **Step 1: Run full backend test suite**

Run: `cd backend && ./gradlew test`
Expected: `BUILD SUCCESSFUL`

- [ ] **Step 2: Run final frontend build**

Run: `cd frontend && npm run build`
Expected: production assets generated successfully.

- [ ] **Step 3: Manually verify the behavior matrix**

Check:
- AI node with `model: claude-opus-4-8` and template `--model {{MODEL}}` yields a command containing `--model claude-opus-4-8`
- AI node without `model` and template containing `{{MODEL}}` yields an empty substitution
- AI node with `model` and template without `{{MODEL}}` ignores the value

- [ ] **Step 4: Capture the known limitation in the delivery notes**

```text
Known limitation: codex still has a default CODEX_MODEL in agent_settings_json, so an empty node model combined with CODEX_MODEL={{MODEL}} may override that value with an empty env assignment.
```

- [ ] **Step 5: Commit**

```bash
git add -A
git commit -m "test(ai): verify model placeholder flow end to end"
```

## Self-Review

- Spec coverage check: covered `NodeModel`, `CodingAgentPort`, `AiNodeExecutionService`, `node-ai.schema.json`, `NodeEditPanel.jsx`, and the user-requested default launch command updates in backend/frontend settings.
- Placeholder scan: no `TODO`, `TBD`, or “similar to previous task” references remain.
- Type consistency: field name is `model` in DTO, schema, UI payload, `MaterializationRequest`, and template replacement logic.

## Exit Criteria

- `model` is accepted in AI-node YAML and serialized in flow snapshots.
- `CodingAgentPort` replaces `{{MODEL}}` in launch commands.
- `AiNodeExecutionService` forwards `node.getModel()` into materialization.
- `NodeEditPanel` exposes editable `Model (optional)` for AI nodes.
- Backend and frontend default launch commands include `{{MODEL}}`.
- Tests and builds pass with the accepted `codex` limitation documented.
