# Project Rules Materialization Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Remove legacy flow/rules-catalog materialization and replace it with project-owned rules materialized during workspace bootstrap, with a dedicated `/projects/:projectId/rules` editor route that keeps the current two-pane editor/preview UX.

**Architecture:** Runtime behavior moves from AI-node materialization to checkout-time bootstrap. Legacy rules catalog, `rule_refs`, benchmark/publication rule branches, and `rules_policy` are removed. Project rules become part of the `Project` aggregate and are edited through a dedicated frontend route that reuses the existing Monaco + markdown preview interaction pattern instead of a modal.

**Tech Stack:** Spring Boot, JPA, Liquibase, JUnit 5, Mockito, React, Vite, React Router, Ant Design, Monaco Editor, React Markdown.

---

## File Structure

- Modify: `backend/src/main/java/ru/hgd/sdlc/domain/project/Project.java`
- Create: `backend/src/main/java/ru/hgd/sdlc/domain/project/ProjectRulesMaterializationPolicy.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/support/RunWorkspaceBootstrap.java`
- Create: `backend/src/main/java/ru/hgd/sdlc/application/execution/support/AgentRulesFile.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/support/AgentWorkspaceQuarantineService.java`
- Delete: `backend/src/main/java/ru/hgd/sdlc/application/execution/support/RuntimeRulesGitExclude.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/port/out/CodingAgentPort.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/service/AiNodeExecutionService.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/settings/SettingsService.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/settings/SystemSettingStore.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/settings/RuntimeSettingsAssembler.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/settings/SettingsNormalizer.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/settings/AgentTemplateLoader.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/settings/command/UpdateRuntimeSettingsCommand.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/adapters/rest/settings/SettingsController.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/adapters/rest/settings/SettingsRestMapper.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/project/command/CreateProjectCommand.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/project/command/UpdateProjectCommand.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/project/result/ProjectResult.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/adapters/rest/project/ProjectCreateRequest.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/adapters/rest/project/ProjectUpdateRequest.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/adapters/rest/project/ProjectResponse.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/adapters/rest/project/ProjectRestMapper.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/project/ProjectService.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/authz/AuthorizationService.java`
- Create: `backend/src/main/java/ru/hgd/sdlc/adapters/rest/project/ProjectRulesUpdateRequest.java`
- Modify/Delete: `backend/src/main/java/ru/hgd/sdlc/application/catalog/rule/**`
- Modify/Delete: `backend/src/main/java/ru/hgd/sdlc/adapters/rest/catalog/rule/**`
- Modify/Delete: `backend/src/main/java/ru/hgd/sdlc/adapters/persistence/catalog/rule/**`
- Modify: `backend/src/main/java/ru/hgd/sdlc/domain/catalog/workflow/FlowVersion.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/catalog/workflow/FlowService.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/settings/CatalogUpsertService.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/publication/**`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/benchmark/BenchmarkService.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/domain/benchmark/ArtifactType.java`
- Modify: `backend/src/main/resources/db/changelog/db.changelog-master.yaml`
- Create: `backend/src/main/resources/db/changelog/070-project-rules.sql`
- Create: `backend/src/main/resources/db/changelog/071-drop-rules-catalog.sql`
- Create: `backend/src/main/resources/db/changelog/072-flows-drop-rule-refs.sql`
- Create: `backend/src/main/resources/db/changelog/073-drop-rules-policy-settings.sql`
- Delete: `docs/aidlc/rules/**`
- Modify: `docs/aidlc/flows/**/FLOW.yaml`
- Modify: `frontend/src/App.jsx`
- Modify: `frontend/src/components/AppShell.jsx`
- Modify: `frontend/src/pages/Projects.jsx`
- Create: `frontend/src/pages/ProjectRules.jsx`
- Delete: `frontend/src/pages/Rules.jsx`
- Delete: `frontend/src/pages/RuleEditor.jsx`
- Modify: `frontend/src/components/flow/FlowMetaPanel.jsx`
- Modify: `frontend/src/hooks/useFlowEditor.js`
- Modify: `frontend/src/utils/flowValidator.js`
- Modify: `frontend/src/pages/Settings.jsx`
- Modify: `frontend/src/pages/Benchmark.jsx`
- Modify: `frontend/src/pages/BenchmarkLab.jsx`
- Modify: `frontend/src/utils/benchmarkLabFormat.js`
- Modify: `frontend/src/styles.css`
- Modify: `backend/src/test/java/ru/hgd/sdlc/runtime/application/RunWorkspaceBootstrapTest.java`
- Modify: `backend/src/test/java/ru/hgd/sdlc/runtime/application/AgentWorkspaceQuarantineServiceTest.java`
- Modify: `backend/src/test/java/ru/hgd/sdlc/application/settings/SettingsServiceTest.java`
- Modify: `backend/src/test/java/ru/hgd/sdlc/application/execution/service/AiNodeExecutionServiceTest.java`
- Modify: `backend/src/test/java/ru/hgd/sdlc/runtime/RuntimeApiContractTest.java`
- Modify: `backend/src/test/java/ru/hgd/sdlc/catalog/FlowYamlParserTest.java`
- Modify: `backend/src/test/java/ru/hgd/sdlc/catalog/FlowServiceTest.java`
- Modify: `backend/src/test/java/ru/hgd/sdlc/catalog/FlowControllerTest.java`
- Modify: `backend/src/test/java/ru/hgd/sdlc/catalog/DirectPublishPersistenceTest.java`
- Modify: `backend/src/test/java/ru/hgd/sdlc/application/publication/PublicationServiceTest.java`
- Modify: `backend/src/test/java/ru/hgd/sdlc/catalog/PublicationServiceTest.java`
- Modify: `backend/src/test/java/ru/hgd/sdlc/benchmark/application/BenchmarkServiceTest.java`
- Modify: `backend/src/test/java/ru/hgd/sdlc/application/project/ProjectServiceTest.java`
- Modify: `backend/src/test/java/ru/hgd/sdlc/adapters/rest/project/ProjectControllerTest.java`
- Create: `frontend/src/pages/ProjectRules.test.jsx`
- Modify: `frontend/src/App.productOwnerCatalogAccess.test.jsx`

## Role Model

- `ADMIN`: can open `/projects/:projectId/rules` and save project rules
- `FLOW_CONFIGURATOR`: can open `/projects/:projectId/rules` and save project rules
- `TEAM_MEMBER`: can open `/projects/:projectId/rules` and save project rules for projects in their own team
- `PRODUCT_OWNER`: must not see the `Rules` action in the project card menu, must not open `/projects/:projectId/rules`, and must not save project rules through the API

Implementation consequence:

- do not reuse generic `PATCH /api/projects/{projectId}` for rules editing
- add a dedicated project-rules backend endpoint, for example `PATCH /api/projects/{projectId}/rules`
- add a dedicated authorization method in `AuthorizationService`, for example `requireProjectRulesEdit(...)`, that denies `PRODUCT_OWNER` and allows `TEAM_MEMBER`
- frontend route guard and menu visibility must align with that backend contract

### Task 1: Runtime Contract Red Phase

**Files:**
- Modify: `backend/src/test/java/ru/hgd/sdlc/runtime/application/AgentWorkspaceQuarantineServiceTest.java`
- Modify: `backend/src/test/java/ru/hgd/sdlc/runtime/application/RunWorkspaceBootstrapTest.java`
- Modify: `backend/src/test/java/ru/hgd/sdlc/application/settings/SettingsServiceTest.java`
- Modify: `backend/src/test/java/ru/hgd/sdlc/application/execution/service/AiNodeExecutionServiceTest.java`

- [ ] **Step 1: Write the failing quarantine test that proves markdown rules are no longer quarantined**

```java
@Test
void quarantineForQwenLeavesProjectRulesMarkdownInPlace() throws Exception {
    Path projectRoot = tempDir.resolve("project-qwen");
    Files.createDirectories(projectRoot);
    Files.createDirectories(projectRoot.resolve(".qwen"));
    Files.writeString(projectRoot.resolve(".qwen/settings.json"), "{\"theme\":\"dark\"}\n", StandardCharsets.UTF_8);
    Files.writeString(projectRoot.resolve("QWEN.md"), "project rules\n", StandardCharsets.UTF_8);
    Files.writeString(projectRoot.resolve("AGENT.md"), "shared rules\n", StandardCharsets.UTF_8);

    AgentWorkspaceQuarantineService service = serviceWithRuntimeAgent("qwen");
    service.quarantineCurrentAgentWorkspace(runForAgent("qwen"), projectRoot);

    Assertions.assertFalse(Files.exists(projectRoot.resolve(".qwen")));
    Assertions.assertTrue(Files.exists(projectRoot.resolve("QWEN.md")));
    Assertions.assertTrue(Files.exists(projectRoot.resolve("AGENT.md")));
}
```

- [ ] **Step 2: Write the failing bootstrap test for project-defined materialization**

```java
@Test
void bootstrapMaterializesProjectDefinedRulesIntoAgentsFile() throws Exception {
    Project project = Project.builder()
            .id(run.getProjectId())
            .name("demo")
            .repoUrl("https://example.com/repo.git")
            .defaultBranch("main")
            .status(ProjectStatus.ACTIVE)
            .rulesMarkdown("# Project rules\n")
            .rulesMaterializationPolicy(ProjectRulesMaterializationPolicy.PROJECT_DEFINED)
            .createdAt(Instant.parse("2026-06-25T12:00:00Z"))
            .updatedAt(Instant.parse("2026-06-25T12:00:00Z"))
            .build();

    bootstrap.ensureWorkspacePrepared(run);

    Assertions.assertEquals("# Project rules\n", Files.readString(runWorkspaceRoot.resolve("QWEN.md")));
    Assertions.assertFalse(Files.exists(runWorkspaceRoot.resolve(".qwen/settings.json")));
}
```

- [ ] **Step 3: Write the failing settings/runtime tests that assert `rules_policy` disappeared**

```java
@Test
void runtimeSettingsJsonOmitsRulesPolicy() throws Exception {
    String json = objectMapper.writeValueAsString(service.getRuntimeSettings());
    Assertions.assertFalse(json.contains("rules_policy"));
}
```

```java
Mockito.verify(settingsService, Mockito.never()).getRuntimeAgentRulesPolicy(Mockito.anyString());
Mockito.verify(agentWorkspaceQuarantineService).quarantineCurrentAgentWorkspace(Mockito.eq(run), Mockito.any(Path.class));
```

- [ ] **Step 4: Run the focused backend tests to verify they fail for the intended reason**

Run:

```bash
cd /Users/nick/IdeaProjects/human-guided-development/backend && ./gradlew test --tests "ru.hgd.sdlc.runtime.application.AgentWorkspaceQuarantineServiceTest" --tests "ru.hgd.sdlc.runtime.application.RunWorkspaceBootstrapTest" --tests "ru.hgd.sdlc.application.settings.SettingsServiceTest" --tests "ru.hgd.sdlc.application.execution.service.AiNodeExecutionServiceTest"
```

Expected:

```text
FAILURE: quarantine test still sees QWEN.md removed
FAILURE: bootstrap test cannot find project rules fields / QWEN.md not written
FAILURE: settings test still sees rules_policy
FAILURE: materialization request still carries rulesPolicy
```

### Task 2: Runtime Cleanup Green Phase and Commit 1

**Files:**
- Create: `backend/src/main/java/ru/hgd/sdlc/domain/project/ProjectRulesMaterializationPolicy.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/domain/project/Project.java`
- Create: `backend/src/main/java/ru/hgd/sdlc/application/execution/support/AgentRulesFile.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/support/RunWorkspaceBootstrap.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/support/AgentWorkspaceQuarantineService.java`
- Delete: `backend/src/main/java/ru/hgd/sdlc/application/execution/support/RuntimeRulesGitExclude.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/port/out/CodingAgentPort.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/service/AiNodeExecutionService.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/settings/SettingsService.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/settings/SystemSettingStore.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/settings/RuntimeSettingsAssembler.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/settings/SettingsNormalizer.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/settings/AgentTemplateLoader.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/settings/command/UpdateRuntimeSettingsCommand.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/adapters/rest/settings/SettingsController.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/adapters/rest/settings/SettingsRestMapper.java`

- [ ] **Step 1: Add the minimal project policy model and shared rules-file resolver**

```java
public enum ProjectRulesMaterializationPolicy {
    PROJECT_DEFINED,
    REPO_DEFINED;

