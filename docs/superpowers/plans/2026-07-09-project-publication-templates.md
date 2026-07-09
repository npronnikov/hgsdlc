# Project Publication Templates Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Add per-project publication commit and PR templates, editable from a new project settings route, stored as backend markdown files, and rendered with strict FreeMarker over `run + env + step`.

**Architecture:** Keep project metadata in the existing `projects` table and store template overrides in backend-managed `.md` files under the runtime workspace settings area. Publication rendering will use the existing strict `InstructionTemplateRenderer` and `StepContextResolver`; no `runs.task_ref` or other publication-specific run fields are introduced.

**Tech Stack:** Java 21, Spring Boot, JUnit 5, Mockito, React + Vite, Ant Design, Monaco Editor, FreeMarker.

## File Map

- `backend/src/main/resources/runtime/publish-commit-message-template.md` — default commit message template in FreeMarker syntax.
- `backend/src/main/resources/runtime/publish-pr-title-template.md` — new default PR title template in FreeMarker syntax.
- `backend/src/main/resources/runtime/publish-pr-body-template.md` — default PR body template in FreeMarker syntax.
- `backend/src/main/java/ru/hgd/sdlc/application/project/ProjectPublicationTemplateService.java` — application service for loading, saving, validating, and resolving project templates.
- `backend/src/main/java/ru/hgd/sdlc/application/project/ProjectPublicationTemplateStore.java` — file-backed store for project override `.md` files.
- `backend/src/main/java/ru/hgd/sdlc/application/project/result/ProjectPublicationTemplatesResult.java` — read model returned to REST and publish code.
- `backend/src/main/java/ru/hgd/sdlc/adapters/rest/project/ProjectController.java` — `GET/PUT /api/projects/{projectId}/publication-templates`.
- `backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunPublishService.java` — render commit message, PR title, and PR body through project templates and FreeMarker.
- `frontend/src/pages/Projects.jsx` — add project card dropdown item `Project Settings`.
- `frontend/src/pages/ProjectSettings.jsx` — new page matching `#/settings` layout with `Commit message templates` section.
- `frontend/src/App.jsx` and `frontend/src/components/AppShell.jsx` — route and title for `#/projects/:projectId/settings`.
- `frontend/src/styles.css` — small layout rules only if existing `.settings-*` classes are not enough.

## Architectural Decisions

- Store only project overrides as files: `workspace_root/.hgsdlc/project-settings/{projectId}/publication-templates/publish-commit-message.md`, `publish-pr-title.md`, and `publish-pr-body.md`. Defaults remain classpath resources. This satisfies file-backed storage without adding DB columns or a migration.
- The REST response always returns effective template values plus `*_is_default` flags. The UI can show defaults and save explicit overrides without needing to know filesystem paths.
- Template validation on save checks FreeMarker syntax only. Runtime rendering remains strict, so arbitrary explicit `step.<node_id>.<field>` references can be saved and missing real values fail publication as the design requires.
- `StepContextResolver` remains the source of `step + run + env`. `RunPublishService` parses `run.flowSnapshotJson` into `FlowModel` and asks the resolver for the publication model.
- PR title becomes a first-class template. The current hard-coded title becomes `publish-pr-title-template.md` with `${run.id}` and `${run.flow}`.

## Global Constraints

- Do not add `task_ref`, `ticket`, `jira`, or similar fields to `RunEntity`.
- Do not change checkpoint, handoff, snapshot, or non-publication commit behavior.
- Preserve current behavior for projects with no override files.
- Render publication templates with FreeMarker, not string `.replace(...)`.
- Missing variables must fail publication with a clear error code and message.
- Project publication template settings are editable by all current project editors except product owners. `PRODUCT_OWNER` users must not see the `Project Settings` item in `#/projects` and must be rejected by the backend if they call the endpoint directly. Platform operators still have access even if their account also has a team role.

---

### Task 1: Default Markdown Templates And Renderer Contract

