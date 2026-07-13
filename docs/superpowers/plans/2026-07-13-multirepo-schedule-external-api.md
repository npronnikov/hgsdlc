# Multirepo Schedule And External API Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Align run schedules and the external launch API with the current multirepository launch contract.

**Execution status:** Implemented on `feature/multi-repositories` in task-scoped commits. Final verification completed with focused backend tests, full backend tests, focused Schedule frontend tests, frontend production build, and a static contract search.

**Architecture:** Store schedule repository selection as JSON fields on `run_schedules`, matching existing `env_json` and `outbound_hooks_json` patterns. Manual launch, scheduled launch, and external launch all feed the same `CreateRunCommand` repository fields: `repository_aliases`, `repository_alias_mapping`, `flow_repository_alias`, and `repository_branch_overrides`. Existing schedules without these JSON fields remain valid and fall back to current launch behavior.

**Tech Stack:** Spring Boot Java 21, JPA/Hibernate, Liquibase SQL changelogs, Jackson, JUnit 5/MockMvc, React/Vite, Ant Design, Vitest.

---

## File Structure

- Create `backend/src/main/resources/db/changelog/078-run-schedule-repositories-json.sql` — add JSON-as-TEXT schedule columns.
- Modify `backend/src/main/resources/db/changelog/db.changelog-master.yaml` — include changelog 078 after 077.
- Modify `backend/src/main/java/ru/hgd/sdlc/domain/execution/RunScheduleEntity.java` — add repository JSON fields.
- Modify `backend/src/main/java/ru/hgd/sdlc/application/execution/command/CreateRunScheduleCommand.java` — add immutable repository selection fields.
- Modify `backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunScheduleService.java` — persist, validate, parse, and forward repository selection to `CreateRunCommand`.
- Modify `backend/src/main/java/ru/hgd/sdlc/adapters/rest/runtime/RunScheduleController.java` — expose repository fields in request and response.
- Modify `backend/src/main/java/ru/hgd/sdlc/adapters/rest/runtime/RunScheduleRestMapper.java` — map repository fields both ways.
- Modify `backend/src/main/java/ru/hgd/sdlc/adapters/rest/external/ExternalRuntimeController.java` — accept and forward repository fields.
- Modify `backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunScheduleDispatchJob.java` — add new scheduler property names with legacy fallback.
- Modify `frontend/src/pages/Schedule.jsx` — add repository selection controls and send repository fields in schedule payloads.
- Modify `frontend/src/pages/Schedule.test.jsx` — cover schedule payload repository fields.
- Modify `backend/src/test/java/ru/hgd/sdlc/runtime/RunScheduleControllerTest.java` — cover schedule API repository fields.
- Modify `backend/src/test/java/ru/hgd/sdlc/runtime/RunScheduleRuntimeIntegrationTest.java` — cover scheduled run repository snapshot creation.
- Modify `backend/src/test/java/ru/hgd/sdlc/runtime/ExternalRuntimeControllerTest.java` — cover external launch repository fields.

---

### Task 1: Add Schedule Repository JSON Columns

**Files:**
- Create: `backend/src/main/resources/db/changelog/078-run-schedule-repositories-json.sql`
- Modify: `backend/src/main/resources/db/changelog/db.changelog-master.yaml`
- Modify: `backend/src/main/java/ru/hgd/sdlc/domain/execution/RunScheduleEntity.java`

- [ ] **Step 1: Write the migration**

Create `backend/src/main/resources/db/changelog/078-run-schedule-repositories-json.sql`:

```sql
-- liquibase formatted sql

-- changeset multirepo:078-01
ALTER TABLE run_schedules ADD COLUMN repository_aliases_json TEXT;

-- changeset multirepo:078-02
ALTER TABLE run_schedules ADD COLUMN repository_alias_mapping_json TEXT;

-- changeset multirepo:078-03
ALTER TABLE run_schedules ADD COLUMN flow_repository_alias VARCHAR(64);

-- changeset multirepo:078-04
ALTER TABLE run_schedules ADD COLUMN repository_branch_overrides_json TEXT;
```

- [ ] **Step 2: Include the migration**

In `backend/src/main/resources/db/changelog/db.changelog-master.yaml`, add after `077-project-rules-bootstrap.sql`:

```yaml
  - include:
      file: db/changelog/078-run-schedule-repositories-json.sql
```

- [ ] **Step 3: Add entity fields**

In `backend/src/main/java/ru/hgd/sdlc/domain/execution/RunScheduleEntity.java`, add after `outboundHooksJson`:

```java
    @Column(name = "repository_aliases_json", columnDefinition = "TEXT")
    private String repositoryAliasesJson;

    @Column(name = "repository_alias_mapping_json", columnDefinition = "TEXT")
    private String repositoryAliasMappingJson;

    @Column(name = "flow_repository_alias", length = 64)
    private String flowRepositoryAlias;

    @Column(name = "repository_branch_overrides_json", columnDefinition = "TEXT")
    private String repositoryBranchOverridesJson;
```

- [ ] **Step 4: Verify compilation**

Run:

```bash
cd backend && ./gradlew compileJava
```

Expected: `BUILD SUCCESSFUL`.

- [ ] **Step 5: Commit**

```bash
git add backend/src/main/resources/db/changelog/078-run-schedule-repositories-json.sql backend/src/main/resources/db/changelog/db.changelog-master.yaml backend/src/main/java/ru/hgd/sdlc/domain/execution/RunScheduleEntity.java
git commit -m "feat(schedule): store repository launch selection"
```

---

### Task 2: Extend Schedule Backend Contract

**Files:**
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/command/CreateRunScheduleCommand.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunScheduleService.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/adapters/rest/runtime/RunScheduleController.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/adapters/rest/runtime/RunScheduleRestMapper.java`
- Test: `backend/src/test/java/ru/hgd/sdlc/runtime/RunScheduleControllerTest.java`

- [ ] **Step 1: Write failing API test**

Add to `RunScheduleControllerTest`:

```java
@Test
void createSchedulePersistsRepositorySelectionFields() throws Exception {
    String body = objectMapper.writeValueAsString(Map.of(
            "project_id", project.getId(),
            "target_branch", "main",
            "flow_canonical_name", flow.getCanonicalName(),
            "feature_request", "Scheduled multirepo launch",
            "ai_session_mode", "isolated_attempt_sessions",
            "publish_mode", "local",
            "gate_mode", "require_all_gates",
            "cron_expr", "0 */30 * * * *",
            "timezone", "UTC",
            "overlap_strategy", "skip",
            "repository_aliases", java.util.List.of("main", "api"),
            "repository_alias_mapping", Map.of("backend", "api"),
            "flow_repository_alias", "api",
            "repository_branch_overrides", Map.of("api", "release/api")
    ));

    var result = mockMvc.perform(post("/api/run-schedules")
                    .header("Authorization", "Bearer " + token)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(body))
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.data.repository_aliases[0]").value("main"))
            .andExpect(jsonPath("$.data.repository_aliases[1]").value("api"))
            .andExpect(jsonPath("$.data.repository_alias_mapping.backend").value("api"))
            .andExpect(jsonPath("$.data.flow_repository_alias").value("api"))
            .andExpect(jsonPath("$.data.repository_branch_overrides.api").value("release/api"))
            .andReturn();

    UUID scheduleId = UUID.fromString(objectMapper.readTree(result.getResponse().getContentAsString())
            .path("data")
            .path("id")
            .asText());
    var saved = runScheduleRepository.findById(scheduleId).orElseThrow();
    Assertions.assertTrue(saved.getRepositoryAliasesJson().contains("api"));
    Assertions.assertTrue(saved.getRepositoryAliasMappingJson().contains("backend"));
    Assertions.assertEquals("api", saved.getFlowRepositoryAlias());
    Assertions.assertTrue(saved.getRepositoryBranchOverridesJson().contains("release/api"));
}
```

- [ ] **Step 2: Run the test to verify it fails**

Run:

```bash
cd backend && ./gradlew test --tests "ru.hgd.sdlc.runtime.RunScheduleControllerTest"
```

Expected: FAIL because the request and response records do not expose repository fields.

- [ ] **Step 3: Extend `CreateRunScheduleCommand`**

Change the record to include repository fields after `overlapStrategy`:

```java
public record CreateRunScheduleCommand(
        UUID projectId,
        String targetBranch,
        String flowCanonicalName,
        String featureRequest,
        String aiSessionMode,
        String publishMode,
        String gateMode,
        String workBranch,
        String prCommitStrategy,
        Map<String, Object> env,
        List<RunOutboundHookEntry> outboundHooks,
        Boolean debugMode,
        String cronExpr,
        String timezone,
        String overlapStrategy,
        List<String> repositoryAliases,
        Map<String, String> repositoryAliasMapping,
        String flowRepositoryAlias,
        Map<String, String> repositoryBranchOverrides
) {
    public CreateRunScheduleCommand {
        outboundHooks = outboundHooks == null ? List.of() : List.copyOf(outboundHooks);
        repositoryAliases = repositoryAliases == null ? List.of() : List.copyOf(repositoryAliases);
        repositoryAliasMapping = repositoryAliasMapping == null ? Map.of() : Map.copyOf(repositoryAliasMapping);
        flowRepositoryAlias = ru.hgd.sdlc.domain.shared.util.TextUtil.trimToNull(flowRepositoryAlias);
        repositoryBranchOverrides = repositoryBranchOverrides == null ? Map.of() : Map.copyOf(repositoryBranchOverrides);
    }
}
```

- [ ] **Step 4: Extend schedule REST records**

In `RunScheduleController.RunScheduleCreateRequest`, add:

```java
            @JsonProperty("repository_aliases") List<String> repositoryAliases,
            @JsonProperty("repository_alias_mapping") Map<String, String> repositoryAliasMapping,
            @JsonProperty("flow_repository_alias") String flowRepositoryAlias,
            @JsonProperty("repository_branch_overrides") Map<String, String> repositoryBranchOverrides
