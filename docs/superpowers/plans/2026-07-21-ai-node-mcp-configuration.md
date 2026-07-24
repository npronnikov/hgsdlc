# AI-node MCP Configuration Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Implement global MCP server settings, per-AI-node `mcp_refs`, immutable run snapshots, and node-scoped agent MCP materialization for Claude, Qwen, GigaCode, and Codex.

**Architecture:** Add a focused MCP settings boundary under `application/settings/mcp`, persist global settings in a dedicated table, and snapshot resolved node bindings into `runs.mcp_snapshot_json` at launch. Runtime reads only the immutable snapshot and delegates provider-specific files/flags to `AgentMcpConfigRenderer` implementations coordinated by `McpWorkspaceMaterializer`.

**Tech Stack:** Java 21, Spring Boot, JPA, Liquibase SQL changelogs, Jackson JSON/YAML, JUnit 5, Mockito, React + Vite.

**Execution status (2026-07-21):** Implemented. Backend contract, global MCP CRUD, immutable run snapshots, node-scoped materialization for Claude/Qwen/GigaCode/Codex, runtime warnings, Flow Editor `mcp_refs`, Settings MCP Servers UI, and run warning display are covered by focused tests and frontend production build.

## Global Constraints

- Store configuration templates and environment-variable names only; never store expanded secret values.
- A node with no `mcp_refs` receives no user-configured MCP servers.
- Disabled, missing, unsupported, invalid, or env-missing refs produce structured warnings and do not block run creation.
- Existing flows without `mcp_refs` and existing runs without `mcp_snapshot_json` default to empty MCP.
- Global MCP setting writes require administrator permission.
- Runtime materializes exact node-scoped native config for `claude`, `qwen`, `gigacode`, and `codex`.
- Keep existing runtime agent settings supported, but prevent legacy MCP keys from leaking into node invocations.

---

## File Structure

- Create `backend/src/main/java/ru/hgd/sdlc/domain/settings/mcp/McpServerSettingEntity.java`: JPA entity for global MCP records.
- Create `backend/src/main/java/ru/hgd/sdlc/domain/settings/mcp/McpTransport.java`: `STDIO` and `HTTP` enum.
- Create `backend/src/main/java/ru/hgd/sdlc/adapters/persistence/settings/mcp/McpServerSettingsJpaRepository.java`: Spring Data repository.
- Create `backend/src/main/java/ru/hgd/sdlc/adapters/persistence/settings/mcp/McpServerSettingsRepositoryImpl.java`: adapter for application port.
- Create `backend/src/main/java/ru/hgd/sdlc/application/settings/mcp/*`: commands, DTO records, validator, normalizer, resolver, snapshot service, and use case service.
- Modify `backend/src/main/java/ru/hgd/sdlc/adapters/rest/settings/SettingsController.java`: add admin MCP CRUD endpoints.
- Modify `backend/src/main/java/ru/hgd/sdlc/domain/execution/RunEntity.java`: add `mcpSnapshotJson`.
- Modify `backend/src/main/java/ru/hgd/sdlc/application/execution/RunStateTxService.java`: persist snapshot and audit launch warnings.
- Modify `backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunLifecycleService.java`: build MCP snapshot after flow snapshot is known.
- Create `backend/src/main/java/ru/hgd/sdlc/application/execution/mcp/*`: snapshot model, warning model, materializer, renderer interface.
- Create `backend/src/main/java/ru/hgd/sdlc/adapters/plugin/agent/mcp/*`: Claude, Qwen, GigaCode, Codex renderers.
- Modify `backend/src/main/java/ru/hgd/sdlc/application/catalog/workflow/result/NodeModel.java`: add `mcpRefs`.
- Modify `backend/src/main/resources/schemas/node-ai.schema.json`: accept `mcp_refs`.
- Modify `backend/src/main/java/ru/hgd/sdlc/application/catalog/workflow/FlowValidator.java`: reject non-empty `mcp_refs` on non-AI nodes.
- Modify `backend/src/main/java/ru/hgd/sdlc/application/execution/ExecutionTraceBuilder.java` and `backend/src/main/java/ru/hgd/sdlc/application/execution/port/out/CodingAgentPort.java`: include `mcp_refs` in trace/audit payloads.
- Modify `backend/src/main/java/ru/hgd/sdlc/application/execution/support/RunWorkspaceBootstrap.java` or replace its agent-settings call site with `McpWorkspaceMaterializer` coordination.
- Create `backend/src/main/resources/db/changelog/085-mcp-settings.sql` and add it to `db.changelog-master.yaml`.
- Modify `frontend/src/utils/flowSerializer.js`, `frontend/src/hooks/useFlowEditor.js`, `frontend/src/utils/flowValidator.js`, `frontend/src/components/flow/NodeEditPanel.jsx`: preserve and edit `mcpRefs`.
- Modify `frontend/src/pages/Settings.jsx`: add `Global Settings -> MCP Servers` UI.
- Modify `frontend/src/pages/RunLaunch.jsx` and `frontend/src/components/run/RunDetailView.jsx`: render launch/run MCP warnings.