**Files:**
- Rename: `backend/src/main/resources/runtime/publish-commit-message-template.txt` to `backend/src/main/resources/runtime/publish-commit-message-template.md`
- Modify: `backend/src/main/resources/runtime/publish-pr-body-template.md`
- Create: `backend/src/main/resources/runtime/publish-pr-title-template.md`
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/service/InstructionTemplateRenderer.java`
- Modify: `backend/src/test/java/ru/hgd/sdlc/runtime/application/service/InstructionTemplateRendererTest.java`

- [ ] **Step 1: Write failing renderer tests**

Add tests that prove the renderer can be reused outside instructions while preserving strict FreeMarker behavior:

```java
@Test
void renderTemplateUsesFreemarkerModel() {
    String rendered = renderer.renderTemplate(
            "publication",
            "Run ${run.id} ticket ${step.ai_clarify.ticket}",
            Map.of(
                    "run", Map.of("id", "run-1"),
                    "step", Map.of("ai_clarify", Map.of("ticket", "HG-42"))
            )
    );

    assertEquals("Run run-1 ticket HG-42", rendered);
}

@Test
void renderTemplateFailsOnMissingPublicationVariable() {
    InstructionTemplateRenderer.TemplateRenderException ex = assertThrows(
            InstructionTemplateRenderer.TemplateRenderException.class,
            () -> renderer.renderTemplate("publication", "${step.ai_clarify.ticket}", Map.of("step", Map.of()))
    );

    assertEquals("TEMPLATE_VAR_UNRESOLVED", ex.getErrorCode());
}

@Test
void validateTemplateSyntaxDoesNotRequireModelValues() {
    assertDoesNotThrow(() -> renderer.validateTemplateSyntax(
            "publication",
            "${step.custom_node.custom_field}: ${run.flow}"
    ));
}
```

- [ ] **Step 2: Run tests and verify they fail**

Run:
`cd backend && ./gradlew test --tests "ru.hgd.sdlc.runtime.application.service.InstructionTemplateRendererTest"`

Expected: fail because `renderTemplate(String, String, Map<String,Object>)` and `validateTemplateSyntax(String, String)` do not exist yet.

- [ ] **Step 3: Add the reusable renderer method**

Keep `renderInstruction` as a compatibility wrapper:

```java
public String renderInstruction(String instruction, Map<String, Object> model) {
    if (!hasTemplateSyntax(instruction)) {
        return instruction;
    }
    return renderTemplate(TEMPLATE_NAME, instruction, model);
}

public String renderTemplate(String templateName, String templateText, Map<String, Object> model) {
    try {
        Template template = new Template(templateName, templateText == null ? "" : templateText, configuration);
        StringWriter writer = new StringWriter();
        template.process(model == null ? Map.of() : model, writer);
        return writer.toString();
    } catch (ParseException ex) {
        throw new TemplateRenderException("TEMPLATE_SYNTAX_ERROR", "Instruction template syntax error: " + simplify(ex.getMessage()), ex);
    } catch (InvalidReferenceException ex) {
        throw new TemplateRenderException("TEMPLATE_VAR_UNRESOLVED", "Instruction template variable is unresolved: " + simplify(ex.getMessageWithoutStackTop()), ex);
    } catch (TemplateException | IOException ex) {
        throw new TemplateRenderException("TEMPLATE_SYNTAX_ERROR", "Instruction template rendering failed: " + simplify(ex.getMessage()), ex);
    }
}

public void validateTemplateSyntax(String templateName, String templateText) {
    try {
        new Template(templateName, templateText == null ? "" : templateText, configuration);
    } catch (ParseException ex) {
        throw new TemplateRenderException("TEMPLATE_SYNTAX_ERROR", "Instruction template syntax error: " + simplify(ex.getMessage()), ex);
    } catch (IOException ex) {
        throw new TemplateRenderException("TEMPLATE_SYNTAX_ERROR", "Instruction template syntax error: " + simplify(ex.getMessage()), ex);
    }
}
```

- [ ] **Step 4: Convert defaults to FreeMarker markdown files**

Use these exact defaults:

```ftl
Runtime publish: run ${run.id}