```

In `RunScheduleController.RunScheduleResponse`, add the same four response fields:

```java
            @JsonProperty("repository_aliases") List<String> repositoryAliases,
            @JsonProperty("repository_alias_mapping") Map<String, String> repositoryAliasMapping,
            @JsonProperty("flow_repository_alias") String flowRepositoryAlias,
            @JsonProperty("repository_branch_overrides") Map<String, String> repositoryBranchOverrides
```

- [ ] **Step 5: Update `RunScheduleRestMapper.toCreateCommand`**

Pass the new request fields to `CreateRunScheduleCommand`:

```java
                request.cronExpr(),
                request.timezone(),
                request.overlapStrategy(),
                request.repositoryAliases(),
                request.repositoryAliasMapping(),
                request.flowRepositoryAlias(),
                request.repositoryBranchOverrides()
```

- [ ] **Step 6: Add JSON parsing helpers to `RunScheduleRestMapper`**

Add imports:

```java
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.Map;
```

Add fields:

```java
    private static final TypeReference<List<String>> STRING_LIST_TYPE = new TypeReference<>() {
    };
    private static final TypeReference<Map<String, String>> STRING_MAP_TYPE = new TypeReference<>() {
    };
    private final ObjectMapper objectMapper;

    public RunScheduleRestMapper(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }
```

Add helpers:

```java
    private List<String> parseStringList(String rawJson) {
        if (rawJson == null || rawJson.isBlank()) {
            return List.of();
        }
        try {
            return objectMapper.readValue(rawJson, STRING_LIST_TYPE);
        } catch (Exception ex) {
            return List.of();
        }
    }

    private Map<String, String> parseStringMap(String rawJson) {
        if (rawJson == null || rawJson.isBlank()) {
            return Map.of();
        }
        try {
            return objectMapper.readValue(rawJson, STRING_MAP_TYPE);
        } catch (Exception ex) {
            return Map.of();
        }
    }
```

- [ ] **Step 7: Update `RunScheduleRestMapper.toResponse`**

Append the new response values after `resourceVersion` arguments are adjusted to match the record order:

```java
                schedule.getResourceVersion(),
                parseStringList(schedule.getRepositoryAliasesJson()),
                parseStringMap(schedule.getRepositoryAliasMappingJson()),
                schedule.getFlowRepositoryAlias(),
                parseStringMap(schedule.getRepositoryBranchOverridesJson())
```

- [ ] **Step 8: Persist and validate repository fields in `RunScheduleService`**

Add type references:

```java
    private static final TypeReference<List<String>> STRING_LIST_TYPE = new TypeReference<>() {
    };
    private static final TypeReference<Map<String, String>> STRING_MAP_TYPE = new TypeReference<>() {
    };
```

In `create`, set:

```java
                .repositoryAliasesJson(jsonPayloads.toJson(command.repositoryAliases()))
                .repositoryAliasMappingJson(jsonPayloads.toJson(command.repositoryAliasMapping()))
                .flowRepositoryAlias(command.flowRepositoryAlias())
                .repositoryBranchOverridesJson(jsonPayloads.toJson(command.repositoryBranchOverrides()))
```

In `update`, set:

```java
        schedule.setRepositoryAliasesJson(jsonPayloads.toJson(command.repositoryAliases()));
        schedule.setRepositoryAliasMappingJson(jsonPayloads.toJson(command.repositoryAliasMapping()));
        schedule.setFlowRepositoryAlias(command.flowRepositoryAlias());
        schedule.setRepositoryBranchOverridesJson(jsonPayloads.toJson(command.repositoryBranchOverrides()));
```

Change `validateCreateCommand` to call the full `CreateRunCommand` constructor:

```java
        createRunValidator.validateCreateRunCommand(new CreateRunCommand(
                command.projectId(),
                command.targetBranch(),
                command.flowCanonicalName(),
                command.featureRequest(),
                "run_console",
                command.aiSessionMode(),
                command.publishMode(),
                command.gateMode(),
                command.workBranch(),
                command.prCommitStrategy(),
                command.env(),
                command.outboundHooks(),
                command.debugMode(),
                null,
                null,
                command.repositoryAliases(),
                command.repositoryAliasMapping(),
                command.flowRepositoryAlias(),
                command.repositoryBranchOverrides()
        ));