---

### Task 1: Flow Contract Round Trip

**Files:**
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/catalog/workflow/result/NodeModel.java`
- Modify: `backend/src/main/resources/schemas/node-ai.schema.json`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/catalog/workflow/FlowValidator.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/ExecutionTraceBuilder.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/port/out/CodingAgentPort.java`
- Test: `backend/src/test/java/ru/hgd/sdlc/catalog/FlowYamlParserTest.java`
- Test: `backend/src/test/java/ru/hgd/sdlc/flow/FlowValidatorTest.java`
- Test: `backend/src/test/java/ru/hgd/sdlc/application/execution/ExecutionTraceBuilderTest.java`

**Interfaces:**
- Produces: `NodeModel#getMcpRefs(): List<String>` and `NodeModel#setMcpRefs(List<String>)`.
- Consumes: existing Jackson snake_case mapping and flow schemas.

- [ ] **Step 1: Write failing parser/schema tests**

```java
@Test
void aiNodePreservesMcpRefs() {
    FlowModel model = parser.parse("""
            id: mcp-flow
            version: "1.0"
            canonical_name: mcp-flow
            title: MCP Flow
            start_node_id: implement
            coding_agent: codex
            nodes:
              - id: implement
                title: Implement
                type: ai
                routing_type: static
                execution_context: []
                mcp_refs:
                  - gitverse
                  - architecture-docs
            """);

    assertEquals(List.of("gitverse", "architecture-docs"), model.getNodes().getFirst().getMcpRefs());
}
```

Run: `cd backend && ./gradlew test --tests "ru.hgd.sdlc.catalog.FlowYamlParserTest.aiNodePreservesMcpRefs"`

Expected: FAIL because `NodeModel` has no `mcpRefs` property.

- [ ] **Step 2: Add backend contract field and schema**

Add this field beside `subagentRefs`:

```java
@JsonInclude(JsonInclude.Include.NON_EMPTY)
@JsonProperty("mcp_refs")
private List<String> mcpRefs;
```

Add this schema property:

```json
"mcp_refs": {
  "type": "array",
  "items": { "type": "string", "minLength": 1 }
}
```

- [ ] **Step 3: Verify parser/schema green**

Run: `cd backend && ./gradlew test --tests "ru.hgd.sdlc.catalog.FlowYamlParserTest.aiNodePreservesMcpRefs"`

Expected: PASS.

- [ ] **Step 4: Write failing validator and trace tests**

```java
@Test
void mcpRefsAllowedOnlyForAiNodes() {
    NodeModel command = NodeModel.builder()
            .id("command")
            .type("command")
            .executionContext(List.of())
            .mcpRefs(List.of("gitverse"))
            .build();

    FlowModel flow = FlowModel.builder()
            .startNodeId("command")
            .nodes(List.of(command))
            .build();

    List<String> errors = validator.validate(flow);

    assertTrue(errors.stream().anyMatch(err -> err.contains("mcp_refs only allowed for AI nodes: command")));
}
```

```java
@Test
void traceIncludesMcpRefs() {
    NodeModel node = NodeModel.builder().id("ai").type("ai").mcpRefs(List.of("gitverse")).build();

    Map<String, Object> payload = executionTraceBuilder.nodeStartedPayload(node);

    assertEquals(List.of("gitverse"), payload.get("mcp_refs"));
}
```

Run focused tests and expect FAIL until validator/trace include `mcp_refs`.

- [ ] **Step 5: Implement validator and trace payload changes**

Add non-AI validation next to `skill_refs` and `subagent_refs`:

```java
if (node.getMcpRefs() != null && !node.getMcpRefs().isEmpty() && !NodeKind.AI.equals(nodeKind)) {
    errors.add("mcp_refs only allowed for AI nodes: " + node.getId());
}
```

Add trace payload entry:

```java
payload.put("mcp_refs", node.getMcpRefs() == null ? List.of() : node.getMcpRefs());
```