Flow: ${run.flow}
Work branch: ${run.work_branch!''}
Target branch: ${run.target_branch}
Initial user request:
${run.feature_request}
```

```ftl
Runtime run ${run.id}: ${run.flow}
```

````ftl
Runtime run ${run.id}: ${run.flow}

### Initial user request
```text
${run.feature_request}
```

### Context
- Work branch: ${run.work_branch!''}
- Target branch: ${run.target_branch}

---
Automated PR created by runtime publishing
````

- [ ] **Step 5: Verify**

Run:
`cd backend && ./gradlew test --tests "ru.hgd.sdlc.runtime.application.service.InstructionTemplateRendererTest"`

Expected: pass.

---

### Task 2: File-Backed Project Template Service

**Files:**
- Create: `backend/src/main/java/ru/hgd/sdlc/application/project/ProjectPublicationTemplateStore.java`
- Create: `backend/src/main/java/ru/hgd/sdlc/application/project/ProjectPublicationTemplateService.java`
- Create: `backend/src/main/java/ru/hgd/sdlc/application/project/result/ProjectPublicationTemplatesResult.java`
- Create: `backend/src/test/java/ru/hgd/sdlc/application/project/ProjectPublicationTemplateServiceTest.java`

- [ ] **Step 1: Write failing service tests**

Cover defaults, overrides, filesystem names, and validation:

```java
@Test
void returnsDefaultsWhenProjectHasNoOverrideFiles() {
    ProjectPublicationTemplatesResult result = service.getTemplates(projectId);

    assertTrue(result.publishCommitMessageIsDefault());
    assertTrue(result.publishPrTitleIsDefault());
    assertTrue(result.publishPrBodyIsDefault());
    assertTrue(result.publishCommitMessageTemplate().contains("${run.id}"));
}

@Test
void savesOverridesAsMarkdownFiles() {
    service.updateTemplates(projectId, new ProjectPublicationTemplateService.UpdateCommand(
            "Commit ${run.id}",
            "Title ${run.id}",
            "Body ${run.feature_request}"
    ));

    assertEquals("Commit ${run.id}", Files.readString(root.resolve(projectId + "/publication-templates/publish-commit-message.md")));
    assertEquals("Title ${run.id}", Files.readString(root.resolve(projectId + "/publication-templates/publish-pr-title.md")));
    assertEquals("Body ${run.feature_request}", Files.readString(root.resolve(projectId + "/publication-templates/publish-pr-body.md")));
}

@Test
void rejectsInvalidFreemarkerSyntaxOnSave() {
    assertThrows(ValidationException.class, () -> service.updateTemplates(projectId,
            new ProjectPublicationTemplateService.UpdateCommand("${run.id", "ok", "ok")));
}
```

- [ ] **Step 2: Run tests and verify they fail**

Run:
`cd backend && ./gradlew test --tests "ru.hgd.sdlc.application.project.ProjectPublicationTemplateServiceTest"`

Expected: fail because the service does not exist.

- [ ] **Step 3: Implement the result and store**

Use fixed filenames and path normalization:

```java
public record ProjectPublicationTemplatesResult(
        UUID projectId,
        String publishCommitMessageTemplate,
        String publishPrTitleTemplate,
        String publishPrBodyTemplate,
        boolean publishCommitMessageIsDefault,
        boolean publishPrTitleIsDefault,
        boolean publishPrBodyIsDefault
) {}
```

```java
Path templateDir(UUID projectId) {
    return root.resolve(projectId.toString()).resolve("publication-templates").normalize();
}
```

The store must create directories with `Files.createDirectories(dir)` and write UTF-8 markdown files with `StandardOpenOption.CREATE`, `TRUNCATE_EXISTING`, and `WRITE`.

- [ ] **Step 4: Implement the service**

Constructor dependencies:

```java
ProjectPublicationTemplateStore store,
InstructionTemplateRenderer renderer,
@Value("classpath:runtime/publish-commit-message-template.md") Resource defaultCommit,
@Value("classpath:runtime/publish-pr-title-template.md") Resource defaultTitle,
@Value("classpath:runtime/publish-pr-body-template.md") Resource defaultBody
```

Expose:

```java
public ProjectPublicationTemplatesResult getTemplates(UUID projectId)
public ProjectPublicationTemplatesResult updateTemplates(UUID projectId, UpdateCommand command)
public ProjectPublicationTemplatesResult resolveEffectiveTemplates(UUID projectId)
public record UpdateCommand(String publishCommitMessageTemplate, String publishPrTitleTemplate, String publishPrBodyTemplate) {}
```

Save-time validation calls `renderer.validateTemplateSyntax(...)` for each template. It must not render against a sample model because valid project templates may reference project-specific nodes such as `${step.release_note.change_request}`.

- [ ] **Step 5: Verify**

Run:
`cd backend && ./gradlew test --tests "ru.hgd.sdlc.application.project.ProjectPublicationTemplateServiceTest"`

Expected: pass.

---

### Task 3: Project Templates REST API

**Files:**
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/authz/AuthorizationService.java`
- Modify: `backend/src/main/java/ru/hgd/sdlc/adapters/rest/project/ProjectController.java`
- Modify: `backend/src/test/java/ru/hgd/sdlc/adapters/rest/project/ProjectControllerTest.java`

