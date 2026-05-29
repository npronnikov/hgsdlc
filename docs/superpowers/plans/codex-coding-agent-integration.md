# Codex Coding Agent Integration Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Complete `codex` integration so it is selectable in all catalog/runtime UI entry points and fully supported by runtime strategy, quarantine/restore, and template endpoints.

**Architecture:** Keep existing strategy-based runtime architecture (`CodingAgentPort` + provider-specific strategy) and close missing integration points around it. Implement fixes in thin vertical slices: API/template resources, runtime agent normalization and settings materialization, then frontend selectors and messaging. Validate each slice with focused tests before moving to the next.

**Tech Stack:** Java 21, Spring Boot, JUnit 5, Mockito, React + Vite + Ant Design.

---

### Task 1: Add Missing Codex Rule/Skill Template Resources

**Files:**
- Create: `backend/src/main/resources/rule-templates/codex.md`
- Create: `backend/src/main/resources/skill-templates/codex.md`
- Modify: `backend/src/test/java/ru/hgd/sdlc/catalog/RuleTemplateControllerTest.java`
- Modify: `backend/src/test/java/ru/hgd/sdlc/catalog/SkillTemplateControllerTest.java`
- Test: `backend/src/test/java/ru/hgd/sdlc/catalog/RuleTemplateControllerTest.java`
- Test: `backend/src/test/java/ru/hgd/sdlc/catalog/SkillTemplateControllerTest.java`

- [ ] **Step 1: Write failing API tests for codex templates**

```java
@Test
void getTemplateForCodexProviderReturnsContent() throws Exception {
    String token = loginAsTestUser();

    mockMvc.perform(get("/api/rule-templates/codex")
                    .header("Authorization", "Bearer " + token))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.provider").value("codex"))
            .andExpect(jsonPath("$.data.template").isString())
            .andExpect(jsonPath("$.data.frontmatterSummary").isArray());
}
```

```java
@Test
void getTemplateForCodexProviderReturnsContent() throws Exception {
    String token = loginAsTestUser();

    mockMvc.perform(get("/api/skill-templates/codex")
                    .header("Authorization", "Bearer " + token))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.provider").value("codex"))
            .andExpect(jsonPath("$.data.template").isString())
            .andExpect(jsonPath("$.data.frontmatterSummary").isArray());
}
```

- [ ] **Step 2: Run tests to verify failure**

Run: `cd backend && ./gradlew test --tests "ru.hgd.sdlc.catalog.RuleTemplateControllerTest" --tests "ru.hgd.sdlc.catalog.SkillTemplateControllerTest"`
Expected: FAIL with 404/NotFound for missing `codex.md` resources.

- [ ] **Step 3: Add minimal codex template files**

```md
---
name: codex-rule-name
description: Rule intent and scope.
---

# Rule

Place codex-specific rule body here.
```

```md
---
name: codex-skill-name
description: What this skill does and when to use it.
---

# Skill

Place codex-specific skill instructions here.
```

- [ ] **Step 4: Run tests to verify pass**

Run: `cd backend && ./gradlew test --tests "ru.hgd.sdlc.catalog.RuleTemplateControllerTest" --tests "ru.hgd.sdlc.catalog.SkillTemplateControllerTest"`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add backend/src/main/resources/rule-templates/codex.md \
        backend/src/main/resources/skill-templates/codex.md \
        backend/src/test/java/ru/hgd/sdlc/catalog/RuleTemplateControllerTest.java \
        backend/src/test/java/ru/hgd/sdlc/catalog/SkillTemplateControllerTest.java
git commit -m "feat(catalog): add codex rule and skill templates"
```

### Task 2: Fix Runtime Quarantine/Restore Agent Normalization for Codex

**Files:**
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/support/AgentWorkspaceQuarantineService.java`
- Modify: `backend/src/test/java/ru/hgd/sdlc/runtime/application/AgentWorkspaceQuarantineServiceTest.java`
- Test: `backend/src/test/java/ru/hgd/sdlc/runtime/application/AgentWorkspaceQuarantineServiceTest.java`

- [ ] **Step 1: Add failing codex quarantine test**

```java
@Test
void quarantineForCodexTouchesOnlyCodexPaths() throws Exception {
    Path projectRoot = tempDir.resolve("project-codex");
    Files.createDirectories(projectRoot);
    createAgentFiles(projectRoot, "qwen", "QWEN.md");
    createAgentFiles(projectRoot, "codex", "CODEX.md");
    Files.writeString(projectRoot.resolve("AGENTS.md"), "codex shared", StandardCharsets.UTF_8);

    AgentWorkspaceQuarantineService service = serviceWithRuntimeAgent("codex");
    service.quarantineCurrentAgentWorkspace(runForAgent("codex"), projectRoot);

    Assertions.assertFalse(Files.exists(projectRoot.resolve(".codex")));
    Assertions.assertFalse(Files.exists(projectRoot.resolve("CODEX.md")));
    Assertions.assertFalse(Files.exists(projectRoot.resolve("AGENTS.md")));
    Assertions.assertTrue(Files.exists(projectRoot.resolve(".qwen")));
    Assertions.assertTrue(Files.exists(projectRoot.resolve("QWEN.md")));
}
```

