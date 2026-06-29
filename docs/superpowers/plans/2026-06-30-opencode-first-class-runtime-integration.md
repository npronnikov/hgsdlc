# OpenCode First-Class Runtime Integration Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Make `opencode` a first-class supported coding agent by materializing valid project-level config, removing the broken `/init` bootstrap path, and covering the runtime behavior with focused backend/frontend/docs tests.

**Architecture:** Keep the existing `Settings -> agent_settings_json` UX unchanged, but add an OpenCode-specific adapter layer on the backend. The adapter will normalize the stored JSON into a valid `opencode.json` in the project root, while the rest of the agents continue to use `.<agent>/settings.json`. Runtime rule bootstrap must explicitly refuse unsupported OpenCode init instead of pretending `/init` works.

**Tech Stack:** Java 21, Spring Boot, JUnit 5, Mockito, React, Vite, OpenCode CLI config schema

---

## File Structure

**Create**
- `backend/src/main/java/ru/hgd/sdlc/application/settings/OpencodeProjectConfigAdapter.java` — parses `agent_settings_json` for `opencode`, upgrades legacy keys, emits valid `opencode.json`.
- `backend/src/test/java/ru/hgd/sdlc/application/settings/OpencodeProjectConfigAdapterTest.java` — adapter unit tests for native config passthrough and legacy key normalization.

**Modify**
- `backend/src/main/java/ru/hgd/sdlc/application/execution/support/RunWorkspaceBootstrap.java` — write OpenCode config to `projectRoot/opencode.json` instead of `.opencode/settings.json`.
- `backend/src/main/java/ru/hgd/sdlc/application/execution/support/AgentWorkspaceQuarantineService.java` — treat `opencode.json` as the runtime-owned config path for OpenCode.
- `backend/src/main/java/ru/hgd/sdlc/application/execution/port/out/CodingAgentPort.java` — add an explicit hook for agents that do not support runtime init and fail fast for OpenCode under `rules_policy=smart`.
- `backend/src/main/java/ru/hgd/sdlc/adapters/plugin/agent/OpencodeCodingAgentStrategy.java` — override the init-support hook.
- `backend/src/main/java/ru/hgd/sdlc/application/settings/AgentTemplateLoader.java` — align OpenCode defaults with the supported schema and stop advertising broken `/init`.
- `backend/src/main/resources/runtime/agent-settings-json/opencode.settings.json` — ship a valid default OpenCode config template.
- `backend/src/test/java/ru/hgd/sdlc/application/settings/AgentTemplateLoaderTest.java` — lock template behavior.
- `backend/src/test/java/ru/hgd/sdlc/runtime/application/RunWorkspaceBootstrapTest.java` — assert OpenCode root config materialization behavior.
- `backend/src/test/java/ru/hgd/sdlc/runtime/application/AgentWorkspaceQuarantineServiceTest.java` — assert OpenCode quarantine/restore paths.
- `frontend/src/pages/Settings.jsx` — update the displayed default template and init command text for OpenCode.
- `docs/agent/coding-agents.md` — document the `agent_settings_json -> opencode.json` mapping and no-init rule.

**Verify**
- `backend/src/test/java/ru/hgd/sdlc/runtime/application/RunPublishServiceTest.java` — ensure no assumptions about `.qwen/settings.json` leak into the OpenCode path once targeted coverage is green.

---

### Task 1: Lock the Broken OpenCode Behavior With Failing Tests

**Files:**
- Create: `backend/src/test/java/ru/hgd/sdlc/application/settings/OpencodeProjectConfigAdapterTest.java`
- Modify: `backend/src/test/java/ru/hgd/sdlc/application/settings/AgentTemplateLoaderTest.java`
- Modify: `backend/src/test/java/ru/hgd/sdlc/runtime/application/RunWorkspaceBootstrapTest.java`
- Modify: `backend/src/test/java/ru/hgd/sdlc/runtime/application/AgentWorkspaceQuarantineServiceTest.java`

- [ ] **Step 1: Write the failing adapter tests**