- [ ] **Step 1: Write failing controller tests**

Add coverage for GET, PUT, and auth:

```java
@Test
void getPublicationTemplatesReturnsDefaultsForAccessibleProject() throws Exception {
    mockMvc.perform(get("/api/projects/{projectId}/publication-templates", projectId)
            .with(user(adminUser())))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.publish_commit_message_template").value(containsString("${run.id}")))
            .andExpect(jsonPath("$.publish_commit_message_is_default").value(true));
}

@Test
void updatePublicationTemplatesPersistsMarkdownOverrides() throws Exception {
    mockMvc.perform(put("/api/projects/{projectId}/publication-templates", projectId)
            .with(user(adminUser()))
            .contentType(MediaType.APPLICATION_JSON)
            .content("""
                    {
                      "publish_commit_message_template": "Commit ${run.id}",
                      "publish_pr_title_template": "Title ${run.id}",
                      "publish_pr_body_template": "Body ${run.feature_request}"
                    }
                    """))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.publish_commit_message_is_default").value(false));
}

@Test
void productOwnerCannotUpdatePublicationTemplates() throws Exception {
    mockMvc.perform(put("/api/projects/{projectId}/publication-templates", projectId)
            .with(user(productOwnerUser()))
            .contentType(MediaType.APPLICATION_JSON)
            .content("""
                    {
                      "publish_commit_message_template": "Commit ${run.id}",
                      "publish_pr_title_template": "Title ${run.id}",
                      "publish_pr_body_template": "Body ${run.feature_request}"
                    }
                    """))
            .andExpect(status().isForbidden());
}
```

- [ ] **Step 2: Run tests and verify they fail**

Run:
`cd backend && ./gradlew test --tests "ru.hgd.sdlc.adapters.rest.project.ProjectControllerTest"`

Expected: fail with 404 for the new endpoints.

- [ ] **Step 3: Add endpoints and DTOs**

Add a dedicated authorization method in `AuthorizationService`:

```java
public Project requireProjectPublicationTemplateEdit(UUID projectId, User user) {
    Project project = requireProjectEdit(projectId, user);
    if (!isPlatformOperator(user) && user.hasTeamRole(TeamRole.PRODUCT_OWNER)) {
        throw new ForbiddenException("PRODUCT_OWNER cannot edit project publication templates");
    }
    return project;
}
```

Inject `ProjectPublicationTemplateService` into `ProjectController` and add:

```java
@GetMapping("/{projectId}/publication-templates")
public ProjectPublicationTemplatesResponse getPublicationTemplates(@PathVariable UUID projectId, @AuthenticationPrincipal User user) {
    authorizationService.requireProjectView(projectId, user);
    return ProjectPublicationTemplatesResponse.from(templateService.getTemplates(projectId));
}

@PutMapping("/{projectId}/publication-templates")
public ProjectPublicationTemplatesResponse updatePublicationTemplates(
        @PathVariable UUID projectId,
        @RequestBody ProjectPublicationTemplatesRequest request,
        @AuthenticationPrincipal User user
) {
    authorizationService.requireProjectPublicationTemplateEdit(projectId, user);
    return ProjectPublicationTemplatesResponse.from(templateService.updateTemplates(projectId, request.toCommand()));
}
```

DTO JSON properties:

```java
publish_commit_message_template
publish_pr_title_template
publish_pr_body_template
publish_commit_message_is_default
publish_pr_title_is_default
publish_pr_body_is_default
```

- [ ] **Step 4: Verify**

Run:
`cd backend && ./gradlew test --tests "ru.hgd.sdlc.adapters.rest.project.ProjectControllerTest"`

Expected: pass.

---

### Task 4: Publication Rendering Integration

**Files:**
- Modify: `backend/src/main/java/ru/hgd/sdlc/application/execution/service/RunPublishService.java`
- Modify: `backend/src/test/java/ru/hgd/sdlc/runtime/application/RunPublishServiceTest.java`

- [ ] **Step 1: Write failing publish tests**