- [ ] **Step 6: Run backend contract tests**

Run: `cd backend && ./gradlew test --tests "ru.hgd.sdlc.catalog.FlowYamlParserTest" --tests "ru.hgd.sdlc.flow.FlowValidatorTest" --tests "ru.hgd.sdlc.application.execution.ExecutionTraceBuilderTest"`

Expected: PASS.

---

### Task 2: Global MCP Settings Persistence and Validation

**Files:**
- Create: `backend/src/main/java/ru/hgd/sdlc/domain/settings/mcp/McpTransport.java`
- Create: `backend/src/main/java/ru/hgd/sdlc/domain/settings/mcp/McpServerSettingEntity.java`
- Create: `backend/src/main/java/ru/hgd/sdlc/adapters/persistence/settings/mcp/McpServerSettingsJpaRepository.java`
- Create: `backend/src/main/java/ru/hgd/sdlc/application/settings/mcp/McpServerSettingRecord.java`
- Create: `backend/src/main/java/ru/hgd/sdlc/application/settings/mcp/McpServerSettingsRepository.java`
- Create: `backend/src/main/java/ru/hgd/sdlc/application/settings/mcp/McpSettingsNormalizer.java`
- Create: `backend/src/main/java/ru/hgd/sdlc/application/settings/mcp/McpSettingsValidator.java`
- Create: `backend/src/main/java/ru/hgd/sdlc/application/settings/mcp/McpRequiredEnvExtractor.java`
- Create: `backend/src/main/resources/db/changelog/085-mcp-settings.sql`
- Modify: `backend/src/main/resources/db/changelog/db.changelog-master.yaml`
- Test: `backend/src/test/java/ru/hgd/sdlc/application/settings/mcp/McpSettingsValidatorTest.java`
- Test: `backend/src/test/java/ru/hgd/sdlc/application/settings/mcp/McpRequiredEnvExtractorTest.java`

**Interfaces:**
- Produces: `McpSettingsValidator#validate(String canonicalName, McpTransport transport, JsonNode config)`.
- Produces: `McpRequiredEnvExtractor#extract(McpTransport transport, JsonNode config): List<String>`.

- [ ] **Step 1: Write failing validation tests**

```java
@Test
void stdioConfigDerivesRequiredEnvVarsWithoutValues() {
    JsonNode config = objectMapper.readTree("""
            {
              "command": "npx",
              "args": ["-y", "@modelcontextprotocol/server-github"],
              "cwd": "${PROJECT_ROOT}",
              "env_vars": ["GITHUB_TOKEN"],
              "env": { "LOG_LEVEL": "info" }
            }
            """);

    assertEquals(List.of("GITHUB_TOKEN"), extractor.extract(McpTransport.STDIO, config));
}
```

```java
@Test
void rejectsUnknownTopLevelFields() {
    JsonNode config = objectMapper.readTree("""
            { "command": "npx", "unexpected": true }
            """);

    ValidationException ex = assertThrows(
            ValidationException.class,
            () -> validator.validate("github", McpTransport.STDIO, config)
    );

    assertTrue(ex.getMessage().contains("unexpected"));
}
```

Run: `cd backend && ./gradlew test --tests "ru.hgd.sdlc.application.settings.mcp.*"`

Expected: FAIL because classes do not exist.

- [ ] **Step 2: Add enum, entity, repository, and migration**

Create enum:

```java
public enum McpTransport {
    STDIO,
    HTTP
}
```

Create SQL migration:

```sql
CREATE TABLE mcp_server_settings (
    id UUID PRIMARY KEY,
    canonical_name VARCHAR(255) NOT NULL,
    description TEXT,
    enabled BOOLEAN NOT NULL DEFAULT TRUE,
    transport VARCHAR(16) NOT NULL,
    config_json TEXT NOT NULL,
    required_env_json TEXT NOT NULL,
    created_by VARCHAR(255),
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    updated_by VARCHAR(255),
    updated_at TIMESTAMP WITH TIME ZONE NOT NULL,
    resource_version BIGINT NOT NULL DEFAULT 0
);

CREATE UNIQUE INDEX ux_mcp_server_settings_canonical_name
    ON mcp_server_settings (lower(canonical_name));
```

- [ ] **Step 3: Implement normalizer and validator**

Use canonical name regex:

```java
private static final Pattern CANONICAL_NAME = Pattern.compile("[a-z0-9][a-z0-9._-]*");
```

Accept STDIO keys: `command`, `args`, `cwd`, `env_vars`, `env`.