```

- [ ] **Step 9: Forward schedule repository fields to run creation**

Change `toCreateRunCommand` to use the full constructor:

```java
        return new CreateRunCommand(
                schedule.getProjectId(),
                schedule.getTargetBranch(),
                schedule.getFlowCanonicalName(),
                schedule.getFeatureRequest(),
                "run_console",
                schedule.getAiSessionMode() == null ? null : schedule.getAiSessionMode().apiValue(),
                schedule.getPublishMode() == null ? null : schedule.getPublishMode().name().toLowerCase(Locale.ROOT),
                schedule.getGateMode() == null ? null : schedule.getGateMode().name().toLowerCase(Locale.ROOT),
                schedule.getWorkBranch(),
                schedule.getPrCommitStrategy() == null ? null : schedule.getPrCommitStrategy().name().toLowerCase(Locale.ROOT),
                parseEnvJson(schedule.getEnvJson()),
                parseOutboundHooksJson(schedule.getOutboundHooksJson()),
                schedule.isDebugMode(),
                schedule.getId(),
                scheduledFor,
                parseStringListJson(schedule.getRepositoryAliasesJson()),
                parseStringMapJson(schedule.getRepositoryAliasMappingJson()),
                schedule.getFlowRepositoryAlias(),
                parseStringMapJson(schedule.getRepositoryBranchOverridesJson())
        );
```

Add helpers:

```java
    private List<String> parseStringListJson(String rawJson) {
        if (rawJson == null || rawJson.isBlank()) {
            return List.of();
        }
        try {
            return objectMapper.readValue(rawJson, STRING_LIST_TYPE);
        } catch (Exception ex) {
            throw new ValidationException("Failed to parse schedule repository_aliases_json");
        }
    }

    private Map<String, String> parseStringMapJson(String rawJson) {
        if (rawJson == null || rawJson.isBlank()) {
            return Map.of();
        }
        try {
            return objectMapper.readValue(rawJson, STRING_MAP_TYPE);
        } catch (Exception ex) {
            throw new ValidationException("Failed to parse schedule repository mapping json");
        }
    }