Add tests for FreeMarker variables and fatal missing variables:

```java
@Test
void finalCommitUsesProjectTemplateWithStepSummary() throws Exception {
    RunEntity run = baseRun(runId, RunPublishMode.LOCAL);
    run.setFlowSnapshotJson("{\"nodes\":[{\"id\":\"ai_clarify\",\"node_kind\":\"ai\"}]}");

    templateService.updateTemplates(run.getProjectId(), new UpdateCommand(
            "${step.ai_clarify.ticket}: ${run.flow}",
            "Title ${run.id}",
            "Body ${run.feature_request}"
    ));

    nodeExecutionRepository.save(succeededSummary(runId, "ai_clarify", "{\"ticket\":\"HG-42\"}"));

    service.publishRun(runId);

    assertTrue(gitOutput(repo, "log", "-1", "--pretty=%B").contains("HG-42: flow@1.0"));
}

@Test
void missingTemplateVariableFailsPublish() {
    templateService.updateTemplates(run.getProjectId(), new UpdateCommand(
            "${step.ai_clarify.ticket}",
            "Title ${run.id}",
            "Body ${run.feature_request}"
    ));

    service.publishRun(runId);

    verify(publishPipelineTxService).markPublishFailed(
            eq(runId),
            eq("commit"),
            eq("TEMPLATE_VAR_UNRESOLVED"),
            contains("unresolved")
    );
}
```

- [ ] **Step 2: Run tests and verify they fail**

Run:
`cd backend && ./gradlew test --tests "ru.hgd.sdlc.runtime.application.RunPublishServiceTest"`

Expected: fail because `RunPublishService` still uses token replacement and hard-coded PR title.

- [ ] **Step 3: Inject template dependencies**

Add constructor dependencies:

```java
ProjectPublicationTemplateService projectPublicationTemplateService,
StepContextResolver stepContextResolver,
ObjectMapper objectMapper,
InstructionTemplateRenderer templateRenderer
```

Update tests' `newService(...)` helper accordingly.

- [ ] **Step 4: Build publication model and render**

Replace token rendering with:

```java
private Map<String, Object> publicationModel(RunEntity run) {
    FlowModel flowModel = parseFlowSnapshot(run);
    Map<String, Object> model = new LinkedHashMap<>(stepContextResolver.resolve(run, flowModel));
    Map<String, Object> runModel = new LinkedHashMap<>((Map<String, Object>) model.getOrDefault("run", Map.of()));
    runModel.put("work_branch", run.getWorkBranch());
    model.put("run", runModel);
    return model;
}

private FlowModel parseFlowSnapshot(RunEntity run) {
    try {
        return objectMapper.readValue(run.getFlowSnapshotJson(), FlowModel.class);
    } catch (Exception ex) {
        throw new PublishException("publish", "FLOW_SNAPSHOT_INVALID", "Failed to parse flow snapshot: " + ex.getMessage());
    }
}
```

Render methods:

```java
private String renderPublishCommitMessage(RunEntity run) {
    var templates = projectPublicationTemplateService.resolveEffectiveTemplates(run.getProjectId());
    return renderPublicationTemplate("publish_commit_message", templates.publishCommitMessageTemplate(), run);
}

private String renderPublishPrTitle(RunEntity run) {
    var templates = projectPublicationTemplateService.resolveEffectiveTemplates(run.getProjectId());
    return renderPublicationTemplate("publish_pr_title", templates.publishPrTitleTemplate(), run);
}

private String renderPublishPrBody(RunEntity run) {
    var templates = projectPublicationTemplateService.resolveEffectiveTemplates(run.getProjectId());
    return renderPublicationTemplate("publish_pr_body", templates.publishPrBodyTemplate(), run);
}
```

Catch `InstructionTemplateRenderer.TemplateRenderException` and convert to `PublishException` with its `errorCode`.

- [ ] **Step 5: Wire PR title**

Change `createOrFindPullRequest(...)` argument:

```java
renderPublishPrTitle(run),
renderPublishPrBody(run)
```

- [ ] **Step 6: Verify**

Run:
`cd backend && ./gradlew test --tests "ru.hgd.sdlc.runtime.application.RunPublishServiceTest"`

Expected: pass.

---

### Task 5: Project Settings Route And Form