Accept HTTP keys: `url`, `bearer_token_env_var`, `static_headers`, `env_headers`.

Reject `${...}` placeholders except exact `${PROJECT_ROOT}` in STDIO `cwd`, and reject `..` path segments after replacing `${PROJECT_ROOT}` with `/project`.

- [ ] **Step 4: Implement required env extraction**

STDIO: union of `env_vars`.

HTTP: `bearer_token_env_var` plus values of `env_headers`.

Return de-duplicated names in first occurrence order.

- [ ] **Step 5: Run validation tests**

Run: `cd backend && ./gradlew test --tests "ru.hgd.sdlc.application.settings.mcp.*"`

Expected: PASS.

---

### Task 3: Admin MCP Settings API

**Files:**
- Create: `backend/src/main/java/ru/hgd/sdlc/application/settings/mcp/McpSettingsService.java`
- Create: `backend/src/main/java/ru/hgd/sdlc/application/settings/mcp/CreateMcpServerSettingCommand.java`
- Create: `backend/src/main/java/ru/hgd/sdlc/application/settings/mcp/UpdateMcpServerSettingCommand.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/adapters/rest/settings/SettingsController.java`
- Test: `backend/src/test/java/ru/hgd/sdlc/application/settings/mcp/McpSettingsServiceTest.java`
- Test: `backend/src/test/java/ru/hgd/sdlc/adapters/rest/settings/McpSettingsControllerTest.java`

**Interfaces:**
- Produces: `McpSettingsService#list()`, `#create(command, user)`, `#update(id, command, user)`, `#delete(id, user)`, `#setEnabled(id, enabled, user)`.
- Consumes: `AuthorizationService` admin check pattern used by existing settings endpoints.

- [ ] **Step 1: Write failing service tests**

```java
@Test
void createNormalizesNameAndStoresRequiredEnvJson() {
    McpServerSettingRecord created = service.create(new CreateMcpServerSettingCommand(
            "GitHub",
            "GitHub tools",
            true,
            McpTransport.STDIO,
            objectMapper.readTree("{\"command\":\"npx\",\"env_vars\":[\"GITHUB_TOKEN\"]}")
    ), adminUser);

    assertEquals("github", created.canonicalName());
    assertEquals(List.of("GITHUB_TOKEN"), created.requiredEnv());
}
```

Run focused service test and expect FAIL.

- [ ] **Step 2: Implement service commands and persistence adapter**

Use optimistic locking through `@Version` on `McpServerSettingEntity.resourceVersion`.

Normalize names before writes and convert `config_json` / `required_env_json` through Jackson.

- [ ] **Step 3: Write failing REST tests**

```java
@Test
void teamMemberCannotCreateMcpSetting() throws Exception {
    mockMvc.perform(post("/api/settings/mcp-servers")
            .contentType(MediaType.APPLICATION_JSON)
            .content("""
                    {
                      "canonical_name": "github",
                      "transport": "STDIO",
                      "enabled": true,
                      "config": { "command": "npx" }
                    }
                    """))
            .andExpect(status().isForbidden());
}
```

- [ ] **Step 4: Add REST records and endpoints**

Endpoints:

```text
GET    /api/settings/mcp-servers
POST   /api/settings/mcp-servers
PUT    /api/settings/mcp-servers/{id}
PATCH  /api/settings/mcp-servers/{id}/enabled
DELETE /api/settings/mcp-servers/{id}
```

Response includes `id`, `canonical_name`, `description`, `enabled`, `transport`, `config`, `required_env`, timestamps, and `resource_version`.

- [ ] **Step 5: Run settings tests**

Run: `cd backend && ./gradlew test --tests "ru.hgd.sdlc.application.settings.mcp.*" --tests "ru.hgd.sdlc.adapters.rest.settings.*"`

Expected: PASS.

---

### Task 4: Run MCP Snapshot Resolution

**Files:**
- Modify: `backend/src/main/java/ru/hgd/sdlc/domain/execution/RunEntity.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/RunStateTxService.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunLifecycleService.java`
- Create: `backend/src/main/java/ru/hgd/sdlc/application/execution/mcp/McpRunSnapshot.java`
- Create: `backend/src/main/java/ru/hgd/sdlc/application/execution/mcp/McpRunWarning.java`
- Create: `backend/src/main/java/ru/hgd/sdlc/application/execution/mcp/McpRunSnapshotService.java`
- Create: `backend/src/main/java/ru/hgd/sdlc/application/execution/mcp/McpSettingsResolver.java`
- Test: `backend/src/test/java/ru/hgd/sdlc/application/execution/mcp/McpRunSnapshotServiceTest.java`
- Test: `backend/src/test/java/ru/hgd/sdlc/application/execution/service/RunLifecycleServiceMcpTest.java`