```

- [ ] **Step 10: Run schedule controller tests**

Run:

```bash
cd backend && ./gradlew test --tests "ru.hgd.sdlc.runtime.RunScheduleControllerTest"
```

Expected: `BUILD SUCCESSFUL`.

- [ ] **Step 11: Commit**

```bash
git add backend/src/main/java/ru/hgd/sdlc/application/execution/command/CreateRunScheduleCommand.java backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunScheduleService.java backend/src/main/java/ru/hgd/sdlc/adapters/rest/runtime/RunScheduleController.java backend/src/main/java/ru/hgd/sdlc/adapters/rest/runtime/RunScheduleRestMapper.java backend/src/test/java/ru/hgd/sdlc/runtime/RunScheduleControllerTest.java
git commit -m "feat(schedule): support multirepo launch contract"
```

---

### Task 3: Verify Scheduled Runs Create Run Repository Snapshots

**Files:**
- Modify: `backend/src/test/java/ru/hgd/sdlc/runtime/RunScheduleRuntimeIntegrationTest.java`

- [ ] **Step 1: Add integration test**

Add to `RunScheduleRuntimeIntegrationTest`:

```java
@Test
void activeDueScheduleCreatesRunWithSelectedRepositories() {
    jdbcTemplate.update(
            """
            INSERT INTO project_repositories (
                id, project_id, alias, repo_url, default_branch, created_at, updated_at, resource_version
            )
            VALUES (?, ?, 'api', ?, 'develop', ?, ?, 0)
            """,
            UUID.randomUUID(),
            project.getId(),
            project.getRepoUrl(),
            now,
            now
    );

    RunScheduleEntity schedule = createActiveDueSchedule(RunScheduleOverlapStrategy.SKIP);
    schedule.setRepositoryAliasesJson("[\"api\"]");
    schedule.setFlowRepositoryAlias("api");
    schedule.setRepositoryBranchOverridesJson("{\"api\":\"release/api\"}");
    runScheduleRepository.save(schedule);

    dispatchJob.dispatchDueSchedules();

    RunEntity run = runRepository.findFirstByScheduleIdOrderByCreatedAtDesc(schedule.getId()).orElseThrow();
    var rows = jdbcTemplate.queryForList(
            "SELECT alias, target_branch, selection_order FROM run_repositories WHERE run_id = ? ORDER BY selection_order",
            run.getId()
    );
    Assertions.assertEquals(1, rows.size());
    Assertions.assertEquals("api", rows.getFirst().get("ALIAS"));
    Assertions.assertEquals("release/api", rows.getFirst().get("TARGET_BRANCH"));
    Assertions.assertEquals(0, ((Number) rows.getFirst().get("SELECTION_ORDER")).intValue());
}
```

- [ ] **Step 2: Run the integration test**

Run:

```bash
cd backend && ./gradlew test --tests "ru.hgd.sdlc.runtime.RunScheduleRuntimeIntegrationTest"
```

Expected: `BUILD SUCCESSFUL`.

- [ ] **Step 3: Commit**

```bash
git add backend/src/test/java/ru/hgd/sdlc/runtime/RunScheduleRuntimeIntegrationTest.java
git commit -m "test(schedule): cover scheduled multirepo launches"
```

---

### Task 4: Extend External Launch API

**Files:**
- Modify: `backend/src/main/java/ru/hgd/sdlc/adapters/rest/external/ExternalRuntimeController.java`
- Test: `backend/src/test/java/ru/hgd/sdlc/runtime/ExternalRuntimeControllerTest.java`

- [ ] **Step 1: Write failing external API test**

Add to `ExternalRuntimeControllerTest`:

```java
@Test
void launchRunAcceptsRepositorySelectionFields() throws Exception {
    var flow = createPublishedFlow("external-multirepo-flow", aiEnvFlowYaml("external-multirepo-flow"), "ai-step");
    String apiKey = createApiKeyForProject(project.getId());
    jdbcTemplate.update(
            """
            INSERT INTO project_repositories (
                id, project_id, alias, repo_url, default_branch, created_at, updated_at, resource_version
            )
            VALUES (?, ?, 'api', ?, 'develop', ?, ?, 0)
            """,
            UUID.randomUUID(),
            project.getId(),
            project.getRepoUrl(),
            Instant.now(),
            Instant.now()
    );

    String body = objectMapper.writeValueAsString(Map.of(
            "project_id", project.getId(),
            "flow_canonical_name", flow.getCanonicalName(),
            "feature_request", "External multirepo run",
            "publish_mode", "local",
            "env", Map.of("ticket", "ABC-1", "team", "core"),
            "repository_aliases", java.util.List.of("api"),
            "flow_repository_alias", "api",
            "repository_branch_overrides", Map.of("api", "release/api")
    ));

    MvcResult result = mockMvc.perform(post("/api/external/v1/runs/launch")
                    .header("Authorization", "ApiKey " + apiKey)
                    .header("Idempotency-Key", UUID.randomUUID().toString())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(body))
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.data.run_id").isString())
            .andReturn();

    UUID runId = UUID.fromString(objectMapper.readTree(result.getResponse().getContentAsString())
            .path("data")
            .path("run_id")
            .asText());
    var rows = jdbcTemplate.queryForList(
            "SELECT alias, target_branch FROM run_repositories WHERE run_id = ?",
            runId
    );
    Assertions.assertEquals(1, rows.size());
    Assertions.assertEquals("api", rows.getFirst().get("ALIAS"));
    Assertions.assertEquals("release/api", rows.getFirst().get("TARGET_BRANCH"));
}
```

- [ ] **Step 2: Run the test to verify it fails**

Run:

```bash
cd backend && ./gradlew test --tests "ru.hgd.sdlc.runtime.ExternalRuntimeControllerTest"
```

Expected: FAIL because external request ignores repository fields.

- [ ] **Step 3: Add fields to `ExternalLaunchRequest`**

In `ExternalRuntimeController.ExternalLaunchRequest`, append:

```java
            @JsonProperty("repository_aliases") java.util.List<String> repositoryAliases,
            @JsonProperty("repository_alias_mapping") Map<String, String> repositoryAliasMapping,
            @JsonProperty("flow_repository_alias") String flowRepositoryAlias,
            @JsonProperty("repository_branch_overrides") Map<String, String> repositoryBranchOverrides
```

- [ ] **Step 4: Use full `CreateRunCommand` constructor**

Replace the existing command construction with:

```java
        CreateRunCommand command = new CreateRunCommand(
                request.projectId(),
                targetBranch,
                request.flowCanonicalName(),
                request.featureRequest(),
                "run_console",
                aiSessionMode,
                publishMode,
                request.gateMode(),
                request.workBranch(),
                request.prCommitStrategy(),
                request.env(),
                request.outboundHooks() == null ? java.util.List.of() : request.outboundHooks().stream()
                        .map(hook -> new ru.hgd.sdlc.application.execution.command.RunOutboundHookEntry(hook.hookId()))
                        .toList(),
                request.debugMode(),
                null,
                null,
                request.repositoryAliases(),
                request.repositoryAliasMapping(),
                request.flowRepositoryAlias(),
                request.repositoryBranchOverrides()
        );
