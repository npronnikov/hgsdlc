# SCM Provider-Only Publish Validation Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Make SCM provider records and `scm_provider_id` references the only source of SCM credentials for publish-mode availability, runs, schedules, and catalog publication.

**Architecture:** Add project identity to publish-mode queries and centralize provider capability checks in `ScmProviderUsageService`. Run and schedule mutations enforce the same checks, while run and catalog publication paths resolve credentials directly from the referenced `ScmProviderConfig`. Remove legacy global SCM credential fields from active settings contracts without deleting existing database rows.

**Tech Stack:** Java 21, Spring Boot, JUnit 5, Mockito, React 18, Ant Design, Vitest, Testing Library.

## Global Constraints

- Do not read or write `catalog.scm.provider`, `catalog.scm.api_base_url`, or `catalog.scm.api_token` at runtime.
- Do not automatically migrate or delete legacy settings rows.
- Project operations resolve credentials through `projects.scm_provider_id`.
- Catalog operations resolve credentials through `catalog.scm.provider_id`.
- Preserve local Git identity and unrelated SSH/certificate settings.
- Write each regression test before its implementation and observe the expected failure.

---

### Task 1: Project-aware publish-mode capabilities

**Files:**
- Create: `backend/src/main/java/ru/hgd/sdlc/application/settings/PublishModeAvailabilityService.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/settings/ScmProviderUsageService.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/settings/query/ListPublishModesQuery.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/settings/SettingsService.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/adapters/rest/settings/SettingsRestMapper.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/adapters/rest/settings/SettingsController.java`
- Modify: `frontend/src/hooks/usePublishModes.js`
- Modify: `frontend/src/pages/RunLaunch.jsx`
- Modify: `frontend/src/pages/Schedule.jsx`
- Test: `backend/src/test/java/ru/hgd/sdlc/application/settings/PublishModeAvailabilityServiceTest.java`
- Test: `backend/src/test/java/ru/hgd/sdlc/adapters/rest/settings/SettingsControllerTest.java`
- Test: `frontend/src/pages/RunLaunch.test.jsx`
- Test: `frontend/src/pages/Schedule.test.jsx`

**Interfaces:**
- Produces: `boolean ScmProviderUsageService.isPrPublishingAvailable(Project project)`.
- Produces: `List<SettingsService.PublishModeOption> PublishModeAvailabilityService.list(String context, UUID projectId)`.
- Produces: `ListPublishModesQuery(String context, UUID projectId)`.
- Produces: `usePublishModes(context, projectId)`.

- [ ] **Step 1: Add failing backend capability tests**

Create tests proving that a project whose provider has a nonblank API URL and token enables PR, an incomplete provider disables it, and debug returns only local. Do not populate any legacy system settings.

```java
List<SettingsService.PublishModeOption> options = service.list("run_launch", projectId);
assertTrue(options.stream().anyMatch(option -> option.code().equals("pr") && option.enabled()));
```

- [ ] **Step 2: Run the backend test and verify RED**

Run: `cd backend && ./gradlew test --tests "ru.hgd.sdlc.application.settings.PublishModeAvailabilityServiceTest"`

Expected: compilation failure because `PublishModeAvailabilityService` and the new method do not exist.

- [ ] **Step 3: Implement the availability service and project-aware query**

Use this behavior:

```java
public List<SettingsService.PublishModeOption> list(String contextRaw, UUID projectId) {
    String context = contextRaw == null ? "" : contextRaw.trim().toLowerCase(Locale.ROOT);
    if ("debug".equals(context)) {
        return List.of(option(RunPublishMode.LOCAL, true));
    }
    Project project = projectId == null ? null : projectRepository.findById(projectId).orElse(null);
    return List.of(
            option(RunPublishMode.BRANCH, true),
            option(RunPublishMode.DIRECT_PUSH, true),
            option(RunPublishMode.PR, scmProviderUsageService.isPrPublishingAvailable(project))
    );
}
```

Change the REST endpoint to accept optional `project_id` and pass it through the mapper and query object. Remove publish-mode calculation from `RuntimeSettingsAssembler`.