- [ ] **Step 2: Run test to verify failure**

Run: `cd backend && ./gradlew test --tests "ru.hgd.sdlc.runtime.application.AgentWorkspaceQuarantineServiceTest.quarantineForCodexTouchesOnlyCodexPaths"`
Expected: FAIL because service currently normalizes only `qwen/claude/gigacode`.

- [ ] **Step 3: Implement codex in normalizeAgent switch**

```java
private String normalizeAgent(String rawValue) {
    String normalized = TextUtil.normalize(rawValue);
    if (normalized.isBlank()) {
        return null;
    }
    return switch (normalized) {
        case "qwen", "claude", "gigacode", "codex" -> normalized;
        default -> null;
    };
}
```

- [ ] **Step 4: Run quarantine test suite**

Run: `cd backend && ./gradlew test --tests "ru.hgd.sdlc.runtime.application.AgentWorkspaceQuarantineServiceTest"`
Expected: PASS, including new codex test and existing qwen/claude/gigacode cases.

- [ ] **Step 5: Commit**

```bash
git add backend/src/main/java/ru/hgd/sdlc/application/execution/support/AgentWorkspaceQuarantineService.java \
        backend/src/test/java/ru/hgd/sdlc/runtime/application/AgentWorkspaceQuarantineServiceTest.java
git commit -m "fix(runtime): support codex agent in quarantine normalization"
```

### Task 3: Enable Codex `settings.json` Materialization in Workspace Bootstrap

**Files:**
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/support/RunWorkspaceBootstrap.java`
- Create: `backend/src/test/java/ru/hgd/sdlc/runtime/application/RunWorkspaceBootstrapTest.java`
- Test: `backend/src/test/java/ru/hgd/sdlc/runtime/application/RunWorkspaceBootstrapTest.java`

- [ ] **Step 1: Write failing test for codex settings materialization**

```java
@Test
void materializesCodexSettingsJsonWhenEnabled() {
    // Arrange: run with flow_snapshot_json coding_agent=codex and workspace root containing .git
    // settingsService.isRuntimeAgentSettingsJsonEnabled("codex") -> true
    // settingsService.getRuntimeAgentSettingsJson("codex") -> "{\"env\":{}}"

    // Act: runWorkspaceBootstrap.ensureWorkspacePrepared(run)

    // Assert: workspace contains .codex/settings.json with configured content
}
```

- [ ] **Step 2: Run test to verify failure**

Run: `cd backend && ./gradlew test --tests "ru.hgd.sdlc.runtime.application.RunWorkspaceBootstrapTest.materializesCodexSettingsJsonWhenEnabled"`
Expected: FAIL because guard excludes `codex`.

- [ ] **Step 3: Add codex to materialization guard**

```java
if (!"qwen".equals(codingAgent)
        && !"claude".equals(codingAgent)
        && !"gigacode".equals(codingAgent)
        && !"codex".equals(codingAgent)) {
    return;
}
```

- [ ] **Step 4: Run new and related tests**

Run: `cd backend && ./gradlew test --tests "ru.hgd.sdlc.runtime.application.RunWorkspaceBootstrapTest" --tests "ru.hgd.sdlc.runtime.application.RunLifecycleServiceTest"`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add backend/src/main/java/ru/hgd/sdlc/application/execution/support/RunWorkspaceBootstrap.java \
        backend/src/test/java/ru/hgd/sdlc/runtime/application/RunWorkspaceBootstrapTest.java
git commit -m "fix(runtime): materialize codex settings json in workspace"
```

### Task 4: Expose Codex in All Frontend Coding-Agent Selectors

**Files:**
- Modify: `frontend/src/components/flow/FlowMetaPanel.jsx`
- Modify: `frontend/src/pages/RuleEditor.jsx`
- Modify: `frontend/src/pages/SkillEditor.jsx`
- Modify: `frontend/src/pages/Benchmark.jsx`
- Test: `frontend` build (`npm run build`)

- [ ] **Step 1: Add failing UI expectation checks (manual + static grep)**

```bash
rg -n "codingAgentOptions|CODING_AGENT_OPTIONS|Select coding agent" frontend/src/components/flow/FlowMetaPanel.jsx frontend/src/pages/RuleEditor.jsx frontend/src/pages/SkillEditor.jsx frontend/src/pages/Benchmark.jsx
```

Expected: `codex` missing in one or more selector option arrays.

- [ ] **Step 2: Run lightweight validation before edit**

Run: `cd frontend && npm run build`
Expected: PASS (baseline).

- [ ] **Step 3: Add `codex` option in all four selector arrays**