```

- [ ] **Step 5: Run external API tests**

Run:

```bash
cd backend && ./gradlew test --tests "ru.hgd.sdlc.runtime.ExternalRuntimeControllerTest"
```

Expected: `BUILD SUCCESSFUL`.

- [ ] **Step 6: Commit**

```bash
git add backend/src/main/java/ru/hgd/sdlc/adapters/rest/external/ExternalRuntimeController.java backend/src/test/java/ru/hgd/sdlc/runtime/ExternalRuntimeControllerTest.java
git commit -m "feat(external-api): accept multirepo launch fields"
```

---

### Task 5: Add Schedule Frontend Repository Selection

**Files:**
- Modify: `frontend/src/pages/Schedule.jsx`
- Modify: `frontend/src/pages/Schedule.test.jsx`

- [ ] **Step 1: Write failing frontend test**

Add to `Schedule.test.jsx`:

```jsx
it('sends repository selection when creating a schedule', async () => {
  const user = userEvent.setup();
  let schedulePayload = null;
  apiRequest.mockImplementation(async (path, options) => {
    if (path === '/projects') {
      return [{
        id: 'project-1',
        name: 'Roadmap',
        status: 'active',
        default_branch: 'main',
        repositories: [
          { alias: 'main', repo_url: 'git@example.com:main.git', default_branch: 'main' },
          { alias: 'api', repo_url: 'git@example.com:api.git', default_branch: 'develop' },
        ],
      }];
    }
    if (path === '/flows') {
      return [{
        flow_id: 'flow-1',
        canonical_name: 'nightly-sync@1.0',
        status: 'published',
        lifecycle_status: 'active',
        coding_agent: 'qwen',
        multirepository: false,
      }];
    }
    if (path === '/flows/flow-1') {
      return {
        flow_id: 'flow-1',
        canonical_name: 'nightly-sync@1.0',
        flow_yaml: 'id: nightly-sync\nversion: "1.0"\ncanonical_name: nightly-sync@1.0\nstart_node_id: done\nnodes:\n  - id: done\n    type: terminal\n',
        multirepository: false,
      };
    }
    if (path === '/run-schedules' && options?.method === 'POST') {
      schedulePayload = JSON.parse(options.body);
      return { id: 'schedule-1' };
    }
    if (path === '/run-schedules') {
      return [];
    }
    if (path === '/settings/runtime') {
      return { coding_agent: 'qwen' };
    }
    if (path === '/settings/publish-modes?context=schedule') {
      return { options: [{ code: 'local', label: 'Local', enabled: true }] };
    }
    throw new Error(`Unexpected API path: ${path}`);
  });

  renderPage();

  await screen.findByText('New schedule');
  await user.click(screen.getByText('New schedule'));
  await user.click(screen.getByLabelText('Flow'));
  await user.click(await screen.findByText('nightly-sync@1.0'));
  await user.click(screen.getByLabelText('Repositories to be used for this schedule'));
  await user.click(await screen.findByText(/api/));
  await user.type(screen.getByLabelText('Feature request'), 'Run nightly sync');
  await user.type(screen.getByLabelText('Cron expression'), '0 */30 * * * *');
  await user.click(screen.getByText('Create'));

  expect(schedulePayload.repository_aliases).toEqual(['api']);
  expect(schedulePayload.flow_repository_alias).toEqual('api');
});
```

- [ ] **Step 2: Run the frontend test to verify it fails**

Run:

```bash
cd frontend && npm run test -- Schedule.test.jsx
```

Expected: FAIL because `Schedule.jsx` has no repository controls and does not send repository fields.

- [ ] **Step 3: Import repository launch utilities**

In `frontend/src/pages/Schedule.jsx`, add:

```jsx
import {
  buildRepositoryLaunchPayload,
  defaultRepositoryAliasesForFlow,
  isMultirepositoryFlow,
  projectRepositories,
  repositoryAliasOptions,
} from '../utils/repositoryLaunch.js';
import {
  buildRepositoryAliasMapping,
  buildRepositoryMappingState,
  extractFlowRepositoryAliases,
} from '../utils/flowRepositoryAliases.js';
```

If `defaultRepositoryAliasesForFlow` is not exported from `repositoryLaunch.js`, export the existing helper from `RunLaunch.jsx` logic:

```js
export function defaultRepositoryAliasesForFlow(project, flowDetails) {
  const aliases = repositoryAliases(project);
  if (aliases.length === 0) {
    return [];
  }
  if (isMultirepositoryFlow(flowDetails)) {
    const flowAliases = extractFlowRepositoryAliases(flowDetails);
    return flowAliases.length > 0 ? aliases.slice(0, flowAliases.length) : aliases;
  }
  return [aliases[0]];
}
```

- [ ] **Step 4: Add schedule state**

In `Schedule.jsx`, add state near the existing `useState` calls:

```jsx
  const [flowDetails, setFlowDetails] = useState(null);
  const [repositoryAliasMapping, setRepositoryAliasMapping] = useState({});