**Interfaces:**
- Produces: `McpRunSnapshotService#createSnapshot(FlowModel flowModel, String codingAgent, Map<String, String> launchEnvironment): McpRunSnapshot`.
- Produces: `RunEntity#getMcpSnapshotJson()`.

- [ ] **Step 1: Write failing resolver tests**

```java
@Test
void duplicateRefsDeduplicateInFirstOccurrenceOrder() {
    NodeModel node = NodeModel.builder().id("ai").type("ai").mcpRefs(List.of("github", "github", "docs")).build();
    FlowModel flow = FlowModel.builder().codingAgent("codex").nodes(List.of(node)).build();

    McpRunSnapshot snapshot = service.createSnapshot(flow, "codex", Map.of("GITHUB_TOKEN", "set"));

    assertEquals(List.of("github", "docs"), snapshot.nodeBindings().get("ai").resolvedRefs());
}
```

```java
@Test
void missingRequiredEnvWarnsAndOmitsRef() {
    McpRunSnapshot snapshot = service.createSnapshot(flowWithGithubRef(), "codex", Map.of());

    assertEquals(List.of(), snapshot.nodeBindings().get("ai").resolvedRefs());
    assertEquals("MCP_REQUIRED_ENV_MISSING", snapshot.warnings().getFirst().code());
}
```

Run focused tests and expect FAIL.

- [ ] **Step 2: Implement snapshot model**

Use versioned secret-free JSON shape:

```json
{
  "schema_version": 1,
  "created_at": "2026-07-21T00:00:00Z",
  "settings": {
    "github": {
      "transport": "STDIO",
      "config": { "command": "npx", "env_vars": ["GITHUB_TOKEN"] },
      "required_env": ["GITHUB_TOKEN"]
    }
  },
  "node_bindings": {
    "ai": {
      "requested_refs": ["github"],
      "resolved_refs": ["github"],
      "skipped_refs": []
    }
  },
  "warnings": []
}
```

- [ ] **Step 3: Add run column and creation wiring**

Add `mcp_snapshot_json TEXT` in migration `085-mcp-settings.sql` or a follow-up `086-run-mcp-snapshot.sql` if Task 2 already landed.

Extend `RunStateTxService#createRun(...)` overloads with `String mcpSnapshotJson`, set entity field, and include warning summary audit events.

In `RunLifecycleService#createRun`, parse the resolved flow snapshot, call `McpRunSnapshotService`, and pass serialized JSON into `RunStateTxService`.

- [ ] **Step 4: Add warning audit events and launch response surface**

For every warning, append an audit event:

```java
appendAuditInternal(runId, null, warning.nodeId(), "mcp_ref_warning", ActorType.SYSTEM, "runtime", payload);
```

Keep run status `CREATED`.

- [ ] **Step 5: Run snapshot tests**

Run: `cd backend && ./gradlew test --tests "ru.hgd.sdlc.application.execution.mcp.*" --tests "ru.hgd.sdlc.application.execution.service.RunLifecycleServiceMcpTest"`

Expected: PASS.

---

### Task 5: Agent MCP Renderers and Materializer

**Files:**
- Create: `backend/src/main/java/ru/hgd/sdlc/application/execution/mcp/AgentMcpConfigRenderer.java`
- Create: `backend/src/main/java/ru/hgd/sdlc/application/execution/mcp/RenderedMcpConfig.java`
- Create: `backend/src/main/java/ru/hgd/sdlc/application/execution/mcp/McpWorkspaceMaterializer.java`
- Create: `backend/src/main/java/ru/hgd/sdlc/adapters/plugin/agent/mcp/ClaudeMcpConfigRenderer.java`
- Create: `backend/src/main/java/ru/hgd/sdlc/adapters/plugin/agent/mcp/QwenMcpConfigRenderer.java`
- Create: `backend/src/main/java/ru/hgd/sdlc/adapters/plugin/agent/mcp/GigacodeMcpConfigRenderer.java`
- Create: `backend/src/main/java/ru/hgd/sdlc/adapters/plugin/agent/mcp/CodexMcpConfigRenderer.java`
- Test: `backend/src/test/java/ru/hgd/sdlc/adapters/plugin/agent/mcp/*Test.java`