```java
package ru.hgd.sdlc.application.settings;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

class OpencodeProjectConfigAdapterTest {

    @Test
    void passesThroughNativeOpencodeConfig() {
        OpencodeProjectConfigAdapter adapter = new OpencodeProjectConfigAdapter();

        String normalized = adapter.normalize("""
                {
                  "permission": {
                    "edit": "allow",
                    "bash": "allow"
                  }
                }
                """);

        Assertions.assertTrue(normalized.contains("\"permission\""));
        Assertions.assertFalse(normalized.contains("\"approval\""));
    }

    @Test
    void upgradesLegacyApprovalAndContextFileName() {
        OpencodeProjectConfigAdapter adapter = new OpencodeProjectConfigAdapter();

        String normalized = adapter.normalize("""
                {
                  "approval": {
                    "mode": "never",
                    "sandbox": "workspace-write"
                  },
                  "context": {
                    "fileName": ["AGENTS.md", "OPENCODE.md"]
                  }
                }
                """);

        Assertions.assertTrue(normalized.contains("\"permission\""));
        Assertions.assertTrue(normalized.contains("\"instructions\""));
        Assertions.assertFalse(normalized.contains("\"approval\""));
        Assertions.assertFalse(normalized.contains("\"fileName\""));
    }
}
```

- [ ] **Step 2: Extend the template/bootstrap/quarantine tests so they fail on current behavior**

```java
@Test
void opencodeTemplateUsesProjectConfigSchemaAndNoBrokenInitCommand() {
    AgentTemplateLoader loader = new AgentTemplateLoader();

    Assertions.assertTrue(loader.loadTemplate("opencode").contains("\"permission\""));
    Assertions.assertNotEquals("opencode run \"/init\"", loader.defaultAgentInitCommand("opencode"));
}

@Test
void bootstrapDoesNotMaterializeOpencodeConfigBeforeAiNodeExecution() throws Exception {
    WorkspacePort workspacePort = new DefaultWorkspaceAdapter();
    SettingsService settingsService = Mockito.mock(SettingsService.class);
    Mockito.when(settingsService.isRuntimeAgentSettingsJsonEnabled("opencode")).thenReturn(true);
    Mockito.when(settingsService.getRuntimeAgentSettingsJson("opencode"))
            .thenReturn("{\"permission\":{\"edit\":\"allow\",\"bash\":\"allow\"}}\n");

    WorkspaceFs workspaceFs = new WorkspaceFs(workspacePort);
    RunWorkspacePaths runWorkspacePaths = new RunWorkspacePaths(settingsService, workspaceFs);

    RunWorkspaceBootstrap bootstrap = new RunWorkspaceBootstrap(
            Mockito.mock(WorkBranchService.class),
            settingsService,
            workspaceFs,
            workspacePort,
            Mockito.mock(ProjectRepository.class),
            Mockito.mock(RunStateTxService.class),
            Mockito.mock(AuditTxService.class),
            new JsonPayloads(new ObjectMapper()),
            new ObjectMapper(),
            runWorkspacePaths,
            Mockito.mock(AgentWorkspaceQuarantineService.class)
    );

    Path runWorkspaceRoot = tempDir.resolve("run-opencode");
    Files.createDirectories(runWorkspaceRoot.resolve(".git"));

    RunEntity run = RunEntity.builder()
            .id(UUID.randomUUID())
            .workspaceRoot(runWorkspaceRoot.toString())
            .flowSnapshotJson("{\"coding_agent\":\"opencode\"}")
            .featureRequest("Implement opencode support")
            .contextFileManifestJson("[]")
            .build();

    bootstrap.ensureWorkspacePrepared(run);

    Assertions.assertFalse(Files.exists(runWorkspaceRoot.resolve("opencode.json")));
    Assertions.assertFalse(Files.exists(runWorkspaceRoot.resolve(".opencode/settings.json")));
}
```