```

- [ ] **Step 5: Set default repository fields when project or flow changes**

After loading flow details, set repository defaults:

```jsx
        setFlowDetails(flowDetails);
        const project = projectById.get(form.getFieldValue('project_id'));
        const defaultAliases = defaultRepositoryAliasesForFlow(project, flowDetails);
        form.setFieldValue('repository_aliases', defaultAliases);
        form.setFieldValue('flow_repository_alias', defaultAliases[0]);
        setRepositoryAliasMapping(buildRepositoryAliasMapping({
          flowAliases: extractFlowRepositoryAliases(flowDetails),
          selectedAliases: defaultAliases,
        }) || {});
```

When `selectedFlowId` is cleared, also reset:

```jsx
      setFlowDetails(null);
      setRepositoryAliasMapping({});
      form.setFieldValue('repository_aliases', []);
      form.setFieldValue('flow_repository_alias', undefined);
```

- [ ] **Step 6: Add repository controls to the modal**

Inside the form grid after `Project`, add:

```jsx
            <Form.Item
              name="repository_aliases"
              label="Repositories to be used for this schedule"
              rules={[{ required: true, message: 'Select repositories' }]}
            >
              <Select
                mode={projectRepositories(projectById.get(selectedProjectId)).length > 1 ? 'multiple' : undefined}
                options={repositoryAliasOptions(projectById.get(selectedProjectId))}
                onChange={(aliases) => {
                  const nextAliases = Array.isArray(aliases) ? aliases : (aliases ? [aliases] : []);
                  form.setFieldValue('repository_aliases', nextAliases);
                  if (!nextAliases.includes(form.getFieldValue('flow_repository_alias'))) {
                    form.setFieldValue('flow_repository_alias', nextAliases[0]);
                  }
                  setRepositoryAliasMapping(buildRepositoryAliasMapping({
                    flowAliases: extractFlowRepositoryAliases(flowDetails),
                    selectedAliases: nextAliases,
                  }) || {});
                }}
              />
            </Form.Item>

            {!isMultirepositoryFlow(flowDetails) && (
              <Form.Item name="flow_repository_alias" hidden>
                <Input />
              </Form.Item>
            )}
```

For multirepository flows, add a compact mapping section below the grid:

```jsx
          {isMultirepositoryFlow(flowDetails) && (
            <Card size="small" title="Repository mapping" style={{ marginTop: 8 }}>
              {extractFlowRepositoryAliases(flowDetails).map((flowAlias) => (
                <Form.Item key={flowAlias} label={`Flow alias '${flowAlias}'`}>
                  <Select
                    value={repositoryAliasMapping[flowAlias]}
                    options={repositoryAliasOptions(projectById.get(selectedProjectId))}
                    onChange={(projectAlias) => setRepositoryAliasMapping((current) => ({
                      ...current,
                      [flowAlias]: projectAlias,
                    }))}
                  />
                </Form.Item>
              ))}
            </Card>
          )}
```

- [ ] **Step 7: Include repository fields in submit payload**

Before building `payload`, compute:

```jsx
      const project = projectById.get(values.project_id);
      const repositoryPayload = buildRepositoryLaunchPayload({
        flow: flowDetails,
        project,
        aliases: values.repository_aliases,
        repositoryAliasMapping,
        flowRepositoryAlias: values.flow_repository_alias,
      });
```

Add to payload:

```jsx
        ...repositoryPayload,
```

For branch overrides, add the form field and payload only if branch override controls are introduced in the same task:

```jsx
        repository_branch_overrides: Object.fromEntries(Object.entries(values.repository_branch_overrides || {})
          .map(([alias, branch]) => [alias, String(branch || '').trim()])
          .filter(([, branch]) => branch)),
```

- [ ] **Step 8: Preserve repository fields when editing**

In `openEditDialog`, set:

```jsx
      repository_aliases: row.repository_aliases || [],
      repository_alias_mapping: row.repository_alias_mapping || {},
      flow_repository_alias: row.flow_repository_alias || undefined,
      repository_branch_overrides: row.repository_branch_overrides || {},
```

Also call:

```jsx
    setRepositoryAliasMapping(row.repository_alias_mapping || {});
```

- [ ] **Step 9: Run frontend test**

Run:

```bash
cd frontend && npm run test -- Schedule.test.jsx
```

Expected: `PASS`.

- [ ] **Step 10: Run frontend build**

Run:

```bash
cd frontend && npm run build
```

Expected: production build succeeds.

- [ ] **Step 11: Commit**

```bash
git add frontend/src/pages/Schedule.jsx frontend/src/pages/Schedule.test.jsx frontend/src/utils/repositoryLaunch.js
git commit -m "ui(schedule): configure repositories for scheduled runs"
```

---

### Task 6: Rename Schedule Dispatcher Properties With Legacy Fallback

**Files:**
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunScheduleDispatchJob.java`
- Modify: `backend/src/main/resources/application.yml`