**Interfaces:**
- Produces: `AgentMcpConfigRenderer#supportsAgent(String codingAgent)`.
- Produces: `AgentMcpConfigRenderer#render(RenderRequest request): RenderedMcpConfig`.
- Produces: `RenderedMcpConfig` with `filesToWrite`, `additionalCliArgs`, and safe audit metadata.

- [ ] **Step 1: Write failing renderer contract tests**

```java
@Test
void codexTomlContainsOnlySelectedServersAndIgnoreUserConfigFlag() {
    RenderedMcpConfig rendered = renderer.render(requestFor("codex", List.of("github")));

    assertTrue(rendered.filesToWrite().get(Path.of(".codex/config.toml")).contains("[mcp_servers.github]"));
    assertFalse(rendered.filesToWrite().get(Path.of(".codex/config.toml")).contains("docs"));
    assertTrue(rendered.additionalCliArgs().contains("--ignore-user-config"));
}
```

```java
@Test
void claudeEmptyConfigStillUsesStrictMode() {
    RenderedMcpConfig rendered = renderer.render(requestFor("claude", List.of()));

    assertEquals("{\"mcpServers\":{}}", compactJson(rendered.filesToWrite().values().iterator().next()));
    assertTrue(rendered.additionalCliArgs().contains("--strict-mcp-config"));
}
```

Run: `cd backend && ./gradlew test --tests "ru.hgd.sdlc.adapters.plugin.agent.mcp.*"`

Expected: FAIL because renderers do not exist.

- [ ] **Step 2: Implement renderer mapping**

Canonical STDIO maps to JSON:

```json
{
  "command": "npx",
  "args": ["-y", "@modelcontextprotocol/server-github"],
  "cwd": "${PROJECT_ROOT}",
  "env": { "GITHUB_TOKEN": "${GITHUB_TOKEN}", "LOG_LEVEL": "info" }
}
```

Canonical HTTP maps to streamable HTTP fields supported by each renderer. If an agent renderer cannot represent HTTP, return unsupported during launch resolution so `MCP_TRANSPORT_UNSUPPORTED` is recorded.

- [ ] **Step 3: Implement exact per-agent output**

Claude:

```text
<node-runtime-dir>/mcp.json
--mcp-config <path> --strict-mcp-config
```

Qwen:

```text
.qwen/settings.json with mcpServers and mcp.allowed
```

GigaCode:

```text
.gigacode/settings.json with mcpServers and exact allowlist
```

Codex:

```text
.codex/config.toml with [mcp_servers.<name>] tables
--ignore-user-config
```

- [ ] **Step 4: Implement materializer**

`McpWorkspaceMaterializer` reads `run.getMcpSnapshotJson()`, selects current `node.getId()`, calls the matching renderer, writes files under the project root, and returns additional CLI args for the agent invocation path.

Existing runs with blank `mcpSnapshotJson` produce an empty rendered config.

- [ ] **Step 5: Run renderer tests**

Run: `cd backend && ./gradlew test --tests "ru.hgd.sdlc.adapters.plugin.agent.mcp.*"`

Expected: PASS.

---

### Task 6: Runtime Integration and Isolation

**Files:**
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/service/AiNodeExecutionService.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/support/RunWorkspaceBootstrap.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/port/out/CodingAgentPort.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/adapters/plugin/agent/acp/AcpProcessManager.java`
- Test: `backend/src/test/java/ru/hgd/sdlc/application/execution/service/AiNodeExecutionServiceTest.java`
- Test: `backend/src/test/java/ru/hgd/sdlc/runtime/application/RunWorkspaceBootstrapTest.java`
- Test: `backend/src/test/java/ru/hgd/sdlc/runtime/McpRuntimeIsolationTest.java`

**Interfaces:**
- Consumes: `McpWorkspaceMaterializer#materialize(run, flowModel, node, projectRoot)`.
- Produces: agent invocation contains renderer `additionalCliArgs` where the current execution path supports per-node CLI args.

- [ ] **Step 1: Write failing integration test**

```java
@Test
void twoAiNodesReceiveOnlyTheirResolvedMcpServers() {
    RunEntity run = runWithMcpSnapshot("""
            {
              "schema_version": 1,
              "settings": {
                "github": { "transport": "STDIO", "config": { "command": "github" }, "required_env": [] },
                "docs": { "transport": "STDIO", "config": { "command": "docs" }, "required_env": [] }
              },
              "node_bindings": {
                "a": { "requested_refs": ["github"], "resolved_refs": ["github"], "skipped_refs": [] },
                "b": { "requested_refs": ["docs"], "resolved_refs": ["docs"], "skipped_refs": [] }
              },
              "warnings": []
            }
            """);

    executeNode(run, "a");

    assertMaterializedConfigContains("github");
    assertMaterializedConfigDoesNotContain("docs");
}
```