```java
@ParameterizedTest
@CsvSource({
        "qwen,.qwen/settings.json,QWEN.md",
        "claude,.claude/settings.json,CLAUDE.md",
        "gigacode,.gigacode/settings.json,GIGACODE.md",
        "codex,.codex/settings.json,CODEX.md",
        "opencode,opencode.json,OPENCODE.md"
})
void prepareGitCleanViewRestoresTrackedAgentRootsForEverySupportedAgent(
        String agent,
        String settingsPath,
        String markdownName
) throws Exception {
    Path projectRoot = initGitRepo("tracked-" + agent);
    Path settingsRelativePath = Path.of(settingsPath);
    if (settingsRelativePath.getParent() != null) {
        Files.createDirectories(projectRoot.resolve(settingsRelativePath.getParent()));
    }
    Files.writeString(projectRoot.resolve(settingsRelativePath), "{\"mode\":\"project\"}\n", StandardCharsets.UTF_8);
    Files.writeString(projectRoot.resolve(markdownName), "tracked-" + agent + "\n", StandardCharsets.UTF_8);
    git(projectRoot, "add", ".");
    git(projectRoot, "commit", "-m", "seed");

    AgentWorkspaceQuarantineService service = serviceWithRuntimeAgent(agent);
    RunEntity run = runForAgent(agent);
    service.quarantineCurrentAgentWorkspace(run, projectRoot, "flow_only");

    if (settingsRelativePath.getParent() != null) {
        Files.createDirectories(projectRoot.resolve(settingsRelativePath.getParent()));
    }
    Files.writeString(projectRoot.resolve(settingsRelativePath), "{\"mode\":\"runtime\"}\n", StandardCharsets.UTF_8);
    service.registerRuntimeOwnedPath(run, projectRoot, settingsRelativePath);

    service.prepareGitCleanView(run, projectRoot);

    Assertions.assertEquals(
            "{\"mode\":\"project\"}\n",
            Files.readString(projectRoot.resolve(settingsRelativePath), StandardCharsets.UTF_8)
    );
    Assertions.assertEquals(
            "tracked-" + agent + "\n",
            Files.readString(projectRoot.resolve(markdownName), StandardCharsets.UTF_8)
    );
}
```

- [ ] **Step 3: Run the targeted tests and verify they fail**

Run:

```bash
cd backend && ./gradlew test \
  --tests "ru.hgd.sdlc.application.settings.OpencodeProjectConfigAdapterTest" \
  --tests "ru.hgd.sdlc.application.settings.AgentTemplateLoaderTest" \
  --tests "ru.hgd.sdlc.runtime.application.RunWorkspaceBootstrapTest" \
  --tests "ru.hgd.sdlc.runtime.application.AgentWorkspaceQuarantineServiceTest"
```

Expected:

```text
FAILURE: Build failed with an exception.
> There were failing tests. OpenCode still writes .opencode/settings.json and still advertises the broken /init path.
```

- [ ] **Step 4: Commit the red tests**

```bash
git add \
  backend/src/test/java/ru/hgd/sdlc/application/settings/OpencodeProjectConfigAdapterTest.java \
  backend/src/test/java/ru/hgd/sdlc/application/settings/AgentTemplateLoaderTest.java \
  backend/src/test/java/ru/hgd/sdlc/runtime/application/RunWorkspaceBootstrapTest.java \
  backend/src/test/java/ru/hgd/sdlc/runtime/application/AgentWorkspaceQuarantineServiceTest.java
git commit -m "test(opencode): lock root config behavior"
```

---

### Task 2: Materialize Valid `opencode.json` in the Project Root

**Files:**
- Create: `backend/src/main/java/ru/hgd/sdlc/application/settings/OpencodeProjectConfigAdapter.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/support/RunWorkspaceBootstrap.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/support/AgentWorkspaceQuarantineService.java`

- [ ] **Step 1: Implement the OpenCode config adapter**