**Files:**
- Modify: `frontend/src/pages/Projects.jsx`
- Modify: `frontend/src/auth/roleModel.js`
- Create: `frontend/src/pages/ProjectSettings.jsx`
- Modify: `frontend/src/App.jsx`
- Modify: `frontend/src/components/AppShell.jsx`
- Modify: `frontend/src/styles.css`
- Create: `frontend/src/pages/ProjectSettings.test.jsx`
- Modify: `frontend/src/pages/Projects.teamMember.test.jsx`

- [ ] **Step 1: Write failing frontend tests**

Project card menu:

```jsx
it('opens project settings from the project card menu for team members', async () => {
  authState.user = { roles: ['TEAM_MEMBER'] };
  apiRequest.mockImplementation(async (path) => {
    if (path === '/projects') return [projectFixture];
    if (path === '/teams') return [];
    throw new Error(`Unexpected API call: ${path}`);
  });

  renderPage();
  await user.click(screen.getByRole('button', { name: /more/i }));
  await user.click(screen.getByText('Project Settings'));

  expect(mockNavigate).toHaveBeenCalledWith('/projects/project-1/settings');
});

it('does not show project settings menu item for product owners', async () => {
  authState.user = { roles: ['PRODUCT_OWNER'] };
  apiRequest.mockImplementation(async (path) => {
    if (path === '/projects') return [projectFixture];
    if (path === '/teams') return [];
    throw new Error(`Unexpected API call: ${path}`);
  });

  renderPage();
  await user.click(screen.getByRole('button', { name: /more/i }));

  expect(screen.queryByText('Project Settings')).not.toBeInTheDocument();
});
```

Settings page:

```jsx
it('loads and saves commit message templates', async () => {
  render(
    <MemoryRouter initialEntries={['/projects/project-1/settings']}>
      <ProjectSettings />
    </MemoryRouter>
  );

  await screen.findByText('Commit message templates');
  expect(apiRequest).toHaveBeenCalledWith('/projects/project-1/publication-templates');

  await user.click(screen.getByRole('button', { name: 'Save' }));

  expect(apiRequest).toHaveBeenCalledWith('/projects/project-1/publication-templates', expect.objectContaining({
    method: 'PUT',
  }));
});
```

- [ ] **Step 2: Run tests and verify they fail**

Run:
`cd frontend && npm test -- ProjectSettings.test.jsx Projects.teamMember.test.jsx`

Expected: fail because the route/page/menu item do not exist.

- [ ] **Step 3: Add menu item**

In `frontend/src/auth/roleModel.js`, add:

```jsx
export function canEditProjectSettings(user) {
  return isPlatformOperator(user) || isTeamMember(user);
}
```

In `Projects.jsx`, import `SettingOutlined` and `canEditProjectSettings`, then include the menu item only when allowed:

```jsx
...(canEditProjectSettings(user)
  ? [{ key: 'settings', label: 'Project Settings', icon: <SettingOutlined /> }]
  : []),
```

Handle:

```jsx
if (key === 'settings') {
  navigate(`/projects/${project.id}/settings`);
  return;
}
```

- [ ] **Step 4: Add route and shell title**

In `App.jsx`:

```jsx
<Route path="projects/:projectId/settings" element={<ProjectSettings />} />
```

In `AppShell.jsx`, handle `/projects/:projectId/settings` with title `Project Settings` and menu key `/projects`.

- [ ] **Step 5: Build `ProjectSettings.jsx`**

Use the same visual structure as `Settings.jsx`: `.settings-page`, `.settings-body`, `.settings-subnav`, `.settings-content`, and a left nav with one item:

```jsx
const PROJECT_SETTINGS_SECTIONS = [
  { key: 'Commit message templates', desc: 'Publication commit and pull request templates for this project.' },
];
```

Form fields:

```jsx
publish_commit_message_template
publish_pr_title_template
publish_pr_body_template
```

Use Monaco with `language="markdown"` and helper labels showing available roots: `run`, `env`, and `step.<node_id>.<field>`. Do not autocomplete arbitrary step fields in v1.

- [ ] **Step 6: Save and load**

Load:

```jsx
apiRequest(`/projects/${projectId}/publication-templates`)
```

Save:

```jsx
apiRequest(`/projects/${projectId}/publication-templates`, {
  method: 'PUT',
  body: JSON.stringify(values),
})
```

Show `message.success('Project settings saved')` on success and `message.errorFrom(err, 'Failed to save project settings')` on failure.