- [ ] **Step 4: Add failing frontend request/selection tests**

Update API mocks to expect:

```javascript
'/settings/publish-modes?context=run_launch&project_id=project-1'
```

Add a test whose response enables PR, select PR, and assert the launch button remains enabled after all required launch fields are filled. Add a project-change test proving an incomplete provider response disables PR and selects the first enabled mode.

- [ ] **Step 5: Run the frontend tests and verify RED**

Run: `cd frontend && npm test -- --run src/pages/RunLaunch.test.jsx src/pages/Schedule.test.jsx`

Expected: request mismatch because `project_id` is not yet sent.

- [ ] **Step 6: Implement the project-aware hook and page calls**

```javascript
export function usePublishModes(context, projectId) {
  const [publishModeOptions, setPublishModeOptions] = useState([]);
  useEffect(() => {
    const projectQuery = projectId ? `&project_id=${encodeURIComponent(projectId)}` : '';
    apiRequest(`/settings/publish-modes?context=${encodeURIComponent(context || '')}${projectQuery}`)
      .then((response) => setPublishModeOptions(normalizePublishModeOptions(response?.options)))
      .catch(() => setPublishModeOptions([]));
  }, [context, projectId]);
  return publishModeOptions;
}
```

Pass `projectIdValue` from Run Launch and `selectedProjectId` from Schedule. Preserve the existing first-enabled-mode fallback.

- [ ] **Step 7: Run targeted backend and frontend tests and verify GREEN**

Run the commands from Steps 2 and 5. Expected: PASS.

- [ ] **Step 8: Commit**

```bash
git add backend/src/main/java/ru/hgd/sdlc/application/settings backend/src/main/java/ru/hgd/sdlc/adapters/rest/settings frontend/src/hooks/usePublishModes.js frontend/src/pages/RunLaunch.jsx frontend/src/pages/Schedule.jsx backend/src/test frontend/src/pages/RunLaunch.test.jsx frontend/src/pages/Schedule.test.jsx
git commit -m "fix(publish-mode): use project scm provider availability"
```

### Task 2: Provider-first run and schedule validation

**Files:**
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/support/CreateRunValidator.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunLifecycleService.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunScheduleService.java`
- Test: `backend/src/test/java/ru/hgd/sdlc/application/settings/ScmProviderUsageServiceTest.java`
- Test: `backend/src/test/java/ru/hgd/sdlc/runtime/application/RunScheduleServiceTest.java`
- Test: `backend/src/test/java/ru/hgd/sdlc/runtime/application/RunLifecycleServiceTest.java`

**Interfaces:**
- Consumes: `ScmProviderUsageService.isPrPublishingAvailable(Project)` from Task 1.
- Produces: `ScmProviderConfig ScmProviderUsageService.validateProjectPublishMode(Project, RunPublishMode)`.

- [ ] **Step 1: Add failing validation tests**

Add tests proving PR validation succeeds with only a complete project provider, fails with an incomplete provider, and schedule create/update validate the command's project provider.

```java
assertDoesNotThrow(() -> service.validateProjectPublishMode(project(providerId), RunPublishMode.PR));
```

- [ ] **Step 2: Run tests and verify RED**

Run: `cd backend && ./gradlew test --tests "ru.hgd.sdlc.application.settings.ScmProviderUsageServiceTest" --tests "ru.hgd.sdlc.runtime.application.RunScheduleServiceTest"`

Expected: missing method or missing schedule dependency verification.

- [ ] **Step 3: Remove legacy validation and validate through the project provider**

Remove `SettingsService` from `CreateRunValidator` and delete `validatePublishModeAvailability`. Remove its calls from run lifecycle and schedule code.

Add a focused provider validation method:

```java
public ScmProviderConfig validateProjectPublishMode(Project project, RunPublishMode publishMode) {
    if (project == null || project.getScmProviderId() == null) {
        throw new ValidationException("SCM provider must be selected for project before launching a run");
    }
    ScmProviderConfig provider = scmProviderConfigService.getRequired(project.getScmProviderId());
    if (publishMode == RunPublishMode.PR && !hasPrCredentials(provider)) {
        throw new ValidationException("API base URL and API token are required for PR publishing");
    }
    return provider;
}
```

Have `validateProjectRun` call this method before repository authentication checks. Inject `ProjectRepository` and `ScmProviderUsageService` into `RunScheduleService`; resolve `command.projectId()` and validate before saving.

- [ ] **Step 4: Run targeted tests and verify GREEN**

Run the command from Step 2 plus `RunLifecycleServiceTest`. Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add backend/src/main/java/ru/hgd/sdlc/application/execution backend/src/main/java/ru/hgd/sdlc/application/settings/ScmProviderUsageService.java backend/src/test
git commit -m "fix(runtime): validate publishing through project provider"
```