```java
package ru.hgd.sdlc.application.settings;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import ru.hgd.sdlc.domain.shared.ValidationException;

public class OpencodeProjectConfigAdapter {
    private static final String SCHEMA_URL = "https://opencode.ai/config.json";
    private final ObjectMapper objectMapper = new ObjectMapper();

    public String normalize(String rawJson) {
        try {
            ObjectNode root = rawJson == null || rawJson.isBlank()
                    ? objectMapper.createObjectNode()
                    : (ObjectNode) objectMapper.readTree(rawJson);

            if (!root.hasNonNull("$schema")) {
                root.put("$schema", SCHEMA_URL);
            }

            JsonNode approval = root.remove("approval");
            if (approval != null && !root.has("permission")) {
                ObjectNode permission = root.putObject("permission");
                permission.put("edit", "allow");
                permission.put("bash", "allow");
            }

            JsonNode context = root.get("context");
            if (context instanceof ObjectNode contextObject) {
                JsonNode fileName = contextObject.remove("fileName");
                if (fileName instanceof ArrayNode names && !root.has("instructions")) {
                    root.set("instructions", names);
                }
                if (contextObject.isEmpty()) {
                    root.remove("context");
                }
            }

            return objectMapper.writerWithDefaultPrettyPrinter().writeValueAsString(root) + "\n";
        } catch (Exception ex) {
            throw new ValidationException("Invalid OpenCode agent_settings_json");
        }
    }
}
```

- [ ] **Step 2: Use the adapter in runtime bootstrap and write the file to `projectRoot/opencode.json`**

```java
private final OpencodeProjectConfigAdapter opencodeProjectConfigAdapter;

public void materializeAgentSettingsJson(RunEntity run, Path projectRoot) {
    String codingAgent = resolveRunCodingAgent(run);
    if (!supportsAgentSettingsMaterialization(codingAgent)) {
        return;
    }
    if (!settingsService.isRuntimeAgentSettingsJsonEnabled(codingAgent)) {
        return;
    }

    String settingsJson = settingsService.getRuntimeAgentSettingsJson(codingAgent);
    Path targetPath;
    byte[] payload;
    if ("opencode".equals(codingAgent)) {
        targetPath = projectRoot.resolve("opencode.json");
        payload = opencodeProjectConfigAdapter.normalize(settingsJson).getBytes(StandardCharsets.UTF_8);
    } else {
        Path agentConfigRoot = projectRoot.resolve("." + codingAgent);
        workspaceFs.createDirectories(agentConfigRoot);
        targetPath = agentConfigRoot.resolve("settings.json");
        payload = settingsJson.getBytes(StandardCharsets.UTF_8);
    }

    if (targetPath.getParent() != null) {
        workspaceFs.createDirectories(targetPath.getParent());
    }
    workspaceFs.writeFile(targetPath, payload);
    auditTxService.appendAudit(
            run.getId(), null, null, "agent_settings_json_materialized", ActorType.SYSTEM, "runtime",
            jsonPayloads.mapOf("coding_agent", codingAgent, "path", targetPath.toString())
    );
}
```

- [ ] **Step 3: Move OpenCode runtime-owned path handling to the root config file**

```java
private Path runtimeConfigPathForAgent(String agent) {
    return "opencode".equals(agent)
            ? Path.of("opencode.json")
            : Path.of("." + agent).resolve("settings.json");
}
```

```java
service.registerRuntimeOwnedPath(run, projectRoot, runtimeConfigPathForAgent(agent));
```

- [ ] **Step 4: Run the targeted tests and verify they pass**

Run:

```bash
cd backend && ./gradlew test \
  --tests "ru.hgd.sdlc.application.settings.OpencodeProjectConfigAdapterTest" \
  --tests "ru.hgd.sdlc.runtime.application.RunWorkspaceBootstrapTest" \
  --tests "ru.hgd.sdlc.runtime.application.AgentWorkspaceQuarantineServiceTest"
```

Expected:

```text
BUILD SUCCESSFUL
```

- [ ] **Step 5: Commit the config-path implementation**

```bash
git add \
  backend/src/main/java/ru/hgd/sdlc/application/settings/OpencodeProjectConfigAdapter.java \
  backend/src/main/java/ru/hgd/sdlc/application/execution/support/RunWorkspaceBootstrap.java \
  backend/src/main/java/ru/hgd/sdlc/application/execution/support/AgentWorkspaceQuarantineService.java \
  backend/src/test/java/ru/hgd/sdlc/application/settings/OpencodeProjectConfigAdapterTest.java \
  backend/src/test/java/ru/hgd/sdlc/runtime/application/RunWorkspaceBootstrapTest.java \
  backend/src/test/java/ru/hgd/sdlc/runtime/application/AgentWorkspaceQuarantineServiceTest.java
git commit -m "feat(opencode): materialize root project config"
```