Run focused test and expect FAIL.

- [ ] **Step 2: Wire materializer before agent invocation**

Call materializer after existing quarantine and before `strategy.materializeWorkspace(...)`.

Pass renderer CLI args into the same command-construction path used by ACP/native agent invocation. If current ACP session APIs do not allow per-node args, store the rendered config path in workspace and extend the ACP launch command only for agent process start.

- [ ] **Step 3: Strip legacy MCP keys from runtime agent settings**

When merging Qwen/GigaCode settings, remove any existing `mcpServers`, `mcp.allowed`, or equivalent MCP keys from the configured template before writing the node-scoped MCP values.

For Codex, use `.codex/config.toml`; keep existing `.codex/settings.json` behavior separate.

- [ ] **Step 4: Ensure cleanup is in `finally`**

Extend current quarantine/restore lifecycle so runtime-owned MCP config files are removed and repository-owned `.codex`, `.qwen`, `.gigacode`, and `.mcp.json` content is restored after success or failure.

- [ ] **Step 5: Run runtime tests**

Run: `cd backend && ./gradlew test --tests "ru.hgd.sdlc.application.execution.service.AiNodeExecutionServiceTest" --tests "ru.hgd.sdlc.runtime.application.RunWorkspaceBootstrapTest" --tests "ru.hgd.sdlc.runtime.McpRuntimeIsolationTest"`

Expected: PASS.

---

### Task 7: Frontend Flow Editor and Settings UI

**Files:**
- Modify: `frontend/src/utils/flowSerializer.js`
- Modify: `frontend/src/hooks/useFlowEditor.js`
- Modify: `frontend/src/utils/flowValidator.js`
- Modify: `frontend/src/components/flow/NodeEditPanel.jsx`
- Modify: `frontend/src/pages/Settings.jsx`
- Test: `frontend/src/hooks/useFlowEditor.test.jsx`
- Test: `frontend/src/utils/flowSerializer.edges.test.mjs`
- Test: `frontend/src/components/flow/NodeEditPanel.test.jsx`
- Test: `frontend/src/pages/Settings.mcp.test.jsx`

**Interfaces:**
- Produces: node data property `mcpRefs: string[]`.
- Consumes: `/api/settings/mcp-servers`.

- [ ] **Step 1: Write failing serializer tests**

```js
it('preserves mcp refs from yaml-shaped nodes', () => {
  const nodes = deserializeFlowNodes([{ id: 'ai', type: 'ai', execution_context: [], mcp_refs: ['github'] }]);

  expect(nodes[0].data.mcpRefs).toEqual(['github']);
});
```

```js
it('writes mcp_refs after subagent_refs for ai nodes', () => {
  const yaml = buildFlowYaml({ nodes: [aiNode({ mcpRefs: ['github'] })] });

  expect(yaml).toContain('    mcp_refs:\n      - github');
});
```

Run focused frontend tests and expect FAIL.

- [ ] **Step 2: Add flow serializer/writer support**

Mirror existing `skillRefs` / `subagentRefs` logic:

```js
mcpRefs: node.mcp_refs || node.mcpRefs || [],
```

Writer:

```js
if (data.mcpRefs && data.mcpRefs.length > 0) {
  lines.push('    mcp_refs:');
  data.mcpRefs.forEach((ref) => lines.push(`      - ${ref}`));
}
```

- [ ] **Step 3: Add frontend validation**

Reject non-AI refs:

```js
if (data.mcpRefs && data.mcpRefs.length > 0 && kind !== 'ai') {
  errors.push(`mcp_refs are allowed only for AI nodes: ${node.id}`);
}
```

Do not reject unknown names in the editor; keep unknown refs visible.

- [ ] **Step 4: Add node panel tag selector**

Add a multi-value tag selector populated from MCP setting canonical names. Keep manually-entered unknown refs as selected tags.

- [ ] **Step 5: Add Settings MCP Servers section**

Add list, create, edit, enable/disable, and delete controls using compact operational UI consistent with existing `Settings.jsx`.

Admin users can mutate; read-only users can view disabled state and config summary but not write.

- [ ] **Step 6: Run frontend tests**

Run: `cd frontend && npm run build`

Expected: PASS.