### Task 3: Provider credentials for every run push path

**Files:**
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunPublishService.java`
- Test: `backend/src/test/java/ru/hgd/sdlc/runtime/application/RunPublishServiceTest.java`

**Interfaces:**
- Consumes: existing `resolveRunScmProvider(RunEntity)`.

- [ ] **Step 1: Add a failing HTTPS push test**

Configure the project provider with `provider-user` and `provider-token`, configure different values in mocked runtime settings, execute the push path, and assert the process command contains the Basic-auth header built from provider credentials only.

- [ ] **Step 2: Run the test and verify RED**

Run: `cd backend && ./gradlew test --tests "ru.hgd.sdlc.runtime.application.RunPublishServiceTest"`

Expected: assertion failure because `buildPushCommand` reads runtime settings.

- [ ] **Step 3: Resolve push authentication from the run provider**

Replace the runtime settings credential lookup in `buildPushCommand` with:

```java
ScmProviderConfig provider = resolveRunScmProvider(run);
String token = TextUtil.trimToNull(provider.getApiToken());
String username = TextUtil.trimToNull(provider.getUsername());
```

Keep the existing default push username when the provider username is blank.

- [ ] **Step 4: Run the test and verify GREEN**

Run the command from Step 2. Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunPublishService.java backend/src/test/java/ru/hgd/sdlc/runtime/application/RunPublishServiceTest.java
git commit -m "fix(runtime): use project provider for push auth"
```

### Task 4: Provider-only catalog publication and PR polling

**Files:**
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/publication/PublicationPipeline.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/publication/PublicationPrPollService.java`
- Test: `backend/src/test/java/ru/hgd/sdlc/application/publication/PublicationPipelineTest.java`
- Test: `backend/src/test/java/ru/hgd/sdlc/application/publication/PublicationPrPollServiceTest.java`

**Interfaces:**
- Consumes: `RuntimeSettings.catalogScmProviderId()`.
- Consumes: `ScmProviderConfigService.getRequired(UUID)`.

- [ ] **Step 1: Add failing catalog provider tests**

Prove that publication and polling use the provider record selected by `catalogScmProviderId`, ignore different legacy runtime credential values, and report a validation error when the provider ID is absent.

- [ ] **Step 2: Run tests and verify RED**

Run: `cd backend && ./gradlew test --tests "ru.hgd.sdlc.application.publication.PublicationPipelineTest" --tests "ru.hgd.sdlc.application.publication.PublicationPrPollServiceTest"`

Expected: polling uses runtime credentials and publication permits legacy fallback.

- [ ] **Step 3: Remove catalog fallback reads**

In `PublicationPipeline.loadCatalogGitSettings`, require the ID before resolving credentials:

```java
UUID providerId = settings.catalogScmProviderId();
if (providerId == null) {
    throw new ValidationException("catalog_scm_provider_id is required for catalog publication");
}
ScmProviderConfig provider = scmProviderConfigService.getRequired(providerId);
```

Inject `ScmProviderConfigService` into `PublicationPrPollService` and resolve provider type, URL, username, and token from the catalog provider record.

- [ ] **Step 4: Run tests and verify GREEN**

Run the command from Step 2. Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add backend/src/main/java/ru/hgd/sdlc/application/publication backend/src/test/java/ru/hgd/sdlc/application/publication
git commit -m "fix(catalog): use selected scm provider credentials"
```