```jsx
{ value: 'codex', label: 'codex' },
```

Insert into:
- `FlowMetaPanel` coding agent `Select` options
- `RuleEditor` `codingAgentOptions`
- `SkillEditor` `codingAgentOptions`
- `Benchmark` `CODING_AGENT_OPTIONS`

- [ ] **Step 4: Rebuild frontend**

Run: `cd frontend && npm run build`
Expected: PASS with no lint/compile errors.

- [ ] **Step 5: Commit**

```bash
git add frontend/src/components/flow/FlowMetaPanel.jsx \
        frontend/src/pages/RuleEditor.jsx \
        frontend/src/pages/SkillEditor.jsx \
        frontend/src/pages/Benchmark.jsx
git commit -m "feat(frontend): expose codex in all coding agent selectors"
```

### Task 5: Align Runtime Settings UI Hint Text with Codex Support

**Files:**
- Modify: `frontend/src/pages/Settings.jsx`
- Test: `frontend` build (`npm run build`)

- [ ] **Step 1: Add failing acceptance check for hint text**

```bash
rg -n "Written to \\.qwen/settings.json or \\.claude/settings.json" frontend/src/pages/Settings.jsx
```

Expected: old hint text found and does not mention `.codex/settings.json`.

- [ ] **Step 2: Run build before edit**

Run: `cd frontend && npm run build`
Expected: PASS.

- [ ] **Step 3: Update hint text to include codex path**

```jsx
<div style={{ fontSize: 11.5, color: 'var(--text-muted)', marginTop: 2 }}>
  Written to .qwen/settings.json, .claude/settings.json, .gigacode/settings.json or .codex/settings.json inside the run workspace
</div>
```

- [ ] **Step 4: Rebuild frontend**

Run: `cd frontend && npm run build`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add frontend/src/pages/Settings.jsx
git commit -m "fix(settings-ui): clarify codex settings.json workspace path"
```

### Task 6: End-to-End Regression Verification

**Files:**
- Test-only task (no source changes expected)

- [ ] **Step 1: Run focused backend tests for codex touchpoints**

Run:

```bash
cd backend && ./gradlew test \
  --tests "ru.hgd.sdlc.catalog.RuleTemplateControllerTest" \
  --tests "ru.hgd.sdlc.catalog.SkillTemplateControllerTest" \
  --tests "ru.hgd.sdlc.runtime.application.AgentWorkspaceQuarantineServiceTest" \
  --tests "ru.hgd.sdlc.runtime.application.RunWorkspaceBootstrapTest"
```

Expected: PASS.

- [ ] **Step 2: Run full backend suite**

Run: `cd backend && ./gradlew test`
Expected: PASS.

- [ ] **Step 3: Build frontend once more on final branch state**

Run: `cd frontend && npm run build`
Expected: PASS.

- [ ] **Step 4: Sanity check codex coverage with static queries**

Run:

```bash
rg -n "codex" frontend/src/components/flow/FlowMetaPanel.jsx frontend/src/pages/RuleEditor.jsx frontend/src/pages/SkillEditor.jsx frontend/src/pages/Benchmark.jsx frontend/src/pages/Settings.jsx
rg -n "case \"codex\"|\"codex\"" backend/src/main/java/ru/hgd/sdlc/application/execution/support/AgentWorkspaceQuarantineService.java backend/src/main/java/ru/hgd/sdlc/application/execution/support/RunWorkspaceBootstrap.java
```

Expected: codex present in all targeted files.

- [ ] **Step 5: Commit verification evidence (if any doc/log update is required)**

```bash
# If no files changed in this task, skip commit.
# If team practice requires evidence file updates, commit them with:
git add <evidence-files>
git commit -m "test: verify codex integration coverage across runtime and UI"
```

## Self-Review

1. **Spec coverage:**
- Agent selection availability (skills/rules/flows/settings/etc): covered by Task 4 + Task 5.
- Strategy/ports completeness: validated and fixed through Task 2 + Task 3, while preserving existing `CodexCodingAgentStrategy` bean wiring.
- Template availability/correctness: covered by Task 1.
- Regression proof: covered by Task 6.

2. **Placeholder scan:**
- No `TBD/TODO/later` placeholders.
- Every task has explicit commands and expected outcomes.
- Code-change steps include concrete snippets.

3. **Type consistency:**
- Uses existing class names and APIs: `AgentWorkspaceQuarantineService`, `RunWorkspaceBootstrap`, `RuleTemplateControllerTest`, `SkillTemplateControllerTest`.
- `codex` string key matches current conventions in codebase.

## Execution Handoff

Plan complete and saved to `docs/superpowers/plans/2026-05-29-codex-coding-agent-integration.md`. Two execution options:

1. Subagent-Driven (recommended) - I dispatch a fresh subagent per task, review between tasks, fast iteration

2. Inline Execution - Execute tasks in this session using executing-plans, batch execution with checkpoints

Which approach?