---

### Task 8: Launch and Run Console Warnings

**Files:**
- Modify: `backend/src/main/java/ru/hgd/sdlc/adapters/rest/runtime/RuntimeController.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/adapters/rest/runtime/RuntimeRestMapper.java`
- Modify: `frontend/src/pages/RunLaunch.jsx`
- Modify: `frontend/src/components/run/RunDetailView.jsx`
- Modify: `frontend/src/components/run/NodeDetailPanel.jsx`
- Test: `backend/src/test/java/ru/hgd/sdlc/runtime/RuntimeApiContractTest.java`
- Test: `frontend/src/pages/RunLaunch.test.jsx`
- Test: `frontend/src/components/run/RunDetailView.test.jsx`

**Interfaces:**
- Produces: launch response field `warnings: McpRunWarning[]`.
- Produces: run response field `mcp_warnings` or includes warnings from `mcp_snapshot_json`.

- [ ] **Step 1: Write failing API contract test**

```java
@Test
void createRunResponseIncludesMcpWarnings() throws Exception {
    mockMvc.perform(post("/api/runs")
            .contentType(MediaType.APPLICATION_JSON)
            .content(validRunCreateJsonWithMissingMcpRef()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.warnings[0].code").value("MCP_REF_NOT_FOUND"))
            .andExpect(jsonPath("$.warnings[0].node_id").value("implement"));
}
```

- [ ] **Step 2: Add mapper response fields**

`RunCreateResponse` includes `warnings`.

`RunResponse` includes parsed MCP warning data so Run Console can display after reload.

- [ ] **Step 3: Write failing frontend warning tests**

```jsx
expect(screen.getByText(/MCP_REF_NOT_FOUND/)).toBeInTheDocument();
expect(screen.queryByText(/failed/i)).not.toBeInTheDocument();
```

- [ ] **Step 4: Render non-blocking warning summaries**

Run Launch: show a non-blocking warning block after create success.

Run Console: group warnings by `node_id`, show `code`, `mcp_ref`, and safe `message`.

- [ ] **Step 5: Run warning tests**

Run: `cd backend && ./gradlew test --tests "ru.hgd.sdlc.runtime.RuntimeApiContractTest"`

Run: `cd frontend && npm run build`

Expected: PASS.

---

### Task 9: Full Verification and Documentation Update

**Files:**
- Modify: `docs/onboarding/developer-onboarding.md`
- Modify: `docs/superpowers/specs/2026-07-20-ai-node-mcp-configuration-design.md` only if implementation discovers a design correction and the user approves that edit.

**Interfaces:**
- Consumes all previous task deliverables.

- [ ] **Step 1: Run backend suite**

Run: `cd backend && ./gradlew test`

Expected: PASS.

- [ ] **Step 2: Run frontend build**

Run: `cd frontend && npm run build`

Expected: PASS.

- [ ] **Step 3: Manually inspect generated configs in a runtime integration fixture**

Verify:

```text
Claude config has only selected mcpServers.
Qwen settings has exact mcp.allowed.
GigaCode settings has exact allowlist.
Codex .codex/config.toml has only selected [mcp_servers.<name>] tables.
No rendered config contains expanded secret values.
```

- [ ] **Step 4: Update documentation**

Add a short onboarding section explaining:

```text
Global MCP settings define reusable connections.
AI nodes opt in with mcp_refs.
Runs snapshot resolved settings at launch.
Warnings do not block run creation.
Runtime materializes exact node-scoped MCP configs.
```

- [ ] **Step 5: Commit**

Use focused Conventional Commits during execution, for example:

```bash
git add backend/src/main/java backend/src/test/java backend/src/main/resources
git commit -m "feat(mcp): add global settings and run snapshots"
git add frontend/src
git commit -m "ui(mcp): add mcp refs and settings controls"
git add docs
git commit -m "docs(mcp): document node-scoped mcp settings"
```

---

## Self-Review

- Spec coverage: covered global CRUD, `mcp_refs`, run snapshot, structured warnings, provider renderers, runtime isolation, UI, tests, and docs.
- Compatibility: existing flows and runs are explicitly handled as empty MCP.
- Security: plan stores env variable names and placeholders only; expanded values are not persisted, logged, or rendered into audit payloads.
- Scope: this is a large feature with independent backend contract, settings, snapshot, renderer, runtime, and UI tasks; each task is independently reviewable and testable.
- Known implementation risk: ACP/native invocation may need a small command-building extension to accept renderer CLI args; Task 6 isolates that decision.