### Task 5: Remove active legacy SCM settings contracts

**Files:**
- Delete: `backend/src/main/java/ru/hgd/sdlc/application/settings/initialize/LegacyGitPasswordMigration.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/settings/SettingsService.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/settings/RuntimeSettingsAssembler.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/settings/SystemSettingStore.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/settings/command/UpdateCatalogSettingsCommand.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/adapters/rest/settings/SettingsController.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/adapters/rest/settings/SettingsRestMapper.java`
- Modify: `frontend/src/pages/Settings.jsx`
- Test: `backend/src/test/java/ru/hgd/sdlc/application/settings/SettingsServiceTest.java`
- Test: `backend/src/test/java/ru/hgd/sdlc/adapters/rest/settings/SettingsControllerTest.java`
- Test: `frontend/src/pages/Settings.bitbucket.test.jsx`
- Test: `frontend/src/pages/Settings.readonly.test.jsx`

**Interfaces:**
- Preserves: `RuntimeSettings.catalogScmProviderId()`.
- Removes: `RuntimeSettings.scmProvider()`, `scmApiBaseUrl()`, `scmApiToken()`, and global Git credential accessors replaced by provider records.

- [ ] **Step 1: Add failing contract tests**

Assert `/api/settings/runtime` does not contain `scm_provider`, `scm_api_base_url`, or `scm_api_token`, while it still contains `catalog_scm_provider_id`. Assert catalog updates persist only the provider ID and do not upsert old SCM credential keys.

- [ ] **Step 2: Run tests and verify RED**

Run: `cd backend && ./gradlew test --tests "ru.hgd.sdlc.adapters.rest.settings.SettingsControllerTest" --tests "ru.hgd.sdlc.application.settings.SettingsServiceTest"`

Expected: legacy response properties are still present.

- [ ] **Step 3: Remove legacy fields and persistence**

Remove legacy SCM credential parameters and record components through the REST request, mapper, command, service, assembler, and runtime response. Delete unused global getters/constants and the startup migration. Remove corresponding frontend initial state fields; keep provider-editor fields because they belong to `scm_providers` CRUD.

- [ ] **Step 4: Scan for forbidden runtime references**

Run:

```bash
rg -n "CATALOG_SCM_(PROVIDER|API_BASE_URL|API_TOKEN)_KEY|getCatalogScm|settings\.(scmProvider|scmApiBaseUrl|scmApiToken)" backend/src/main/java
```

Expected: no output. References to `CATALOG_SCM_PROVIDER_ID_KEY` and provider entity properties remain valid.

- [ ] **Step 5: Run targeted settings tests and verify GREEN**

Run backend tests from Step 2 and frontend Settings component tests. Expected: PASS.

- [ ] **Step 6: Commit**

```bash
git add backend/src/main backend/src/test frontend/src/pages/Settings.jsx frontend/src/pages/Settings.*.test.jsx
git commit -m "refactor(settings): remove legacy scm credential source"
```

### Task 6: Full verification

**Files:**
- Verify only; no intended production changes.

**Interfaces:**
- Consumes all prior task deliverables.

- [ ] **Step 1: Run focused frontend tests**

Run: `cd frontend && npm test -- --run src/pages/RunLaunch.test.jsx src/pages/Schedule.test.jsx src/pages/Settings.bitbucket.test.jsx src/pages/Settings.readonly.test.jsx`

Expected: PASS with no unhandled errors.

- [ ] **Step 2: Run full backend test suite**

Run: `cd backend && ./gradlew test`

Expected: BUILD SUCCESSFUL.

- [ ] **Step 3: Run frontend production build**

Run: `cd frontend && npm run build`

Expected: successful Vite build.

- [ ] **Step 4: Verify scope and working tree**

Run: `git diff --check` and `git status --short`.

Expected: no whitespace errors; only task files plus pre-existing user files are changed.