- [ ] **Step 7: Verify**

Run:
`cd frontend && npm test -- ProjectSettings.test.jsx Projects.teamMember.test.jsx`

Expected: pass.

---

### Task 6: Final Verification And Regression Coverage

**Files:**
- No new feature files unless earlier tasks expose a gap.
- Update snapshots/baselines only if an intentional route or label change affects them.

- [ ] **Step 1: Backend targeted tests**

Run:
`cd backend && ./gradlew test --tests "ru.hgd.sdlc.application.project.ProjectPublicationTemplateServiceTest" --tests "ru.hgd.sdlc.adapters.rest.project.ProjectControllerTest" --tests "ru.hgd.sdlc.runtime.application.RunPublishServiceTest" --tests "ru.hgd.sdlc.runtime.application.service.InstructionTemplateRendererTest"`

Expected: all pass.

- [ ] **Step 2: Backend full suite**

Run:
`cd backend && ./gradlew test`

Expected: all pass.

- [ ] **Step 3: Frontend build and targeted tests**

Run:
`cd frontend && npm test -- ProjectSettings.test.jsx Projects.teamMember.test.jsx`

Run:
`cd frontend && npm run build`

Expected: tests pass and production build succeeds.

- [ ] **Step 4: Manual smoke**

Start the app stack, then verify:

- `#/projects` card dropdown contains `Project Settings` with a settings icon for non-product-owner users.
- A product owner does not see `Project Settings` in the project card dropdown.
- Selecting it opens `#/projects/{projectId}/settings`.
- Left nav contains only `Commit message templates`.
- Saving templates writes backend markdown overrides.
- A publish run can use `${run.id}`, `${run.target_branch}`, `${env.KEY}`, and `${step.ai_clarify.ticket}` when the referenced step summary exists.
- A publish run fails with a visible template error when `${step.ai_clarify.ticket}` is referenced but absent.

## Risks And Mitigations

| Risk | Probability | Impact | Mitigation |
|------|-------------|--------|------------|
| Template files under `workspace_root` move when `workspace_root` changes | medium | medium | Put files under `workspace_root/.hgsdlc/project-settings` in v1 and document that changing workspace root changes backend runtime storage; if this is unacceptable, add a dedicated `hgsdlc.project-settings-root` property before implementation. |
| Save-time validation cannot know every real `step.*` node field | high | low | Validate FreeMarker syntax only on save, keep runtime rendering strict for actual missing fields, and show clear error text from `TEMPLATE_VAR_UNRESOLVED`. |
| Existing publish tests need constructor updates | high | low | Update `newService(...)` test helper once and keep new dependencies mocked or in-memory. |
| FreeMarker escaping changes current commit/PR text | low | medium | Defaults mirror current text exactly except token syntax; targeted publish tests assert output content. |
| Frontend-only hiding is bypassable | medium | medium | Add `AuthorizationService.requireProjectPublicationTemplateEdit(...)` and use it in the PUT endpoint so product owners are rejected server-side. |

## Critical Points

- Task 2 blocks REST, frontend save, and runtime publish integration.
- Task 4 is the behavioral core: without it the UI can save templates but publication still uses old token replacement.
- Product owner exclusion must be enforced both in `Projects.jsx` and in the backend PUT endpoint.

## Acceptance Criteria

- [ ] `#/projects` project card dropdown includes `Project Settings` with an icon for users allowed to edit project template settings.
- [ ] `PRODUCT_OWNER` users do not see `Project Settings` and receive 403 from direct update calls.
- [ ] `#/projects/:projectId/settings` exists and visually follows `#/settings`.
- [ ] The project settings page left nav has exactly one section: `Commit message templates`.
- [ ] Backend reads and writes project template overrides as `.md` files.
- [ ] Defaults match the current commit message, current PR body, and current hard-coded PR title.
- [ ] Publication commit message, PR title, and PR body render through strict FreeMarker.
- [ ] Templates can reference explicit values such as `${step.ai_clarify.ticket}`, `${run.target_branch}`, and `${env.KEY}`.
- [ ] Missing variables and syntax errors fail publication instead of silently falling back.
- [ ] No `RunEntity` publication-specific metadata fields are added.
- [ ] `cd backend && ./gradlew test` passes.
- [ ] `cd frontend && npm run build` passes.