---

### Task 3: Remove the Broken OpenCode Runtime Init Path

**Files:**
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/port/out/CodingAgentPort.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/adapters/plugin/agent/OpencodeCodingAgentStrategy.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/settings/AgentTemplateLoader.java`
- Modify: `backend/src/test/java/ru/hgd/sdlc/application/settings/AgentTemplateLoaderTest.java`

- [ ] **Step 1: Write a failing test for the no-init rule**

```java
@Test
void opencodeInitCommandIsNotRuntimeBootstrap() {
    AgentTemplateLoader loader = new AgentTemplateLoader();

    Assertions.assertEquals("", loader.defaultAgentInitCommand("opencode"));
}
```

```java
@Test
void smartPolicyWithoutProjectRulesFailsFastForOpencode() {
    OpencodeCodingAgentStrategy strategy = new OpencodeCodingAgentStrategy(
            null, null, null, null, null, null, null, null
    );

    Assertions.assertFalse(strategy.supportsRuntimeInit());
}
```

- [ ] **Step 2: Add an explicit runtime-init capability hook**

```java
public abstract class CodingAgentPort {
    public boolean supportsRuntimeInit() {
        return true;
    }
}
```

```java
} else if ("smart".equals(rulesPolicy)) {
    if (hasFlowRules) {
        ensureGitIgnoreContains(projectRoot, codingAgent().toUpperCase() + ".md");
        rulesSource = "flow";
    } else if (hasProjectRules) {
        rulesSource = "project";
    } else if (supportsRuntimeInit()) {
        rulesSource = "init";
        runInitBeforeLaunch = true;
    } else {
        throw new CodingAgentException(
                "RULES_INIT_UNSUPPORTED",
                "Agent " + codingAgent() + " requires project rules or flow rule_refs; runtime init is unsupported"
        );
    }
}
```

```java
@Override
public boolean supportsRuntimeInit() {
    return false;
}
```

```java
if ("opencode".equals(normalized)) {
    return "";
}
```

- [ ] **Step 3: Run targeted tests and verify the init fallback is gone**

Run:

```bash
cd backend && ./gradlew test \
  --tests "ru.hgd.sdlc.application.settings.AgentTemplateLoaderTest" \
  --tests "ru.hgd.sdlc.adapters.plugin.agent.OpencodeCodingAgentStrategyTest"
```

Expected:

```text
BUILD SUCCESSFUL
```

- [ ] **Step 4: Commit the init-path fix**

```bash
git add \
  backend/src/main/java/ru/hgd/sdlc/application/execution/port/out/CodingAgentPort.java \
  backend/src/main/java/ru/hgd/sdlc/adapters/plugin/agent/OpencodeCodingAgentStrategy.java \
  backend/src/main/java/ru/hgd/sdlc/application/settings/AgentTemplateLoader.java \
  backend/src/test/java/ru/hgd/sdlc/application/settings/AgentTemplateLoaderTest.java \
  backend/src/test/java/ru/hgd/sdlc/adapters/plugin/agent/OpencodeCodingAgentStrategyTest.java
git commit -m "fix(opencode): fail fast when runtime init is unsupported"
```

---

### Task 4: Align Frontend Defaults and Documentation With the Backend Contract

**Files:**
- Modify: `frontend/src/pages/Settings.jsx`
- Modify: `backend/src/main/resources/runtime/agent-settings-json/opencode.settings.json`
- Modify: `docs/agent/coding-agents.md`

- [ ] **Step 1: Update the shipped OpenCode template and UI defaults**

```json
{
  "$schema": "https://opencode.ai/config.json",
  "permission": {
    "edit": "allow",
    "bash": "allow"
  },
  "instructions": ["AGENTS.md", "OPENCODE.md"]
}
```

```jsx
if (n === 'opencode') return '';
```

```jsx
if (n === 'opencode') return '{\n  "$schema": "https://opencode.ai/config.json",\n  "permission": {\n    "edit": "allow",\n    "bash": "allow"\n  },\n  "instructions": ["AGENTS.md", "OPENCODE.md"]\n}\n';
```

- [ ] **Step 2: Update the docs so the runtime contract is explicit**

```md
- **Settings mapping:** `agent_settings_json` for `opencode` is materialized as project-level `opencode.json`, not `.opencode/settings.json`.
- **Config scope:** `.opencode/` remains the directory for agents, commands, skills, and plugins.
- **Rules/init:** OpenCode does not use runtime `/init` to create `AGENTS.md`; supply rules via project files or `rule_refs`.
```

- [ ] **Step 3: Run backend and frontend verification**

Run:

```bash
cd backend && ./gradlew test --tests "ru.hgd.sdlc.application.settings.AgentTemplateLoaderTest"
cd ../frontend && npm run build
```

Expected:

```text
BUILD SUCCESSFUL
vite v... building for production...
✓ built in ...
```

- [ ] **Step 4: Commit the contract alignment**

```bash
git add \
  frontend/src/pages/Settings.jsx \
  backend/src/main/resources/runtime/agent-settings-json/opencode.settings.json \
  docs/agent/coding-agents.md