- [ ] **Step 1: Update scheduled annotation**

Change:

```java
    @Scheduled(
            fixedDelayString = "${runtime.schedule.dispatch-interval-ms:15000}",
            initialDelayString = "${runtime.schedule.dispatch-initial-delay-ms:10000}"
    )
```

To:

```java
    @Scheduled(
            fixedDelayString = "${runtime.scheduler.run-schedules.dispatch-interval-ms:${runtime.schedule.dispatch-interval-ms:15000}}",
            initialDelayString = "${runtime.scheduler.run-schedules.dispatch-initial-delay-ms:${runtime.schedule.dispatch-initial-delay-ms:10000}}"
    )
```

- [ ] **Step 2: Document defaults in `application.yml`**

Under `runtime:`, add:

```yaml
  scheduler:
    run-schedules:
      dispatch-interval-ms: ${RUN_SCHEDULE_DISPATCH_INTERVAL_MS:15000}
      dispatch-initial-delay-ms: ${RUN_SCHEDULE_DISPATCH_INITIAL_DELAY_MS:10000}
```

- [ ] **Step 3: Run compilation**

Run:

```bash
cd backend && ./gradlew compileJava
```

Expected: `BUILD SUCCESSFUL`.

- [ ] **Step 4: Commit**

```bash
git add backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunScheduleDispatchJob.java backend/src/main/resources/application.yml
git commit -m "chore(schedule): rename dispatcher properties"
```

---

### Task 7: Final Verification

**Files:**
- All files changed in Tasks 1-6.

- [ ] **Step 1: Run focused backend tests**

Run:

```bash
cd backend && ./gradlew test --tests "ru.hgd.sdlc.runtime.RunScheduleControllerTest" --tests "ru.hgd.sdlc.runtime.RunScheduleRuntimeIntegrationTest" --tests "ru.hgd.sdlc.runtime.ExternalRuntimeControllerTest" --tests "ru.hgd.sdlc.adapters.rest.runtime.RuntimeRestMapperTest"
```

Expected: `BUILD SUCCESSFUL`.

- [ ] **Step 2: Run full backend tests**

Run:

```bash
cd backend && ./gradlew test
```

Expected: `BUILD SUCCESSFUL`.

- [ ] **Step 3: Run frontend build**

Run:

```bash
cd frontend && npm run build
```

Expected: Vite build succeeds.

- [ ] **Step 4: Search for stale schedule launch paths**

Run:

```bash
rg -n "new CreateRunCommand\\(|repository_aliases|repository_alias_mapping|flow_repository_alias|repository_branch_overrides|runtime\\.schedule\\.dispatch" backend/src/main/java frontend/src
```

Expected:
- `RunScheduleService` uses the full `CreateRunCommand` constructor with repository fields.
- `ExternalRuntimeController` uses the full `CreateRunCommand` constructor with repository fields.
- `RuntimeRestMapper` remains unchanged and still maps manual launch fields.
- `runtime.schedule.dispatch` appears only as a legacy fallback inside `RunScheduleDispatchJob`.

- [ ] **Step 5: Commit final test adjustments**

If Task 7 required test-only fixes, commit them:

```bash
git add backend/src/test/java frontend/src
git commit -m "test(runtime): verify multirepo schedule contracts"
```

---

## Compatibility Rules

- Existing schedule rows with `repository_aliases_json IS NULL` launch through the current fallback path.
- Empty `repository_aliases` means "let `RunLifecycleService` apply its existing default selection behavior".
- `target_branch` remains in `run_schedules` as a legacy mirror and fallback branch.
- New clients should prefer per-repository `repository_branch_overrides` over relying on the schedule-level `target_branch`.
- External API keeps `target_branch` for backwards compatibility and accepts repository fields as optional additions.

## Acceptance Criteria

- `POST /api/run-schedules` accepts and returns `repository_aliases`, `repository_alias_mapping`, `flow_repository_alias`, and `repository_branch_overrides`.
- `PATCH /api/run-schedules/{id}` updates those same fields.
- Triggered and cron-dispatched schedules create `run_repositories` snapshots for selected aliases.
- `POST /api/external/v1/runs/launch` accepts the same repository fields as `POST /api/runs`.
- Schedule UI can configure repository aliases for a multirepository project.
- Old schedule rows continue to launch.
- `runtime.scheduler.run-schedules.*` works, while `runtime.schedule.*` remains a fallback.