    public static ProjectRulesMaterializationPolicy from(String value) {
        if (value == null || value.isBlank()) {
            return REPO_DEFINED;
        }
        return valueOf(value.trim().toUpperCase(Locale.ROOT));
    }
}
```

```java
public final class AgentRulesFile {
    public static String forAgent(String codingAgent) {
        return switch (TextUtil.normalize(codingAgent)) {
            case "claude" -> "CLAUDE.md";
            case "qwen" -> "QWEN.md";
            case "gigacode" -> "GIGACODE.md";
            case "codex" -> "AGENTS.md";
            default -> throw new ValidationException("Unsupported coding_agent: " + codingAgent);
        };
    }
}
```

- [ ] **Step 2: Implement bootstrap materialization and simplify quarantine/runtime plumbing**

```java
private void materializeProjectRules(RunEntity run, Path projectRoot) {
    Project project = resolveProject(run.getProjectId());
    if (project.getRulesMaterializationPolicy() != ProjectRulesMaterializationPolicy.PROJECT_DEFINED) {
        return;
    }
    String markdown = TextUtil.trimToNull(project.getRulesMarkdown());
    if (markdown == null) {
        return;
    }
    String codingAgent = resolveRunCodingAgent(run);
    Path rulesPath = projectRoot.resolve(AgentRulesFile.forAgent(codingAgent));
    workspaceFs.writeFile(rulesPath, markdown.getBytes(StandardCharsets.UTF_8));
    auditTxService.appendAudit(run.getId(), null, null, "project_rules_materialized", ActorType.SYSTEM, "runtime",
            jsonPayloads.mapOf("coding_agent", codingAgent, "path", rulesPath.toString(), "policy", "PROJECT_DEFINED"));
}
```

```java
for (PathSpec pathSpec : resolveAgentPaths(agent)) {
    changed |= quarantineOriginalIfNeeded(manifest, projectRoot, agent, pathSpec.relativePath(), tracked, moves);
}
```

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

- [ ] **Step 3: Run the same focused tests until they pass**

Run:

```bash
cd /Users/nick/IdeaProjects/human-guided-development/backend && ./gradlew test --tests "ru.hgd.sdlc.runtime.application.AgentWorkspaceQuarantineServiceTest" --tests "ru.hgd.sdlc.runtime.application.RunWorkspaceBootstrapTest" --tests "ru.hgd.sdlc.application.settings.SettingsServiceTest" --tests "ru.hgd.sdlc.application.execution.service.AiNodeExecutionServiceTest"
```

Expected:

```text
BUILD SUCCESSFUL
```

- [ ] **Step 4: Refactor runtime code to remove dead rule-path audit/state fields and keep names consistent**

```java
return new AgentInvocationContext(
        projectRoot,
        command,
        promptPath,
        skillsRoot,
        stdoutPath,
        stderrPath,
        promptPackage
);
```

```java
auditTxService.appendAudit(
        run.getId(),
        request.execution().getId(),
        null,
        "skills_materialized",
        ActorType.SYSTEM,
        "runtime",
        Map.of("skills_root", skillsRoot.toString(), "skill_refs", node.getSkillRefs() == null ? List.of() : node.getSkillRefs())
);
```

- [ ] **Step 5: Commit runtime slice**

```bash
git add backend/src/main/java/ru/hgd/sdlc/domain/project/Project.java backend/src/main/java/ru/hgd/sdlc/domain/project/ProjectRulesMaterializationPolicy.java backend/src/main/java/ru/hgd/sdlc/application/execution/support/AgentRulesFile.java backend/src/main/java/ru/hgd/sdlc/application/execution/support/RunWorkspaceBootstrap.java backend/src/main/java/ru/hgd/sdlc/application/execution/support/AgentWorkspaceQuarantineService.java backend/src/main/java/ru/hgd/sdlc/application/execution/port/out/CodingAgentPort.java backend/src/main/java/ru/hgd/sdlc/application/execution/service/AiNodeExecutionService.java backend/src/main/java/ru/hgd/sdlc/application/settings backend/src/test/java/ru/hgd/sdlc/runtime/application/AgentWorkspaceQuarantineServiceTest.java backend/src/test/java/ru/hgd/sdlc/runtime/application/RunWorkspaceBootstrapTest.java backend/src/test/java/ru/hgd/sdlc/application/settings/SettingsServiceTest.java backend/src/test/java/ru/hgd/sdlc/application/execution/service/AiNodeExecutionServiceTest.java
git commit -m "refactor(runtime): remove flow rules materialization and rules policy"
```

### Task 3: Catalog Cleanup Red-Green and Commit 2

**Files:**
- Modify/Delete: `backend/src/main/java/ru/hgd/sdlc/application/catalog/rule/**`
- Modify/Delete: `backend/src/main/java/ru/hgd/sdlc/adapters/rest/catalog/rule/**`
- Modify/Delete: `backend/src/main/java/ru/hgd/sdlc/adapters/persistence/catalog/rule/**`
- Modify: `backend/src/main/java/ru/hgd/sdlc/domain/catalog/workflow/FlowVersion.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/catalog/workflow/FlowService.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/settings/CatalogUpsertService.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/publication/**`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/benchmark/BenchmarkService.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/domain/benchmark/ArtifactType.java`
- Modify: `backend/src/test/java/ru/hgd/sdlc/catalog/FlowYamlParserTest.java`
- Modify: `backend/src/test/java/ru/hgd/sdlc/catalog/FlowServiceTest.java`
- Modify: `backend/src/test/java/ru/hgd/sdlc/catalog/FlowControllerTest.java`
- Modify: `backend/src/test/java/ru/hgd/sdlc/catalog/DirectPublishPersistenceTest.java`
- Modify: `backend/src/test/java/ru/hgd/sdlc/application/publication/PublicationServiceTest.java`
- Modify: `backend/src/test/java/ru/hgd/sdlc/catalog/PublicationServiceTest.java`
- Modify: `backend/src/test/java/ru/hgd/sdlc/benchmark/application/BenchmarkServiceTest.java`
- Delete: `backend/src/test/java/ru/hgd/sdlc/catalog/RuleServiceTest.java`
- Delete: `backend/src/test/java/ru/hgd/sdlc/catalog/RuleTemplateControllerTest.java`

- [ ] **Step 1: Write failing tests that remove `rule_refs` and rule artifact assumptions**

```java
Assertions.assertFalse(serializedFlow.contains("rule_refs"));
```

```java
Assertions.assertThrows(NotFoundException.class, () -> benchmarkService.resolveArtifact("rule-a", ArtifactType.RULE));
```

```java
mockMvc.perform(get("/api/rules"))
        .andExpect(status().is4xxClientError());
```

- [ ] **Step 2: Run the focused catalog/publication/benchmark tests to confirm failure**

Run:

```bash
cd /Users/nick/IdeaProjects/human-guided-development/backend && ./gradlew test --tests "ru.hgd.sdlc.catalog.FlowYamlParserTest" --tests "ru.hgd.sdlc.catalog.FlowServiceTest" --tests "ru.hgd.sdlc.catalog.FlowControllerTest" --tests "ru.hgd.sdlc.catalog.DirectPublishPersistenceTest" --tests "ru.hgd.sdlc.application.publication.PublicationServiceTest" --tests "ru.hgd.sdlc.catalog.PublicationServiceTest" --tests "ru.hgd.sdlc.benchmark.application.BenchmarkServiceTest"
```

Expected:

```text
FAILURE: flow/rule/publication/benchmark tests still reference rule_refs or RULE
```

- [ ] **Step 3: Remove rule catalog and flow reference code with the smallest passing implementation**

```java
public class FlowVersion {
    @Column(name = "coding_agent", nullable = false, length = 64)
    private String codingAgent;
}
```

```java
private void applyFlowFields(FlowVersion target, ParsedMetadata metadata, String startNodeId, String actorId) {
    target.setFlowYaml(metadata.content());
    target.setStartNodeId(startNodeId);
    target.setCodingAgent(metadata.require("coding_agent"));
}
```

```java
public enum ArtifactType {
    SKILL,
    FLOW
}
```

- [ ] **Step 4: Re-run the focused tests to green**

Run:

```bash
cd /Users/nick/IdeaProjects/human-guided-development/backend && ./gradlew test --tests "ru.hgd.sdlc.catalog.FlowYamlParserTest" --tests "ru.hgd.sdlc.catalog.FlowServiceTest" --tests "ru.hgd.sdlc.catalog.FlowControllerTest" --tests "ru.hgd.sdlc.catalog.DirectPublishPersistenceTest" --tests "ru.hgd.sdlc.application.publication.PublicationServiceTest" --tests "ru.hgd.sdlc.catalog.PublicationServiceTest" --tests "ru.hgd.sdlc.benchmark.application.BenchmarkServiceTest"
```

Expected:

```text
BUILD SUCCESSFUL
```

- [ ] **Step 5: Commit catalog cleanup**

```bash
git add backend/src/main/java/ru/hgd/sdlc/domain/catalog/workflow backend/src/main/java/ru/hgd/sdlc/application/catalog/workflow backend/src/main/java/ru/hgd/sdlc/application/settings/CatalogUpsertService.java backend/src/main/java/ru/hgd/sdlc/application/publication backend/src/main/java/ru/hgd/sdlc/application/benchmark backend/src/main/java/ru/hgd/sdlc/domain/benchmark backend/src/test/java/ru/hgd/sdlc/catalog backend/src/test/java/ru/hgd/sdlc/application/publication backend/src/test/java/ru/hgd/sdlc/benchmark/application
git rm -r backend/src/main/java/ru/hgd/sdlc/application/catalog/rule backend/src/main/java/ru/hgd/sdlc/adapters/rest/catalog/rule backend/src/main/java/ru/hgd/sdlc/adapters/persistence/catalog/rule backend/src/test/java/ru/hgd/sdlc/catalog/RuleServiceTest.java backend/src/test/java/ru/hgd/sdlc/catalog/RuleTemplateControllerTest.java
git commit -m "refactor(catalog): remove rules catalog and flow rule refs"
```

### Task 4: Project Backend Contract Red-Green

**Files:**
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/project/command/CreateProjectCommand.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/project/command/UpdateProjectCommand.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/project/result/ProjectResult.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/adapters/rest/project/ProjectCreateRequest.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/adapters/rest/project/ProjectUpdateRequest.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/adapters/rest/project/ProjectResponse.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/adapters/rest/project/ProjectRestMapper.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/adapters/rest/project/ProjectController.java`
- Create: `backend/src/main/java/ru/hgd/sdlc/adapters/rest/project/ProjectRulesUpdateRequest.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/authz/AuthorizationService.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/project/ProjectService.java`
- Modify: `backend/src/test/java/ru/hgd/sdlc/application/project/ProjectServiceTest.java`
- Modify: `backend/src/test/java/ru/hgd/sdlc/adapters/rest/project/ProjectControllerTest.java`

- [ ] **Step 1: Write failing project service/controller tests for rules fields, dedicated rules endpoint, and role semantics**

```java
@Test
void updateKeepsRulesFieldsWhenPatchOmitsThem() {
    ProjectResult result = service.update(new UpdateProjectCommand(
            projectId,
            "Updated",
            null,
            null,
            null,
            null,
            null,
            null,
            3L
    ));
    Assertions.assertEquals("existing rules", result.rulesMarkdown());
    Assertions.assertEquals(ProjectRulesMaterializationPolicy.PROJECT_DEFINED, result.rulesMaterializationPolicy());
}
```

```java
mockMvc.perform(patch("/api/projects/{projectId}/rules", projectId)
        .header("Authorization", "Bearer " + teamMemberToken)
        .contentType(MediaType.APPLICATION_JSON)
        .content(objectMapper.writeValueAsString(Map.of(
                "rules_markdown", "# Team rules",
                "rules_materialization_policy", "PROJECT_DEFINED",
                "resource_version", project.getResourceVersion()
        ))))
    .andExpect(status().isOk())
    .andExpect(jsonPath("$.data.rules_markdown").value("# Team rules"))
    .andExpect(jsonPath("$.data.rules_materialization_policy").value("PROJECT_DEFINED"));
```

```java
mockMvc.perform(patch("/api/projects/{projectId}/rules", projectId)
        .header("Authorization", "Bearer " + productOwnerToken)
        .contentType(MediaType.APPLICATION_JSON)
        .content(objectMapper.writeValueAsString(Map.of(
                "rules_markdown", "# blocked",
                "rules_materialization_policy", "PROJECT_DEFINED",
                "resource_version", project.getResourceVersion()
        ))))
    .andExpect(status().isForbidden());
```

- [ ] **Step 2: Run the focused project tests and verify failure**

Run:

```bash
cd /Users/nick/IdeaProjects/human-guided-development/backend && ./gradlew test --tests "ru.hgd.sdlc.application.project.ProjectServiceTest" --tests "ru.hgd.sdlc.adapters.rest.project.ProjectControllerTest"
```

Expected:

```text
FAILURE: missing dedicated rules endpoint, role check, or rules fields in JSON
```

- [ ] **Step 3: Expose project rules through commands, dedicated rules endpoint, service, mapper, and authorization**

```java
public record UpdateProjectCommand(
        UUID projectId,
        String name,
        String description,
        String repoUrl,
        String defaultBranch,
        UUID teamId,
        String rulesMarkdown,
        String rulesMaterializationPolicy,
        Long resourceVersion
) {}
```

```java
public void requireProjectRulesEdit(UUID projectId, User user) {
    Project project = requireScopedProject(projectId, user, false, "Project not found: " + projectId);
    if (user.hasTeamRole(TeamRole.PRODUCT_OWNER)) {
        throw new ForbiddenException("PRODUCT_OWNER cannot edit project rules");
    }
}
```

```java
@PatchMapping("/{projectId}/rules")
public ProjectResponse updateRules(
        @PathVariable UUID projectId,
        @RequestBody ProjectRulesUpdateRequest request,
        @AuthenticationPrincipal User user
) {
    authorizationService.requireProjectRulesEdit(projectId, user);
    return mapper.toProjectResponse(projectCommandUseCase.update(mapper.toRulesUpdateProjectCommand(projectId, request)));
}
```

```java
if (command.rulesMarkdown() != null) {
    project.setRulesMarkdown(normalizeMultiline(command.rulesMarkdown()));
    updated = true;
}
if (command.rulesMaterializationPolicy() != null) {
    project.setRulesMaterializationPolicy(ProjectRulesMaterializationPolicy.from(command.rulesMaterializationPolicy()));
    updated = true;
}
```

- [ ] **Step 4: Re-run project tests to green**

Run:

```bash
cd /Users/nick/IdeaProjects/human-guided-development/backend && ./gradlew test --tests "ru.hgd.sdlc.application.project.ProjectServiceTest" --tests "ru.hgd.sdlc.adapters.rest.project.ProjectControllerTest"
```

Expected:

```text
BUILD SUCCESSFUL
```

### Task 5: Frontend Route-Based Project Rules Editor

**Files:**
- Modify: `frontend/src/App.jsx`
- Modify: `frontend/src/components/AppShell.jsx`
- Modify: `frontend/src/pages/Projects.jsx`
- Create: `frontend/src/pages/ProjectRules.jsx`
- Delete: `frontend/src/pages/Rules.jsx`
- Delete: `frontend/src/pages/RuleEditor.jsx`
- Modify: `frontend/src/styles.css`
- Create: `frontend/src/pages/ProjectRules.test.jsx`
- Modify: `frontend/src/App.productOwnerCatalogAccess.test.jsx`

- [ ] **Step 1: Write the failing route/navigation test for `/projects/:projectId/rules` and product-owner exclusion**

```jsx
it('opens project rules route from the project card menu', async () => {
  render(
    <MemoryRouter initialEntries={['/projects']}>
      <Routes>
        <Route path="/projects" element={<Projects />} />
        <Route path="/projects/:projectId/rules" element={<ProjectRules />} />
      </Routes>
    </MemoryRouter>,
  );

  await user.click(screen.getByRole('button', { name: /more/i }));
  await user.click(screen.getByText('Rules'));

  expect(await screen.findByText('Project Rules')).toBeInTheDocument();
});
```

```jsx
it('hides project rules action from product owner', async () => {
  authState.user = { roles: ['PRODUCT_OWNER'] };
  renderAt('#/projects');
  expect(screen.queryByText('Rules')).not.toBeInTheDocument();
});
```

```jsx
it('renders split editor and preview for project rules', async () => {
  expect(await screen.findByLabelText('monaco-editor')).toBeInTheDocument();
  expect(screen.getByText('Rendered preview')).toBeInTheDocument();
});
```

- [ ] **Step 2: Run the focused frontend tests to confirm failure**

Run:

```bash
cd /Users/nick/IdeaProjects/human-guided-development/frontend && npm test -- --run ProjectRules.test.jsx App.productOwnerCatalogAccess.test.jsx
```

Expected:

```text
FAIL: ProjectRules route does not exist yet
FAIL: Projects menu has no Rules action
FAIL: PRODUCT_OWNER is not excluded yet
```

- [ ] **Step 3: Implement the route page by reusing the current split-view interaction instead of a modal**

```jsx
<Route
  path="projects/:projectId/rules"
  element={(
    <RequireAnyRole roles={['ADMIN', 'FLOW_CONFIGURATOR', 'TEAM_MEMBER']}>
      <ProjectRules />
    </RequireAnyRole>
  )}
/>
```

```jsx
const projectMenuItems = (project) => ([
  { key: 'edit', label: 'Edit', icon: <EditOutlined /> },
  ...(canManageProjectRules(user) ? [{ key: 'rules', label: 'Rules', icon: <FileTextOutlined /> }] : []),
  { key: 'delete', label: 'Delete', icon: <DeleteOutlined />, danger: true, disabled: project.status === 'archived' },
]);
```

```jsx
<div className="project-rules-layout">
  <div className="editor-pane">
    <Editor value={editorValue} onChange={(value) => setEditorValue(value ?? '')} />
  </div>
  <div className="editor-pane">
    <div className="editor-pane-body markdown-preview">
      <ReactMarkdown remarkPlugins={[remarkGfm]}>{previewContent.body || ''}</ReactMarkdown>
    </div>
  </div>
</div>
```

- [ ] **Step 4: Re-run the focused frontend tests and then build the app**

Run:

```bash
cd /Users/nick/IdeaProjects/human-guided-development/frontend && npm test -- --run ProjectRules.test.jsx App.productOwnerCatalogAccess.test.jsx && npm run build
```

Expected:

```text
Vitest: all targeted tests passed
Vite build completed successfully
```

### Task 6: Liquibase, Seed Cleanup, Final Verification, and Commit 3

**Files:**
- Modify: `backend/src/main/resources/db/changelog/db.changelog-master.yaml`
- Create: `backend/src/main/resources/db/changelog/070-project-rules.sql`
- Create: `backend/src/main/resources/db/changelog/071-drop-rules-catalog.sql`
- Create: `backend/src/main/resources/db/changelog/072-flows-drop-rule-refs.sql`
- Create: `backend/src/main/resources/db/changelog/073-drop-rules-policy-settings.sql`
- Delete: `docs/aidlc/rules/**`
- Modify: `docs/aidlc/flows/**/FLOW.yaml`
- Modify: `frontend/src/components/flow/FlowMetaPanel.jsx`
- Modify: `frontend/src/hooks/useFlowEditor.js`
- Modify: `frontend/src/utils/flowValidator.js`
- Modify: `frontend/src/pages/Settings.jsx`
- Modify: `frontend/src/pages/Benchmark.jsx`
- Modify: `frontend/src/pages/BenchmarkLab.jsx`
- Modify: `frontend/src/utils/benchmarkLabFormat.js`

- [ ] **Step 1: Write the failing persistence/seed assertions**

```java
Assertions.assertFalse(Files.readString(flowYamlPath).contains("rule_refs:"));
Assertions.assertFalse(Files.exists(Path.of("docs/aidlc/rules")));
```

```sql
ALTER TABLE projects ADD COLUMN rules_markdown TEXT;
ALTER TABLE projects ADD COLUMN rules_materialization_policy VARCHAR(32) NOT NULL DEFAULT 'REPO_DEFINED';
```

- [ ] **Step 2: Add Liquibase files and clean seed/frontend references**

```yaml
  - include:
      file: db/changelog/070-project-rules.sql
  - include:
      file: db/changelog/071-drop-rules-catalog.sql
  - include:
      file: db/changelog/072-flows-drop-rule-refs.sql
  - include:
      file: db/changelog/073-drop-rules-policy-settings.sql