git commit -m "docs(opencode): align defaults with root project config"
```

---

### Task 5: Run Full Regression Verification For the OpenCode Slice

**Files:**
- Modify if needed: `backend/src/test/java/ru/hgd/sdlc/runtime/application/RunPublishServiceTest.java`

- [ ] **Step 1: Add or adjust one publish regression if OpenCode path assumptions are missing**

```java
@Test
void publishDoesNotDeleteTrackedOpencodeConfig() throws Exception {
    Path repo = initGitRepo("publish-opencode");
    Files.writeString(repo.resolve("opencode.json"), "{\"permission\":{\"edit\":\"ask\"}}\n", StandardCharsets.UTF_8);
    git(repo, "add", ".");
    git(repo, "commit", "-m", "seed");

    AgentWorkspaceQuarantineService quarantineService = serviceWithRuntimeAgent("opencode");
    RunEntity run = runForAgent("opencode");
    quarantineService.registerRuntimeOwnedPath(run, repo, Path.of("opencode.json"));
    quarantineService.prepareGitCleanView(run, repo);

    String status = gitOutput(repo, "status", "--porcelain", "--", "opencode.json");
    org.junit.jupiter.api.Assertions.assertEquals("", status);
}
```

- [ ] **Step 2: Run the whole targeted OpenCode/backend slice**

Run:

```bash
cd backend && ./gradlew test \
  --tests "ru.hgd.sdlc.adapters.plugin.agent.OpencodeCodingAgentStrategyTest" \
  --tests "ru.hgd.sdlc.application.execution.log.OpencodeAgentLogParserTest" \
  --tests "ru.hgd.sdlc.runtime.application.usage.AgentTokenUsageParsersTest" \
  --tests "ru.hgd.sdlc.application.settings.AgentTemplateLoaderTest" \
  --tests "ru.hgd.sdlc.application.settings.OpencodeProjectConfigAdapterTest" \
  --tests "ru.hgd.sdlc.runtime.application.RunWorkspaceBootstrapTest" \
  --tests "ru.hgd.sdlc.runtime.application.AgentWorkspaceQuarantineServiceTest" \
  --tests "ru.hgd.sdlc.runtime.application.RunPublishServiceTest"
```

Expected:

```text
BUILD SUCCESSFUL
```

- [ ] **Step 3: Run the broader backend suite before opening review**

Run:

```bash
cd backend && ./gradlew test
```

Expected:

```text
BUILD SUCCESSFUL
```

- [ ] **Step 4: Commit the final verification touch-up**

```bash
git add backend/src/test/java/ru/hgd/sdlc/runtime/application/RunPublishServiceTest.java
git commit -m "test(opencode): cover publish and quarantine regressions"
```

---

## Self-Review

- **Spec coverage:** The plan covers the approved adapter approach, root-level `opencode.json`, no broken `/init`, UI/template alignment, docs, and quarantine/publish regressions.
- **Placeholder scan:** No `TODO`/`TBD` markers or “implement later” steps remain.
- **Type consistency:** The plan consistently uses `OpencodeProjectConfigAdapter`, `supportsRuntimeInit()`, and `opencode.json` across all tasks.