```

```jsx
// remove linked rules section entirely
// remove settings rules_policy field entirely
// remove benchmark RULE option entirely
```

- [ ] **Step 3: Run the full verification set**

Run:

```bash
cd /Users/nick/IdeaProjects/human-guided-development/backend && ./gradlew test
cd /Users/nick/IdeaProjects/human-guided-development/frontend && npm test -- --run ProjectRules.test.jsx App.productOwnerCatalogAccess.test.jsx FlowEditor.publication.test.jsx Settings.readonly.test.jsx && npm run build
```

Expected:

```text
Backend tests passed
Targeted frontend tests passed
Frontend build passed
```

- [ ] **Step 4: Commit the final slice**

```bash
git add backend/src/main/resources/db/changelog backend/src/main/java/ru/hgd/sdlc/application/project backend/src/main/java/ru/hgd/sdlc/adapters/rest/project backend/src/test/java/ru/hgd/sdlc/application/project/ProjectServiceTest.java backend/src/test/java/ru/hgd/sdlc/adapters/rest/project/ProjectControllerTest.java docs/aidlc docs/superpowers/specs/2026-07-07-project-rules-materialization-design.md frontend/src/App.jsx frontend/src/components/AppShell.jsx frontend/src/pages/Projects.jsx frontend/src/pages/ProjectRules.jsx frontend/src/styles.css frontend/src/components/flow/FlowMetaPanel.jsx frontend/src/hooks/useFlowEditor.js frontend/src/utils/flowValidator.js frontend/src/pages/Settings.jsx frontend/src/pages/Benchmark.jsx frontend/src/pages/BenchmarkLab.jsx frontend/src/utils/benchmarkLabFormat.js frontend/src/pages/ProjectRules.test.jsx frontend/src/App.productOwnerCatalogAccess.test.jsx
git rm frontend/src/pages/Rules.jsx frontend/src/pages/RuleEditor.jsx
git commit -m "feat(project): add project rules route and materialization policy"
```

## Self-Review

- Spec coverage: runtime bootstrap, quarantine simplification, rules catalog removal, `rule_refs` removal, benchmark/publication cleanup, project rules backend fields, dedicated `/projects/:projectId/rules` route, and split editor/preview UX are all covered by Tasks 1-6.
- Placeholder scan: no `TODO`/`TBD` markers remain; each task has exact files, commands, and code fragments.
- Type consistency: `ProjectRulesMaterializationPolicy`, `rulesMarkdown`, `rulesMaterializationPolicy`, `AgentRulesFile.forAgent`, and `/projects/:projectId/rules` naming is consistent across all tasks.

## Execution Handoff

Plan complete and saved to `docs/superpowers/plans/2026-07-07-project-rules-materialization.md`. Two execution options:

**1. Subagent-Driven (recommended)** - I dispatch a fresh subagent per task, review between tasks, fast iteration

**2. Inline Execution** - Execute tasks in this session using executing-plans, batch execution with checkpoints

**Which approach?**
