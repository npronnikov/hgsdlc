package ru.hgd.sdlc.assistant;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import ru.hgd.sdlc.application.assistant.model.AssistantScreen;
import ru.hgd.sdlc.application.assistant.model.ChatChange;
import ru.hgd.sdlc.application.assistant.model.ChatContext;
import ru.hgd.sdlc.application.assistant.service.AdminPageContextResolver;
import ru.hgd.sdlc.application.assistant.service.AssistantPageContextService;
import ru.hgd.sdlc.application.assistant.service.BenchPageContextResolver;
import ru.hgd.sdlc.application.assistant.service.CatalogPageContextResolver;
import ru.hgd.sdlc.application.assistant.service.DashboardPageContextResolver;
import ru.hgd.sdlc.application.assistant.service.ProjectPageContextResolver;
import ru.hgd.sdlc.application.assistant.service.RunScopePageContextResolver;
import ru.hgd.sdlc.application.benchmark.port.result.JudgeOutRecord;
import ru.hgd.sdlc.application.benchmark.port.result.SuiteDetailsView;
import ru.hgd.sdlc.application.benchmark.port.result.SuiteSummaryView;
import ru.hgd.sdlc.application.benchmark.suite.BenchSuiteConfig;
import ru.hgd.sdlc.application.benchmark.suite.BenchSuiteService;
import ru.hgd.sdlc.application.auth.port.in.UserManagementQueryUseCase;
import ru.hgd.sdlc.application.authz.AuthorizationService;
import ru.hgd.sdlc.application.catalog.skill.port.in.SkillQueryUseCase;
import ru.hgd.sdlc.application.catalog.skill.result.SkillResult;
import ru.hgd.sdlc.application.catalog.skill.result.SkillSummaryResult;
import ru.hgd.sdlc.application.catalog.subagent.port.in.SubagentQueryUseCase;
import ru.hgd.sdlc.application.catalog.workflow.port.in.FlowQueryUseCase;
import ru.hgd.sdlc.application.dashboard.port.in.OverviewQueryUseCase;
import ru.hgd.sdlc.application.execution.port.in.ExecutionQueryUseCase;
import ru.hgd.sdlc.application.execution.service.RuntimeQueryService;
import ru.hgd.sdlc.application.execution.support.RepositoryRulesBootstrapSection;
import ru.hgd.sdlc.application.project.ProjectPublicationTemplateService;
import ru.hgd.sdlc.application.project.port.in.ProjectAutonomyQueryUseCase;
import ru.hgd.sdlc.application.project.port.in.ProjectQueryUseCase;
import ru.hgd.sdlc.application.project.query.GetProjectQuery;
import ru.hgd.sdlc.application.project.result.ProjectPublicationTemplatesResult;
import ru.hgd.sdlc.application.project.result.ProjectResult;
import ru.hgd.sdlc.application.publication.port.in.PublicationQueryUseCase;
import ru.hgd.sdlc.application.settings.SettingsService;
import ru.hgd.sdlc.application.settings.port.in.SettingsQueryUseCase;
import ru.hgd.sdlc.application.settings.query.GetRuntimeSettingsQuery;
import ru.hgd.sdlc.application.team.TeamService;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.auth.GlobalRole;
import ru.hgd.sdlc.domain.catalog.skill.SkillVersion;
import ru.hgd.sdlc.domain.catalog.workflow.FlowLifecycleStatus;
import ru.hgd.sdlc.domain.catalog.workflow.FlowStatus;
import ru.hgd.sdlc.domain.catalog.workflow.FlowVersion;
import ru.hgd.sdlc.domain.project.Project;
import ru.hgd.sdlc.domain.project.ProjectStatus;
import ru.hgd.sdlc.domain.publication.PublicationJob;
import ru.hgd.sdlc.domain.publication.PublicationRequest;
import ru.hgd.sdlc.domain.publication.PublicationStatus;
import ru.hgd.sdlc.domain.shared.ForbiddenException;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class AssistantPageContextServiceTest {

    private AuthorizationService authorizationService;
    private RuntimeQueryService runtimeQueryService;
    private OverviewQueryUseCase overviewQueryUseCase;
    private FlowQueryUseCase flowQueryUseCase;
    private SkillQueryUseCase skillQueryUseCase;
    private SubagentQueryUseCase subagentQueryUseCase;
    private PublicationQueryUseCase publicationQueryUseCase;
    private ProjectAutonomyQueryUseCase projectAutonomyQueryUseCase;
    private ProjectQueryUseCase projectQueryUseCase;
    private ProjectPublicationTemplateService projectPublicationTemplateService;
    private RepositoryRulesBootstrapSection repositoryRulesBootstrapSection;
    private SettingsQueryUseCase settingsQueryUseCase;
    private ExecutionQueryUseCase executionQueryUseCase;
    private TeamService teamService;
    private UserManagementQueryUseCase userManagementQueryUseCase;
    private BenchSuiteService benchSuiteService;
    private AssistantPageContextService service;

    @BeforeEach
    void setUp() {
        authorizationService = mock(AuthorizationService.class);
        runtimeQueryService = mock(RuntimeQueryService.class);
        overviewQueryUseCase = mock(OverviewQueryUseCase.class);
        flowQueryUseCase = mock(FlowQueryUseCase.class);
        skillQueryUseCase = mock(SkillQueryUseCase.class);
        subagentQueryUseCase = mock(SubagentQueryUseCase.class);
        publicationQueryUseCase = mock(PublicationQueryUseCase.class);
        projectAutonomyQueryUseCase = mock(ProjectAutonomyQueryUseCase.class);
        projectQueryUseCase = mock(ProjectQueryUseCase.class);
        projectPublicationTemplateService = mock(ProjectPublicationTemplateService.class);
        repositoryRulesBootstrapSection = mock(RepositoryRulesBootstrapSection.class);
        settingsQueryUseCase = mock(SettingsQueryUseCase.class);
        executionQueryUseCase = mock(ExecutionQueryUseCase.class);
        teamService = mock(TeamService.class);
        userManagementQueryUseCase = mock(UserManagementQueryUseCase.class);
        benchSuiteService = mock(BenchSuiteService.class);
        ObjectMapper objectMapper = new ObjectMapper();

        // Dispatcher with one resolver bean per screen family (mirrors the Spring wiring).
        service = new AssistantPageContextService(List.of(
                new DashboardPageContextResolver(overviewQueryUseCase, objectMapper),
                new CatalogPageContextResolver(flowQueryUseCase, skillQueryUseCase, subagentQueryUseCase,
                        authorizationService, objectMapper),
                new RunScopePageContextResolver(authorizationService, runtimeQueryService,
                        publicationQueryUseCase, settingsQueryUseCase, flowQueryUseCase, objectMapper),
                new ProjectPageContextResolver(authorizationService, projectAutonomyQueryUseCase, projectQueryUseCase,
                        projectPublicationTemplateService, repositoryRulesBootstrapSection, objectMapper),
                new AdminPageContextResolver(authorizationService, settingsQueryUseCase, executionQueryUseCase,
                        teamService, userManagementQueryUseCase, objectMapper),
                new BenchPageContextResolver(benchSuiteService, objectMapper)
        ));
    }

    private static User user() {
        return User.builder().id(UUID.randomUUID()).build();
    }

    private static ChatContext ctx(AssistantScreen screen, String route, ChatContext.EntityId... ids) {
        return new ChatContext(
                "q",
                new ChatContext.UiContext(screen, route, "view", null),
                List.of(ids));
    }

    private static String body(List<AssistantPageContextService.ContextBlock> blocks) {
        assertEquals(1, blocks.size(), "expected exactly one block: " + blocks);
        return blocks.get(0).body();
    }

    // -------------------- PROJECT settings --------------------

    @Test
    void projectSettingsIncludesTakeoverSnapshotTemplate() throws Exception {
        User user = user();
        UUID projectId = UUID.randomUUID();
        when(projectQueryUseCase.get(new GetProjectQuery(projectId))).thenReturn(new ProjectResult(
                projectId, "Project", null, null, null, null, ProjectStatus.ACTIVE,
                null, null, null, 0, null, List.of()));
        when(projectPublicationTemplateService.getTemplates(projectId)).thenReturn(new ProjectPublicationTemplatesResult(
                projectId, "publish commit", "PR title", "PR body", "approval commit", "takeover snapshot",
                false, false, false, false, false));

        String json = body(service.resolve(AssistantScreen.PROJECT_SETTINGS,
                ctx(AssistantScreen.PROJECT_SETTINGS, "/projects/" + projectId + "/settings",
                        new ChatContext.EntityId("PROJECT", projectId.toString())), user));

        assertEquals("takeover snapshot", new ObjectMapper().readTree(json)
                .path("templates").path("takeoverSnapshotCommitMessageTemplate").asText());
    }

    // -------------------- PROJECTS list (user-scoped) --------------------

    @Test
    void projectsListEmitsUserScopedProjects() {
        User user = user();
        Project p1 = Project.builder().id(UUID.randomUUID()).name("Alpha").status(ProjectStatus.ACTIVE)
                .description("desc").teamId(UUID.randomUUID()).build();
        Project p2 = Project.builder().id(UUID.randomUUID()).name("Beta").status(ProjectStatus.ARCHIVED).build();
        when(authorizationService.listAccessibleProjects(user)).thenReturn(List.of(p1, p2));

        String json = body(service.resolve(AssistantScreen.PROJECTS, ctx(AssistantScreen.PROJECTS, "/projects"), user));

        assertTrue(json.contains("Alpha"), json);
        assertTrue(json.contains("Beta"), json);
        assertTrue(json.contains("ACTIVE"), json);
        assertTrue(json.contains("ARCHIVED"), json);
        // uses the user-scoped path, NOT the global ProjectQueryUseCase.list
        verify(projectQueryUseCase, never()).list(any());
    }

    // -------------------- FLOWS list omits the heavy flowYaml blob --------------------

    @Test
    void flowsListEmitsMetadataWithoutYamlBody() {
        User user = user();
        FlowVersion flow = FlowVersion.builder()
                .flowId("f-1").canonicalName("f-1@0.1").version("0.1").title("My Flow")
                .description("d").status(FlowStatus.PUBLISHED).lifecycleStatus(FlowLifecycleStatus.ACTIVE)
                .codingAgent("claude").scope("PLATFORM").tags(List.of("t1"))
                .flowYaml("nodes:\n  - id: secret-yaml-marker-XYZ\n").build();
        when(flowQueryUseCase.listLatest()).thenReturn(List.of(flow));

        String json = body(service.resolve(AssistantScreen.FLOWS, ctx(AssistantScreen.FLOWS, "/flows"), user));

        assertTrue(json.contains("My Flow"), json);
        assertTrue(json.contains("PUBLISHED"), json);
        // the list block must NOT inline the raw YAML body (it has its own editor block).
        assertFalse(json.contains("secret-yaml-marker-XYZ"), "list block must omit flowYaml: " + json);
    }

    // -------------------- FLOW editor inlines + redacts flowYaml --------------------

    @Test
    void flowEditorInlinesAndRedactsFlowYaml() {
        User user = user();
        String flowId = "f-1";
        FlowVersion flow = FlowVersion.builder()
                .flowId(flowId).canonicalName("f-1@0.1").version("0.1").title("My Flow")
                .status(FlowStatus.DRAFT).lifecycleStatus(FlowLifecycleStatus.ACTIVE)
                .codingAgent("claude").scope("PLATFORM")
                .flowYaml("instructions: do work\napi_key: sk-ant-editorsecretvalue\n").build();
        when(flowQueryUseCase.getLatest(flowId)).thenReturn(flow);

        String json = body(service.resolve(AssistantScreen.FLOW_EDITOR,
                ctx(AssistantScreen.FLOW_EDITOR, "/flows/" + flowId, new ChatContext.EntityId("FLOW", flowId)), user));

        assertTrue(json.contains("flowYaml"), json);
        assertTrue(json.contains("[REDACTED:password]"), "secret in flowYaml must be redacted: " + json);
        assertFalse(json.contains("sk-ant-editorsecret"), "raw secret must be gone: " + json);
        // requireCatalogView is the gate (not requireCatalogEdit).
        verify(authorizationService).requireCatalogView(user);
    }

    // -------------------- FLOW editor: live unsaved state (changes) --------------------

    @Test
    void flowEditorInlinesUnsavedLiveStateWhenChangesPresent() {
        User user = user();
        String flowId = "f-1";
        FlowVersion flow = FlowVersion.builder()
                .flowId(flowId).canonicalName("f-1@0.1").version("0.1").title("My Flow")
                .status(FlowStatus.DRAFT).lifecycleStatus(FlowLifecycleStatus.ACTIVE)
                .codingAgent("claude").scope("PLATFORM")
                .flowYaml("id: f-1\nnodes:\n  - id: SAVED-MARKER\n    type: command\n").build();
        when(flowQueryUseCase.getLatest(flowId)).thenReturn(flow);

        ChatContext ctx = new ChatContext(
                "q",
                new ChatContext.UiContext(AssistantScreen.FLOW_EDITOR, "/flows/" + flowId, "edit", null),
                List.of(new ChatContext.EntityId("FLOW", flowId)),
                List.of(new ChatChange(
                        "id: f-1\nnodes:\n  - id: UNSAVED-LIVE-MARKER\n    type: ai\n    instruction: |\n      secret: sk-ant-livekeyvalue\n",
                        "node-a",
                        List.of("DRAFT: missing required field"))));

        List<AssistantPageContextService.ContextBlock> blocks =
                service.resolve(AssistantScreen.FLOW_EDITOR, ctx, user);

        assertEquals(2, blocks.size(), "expect saved FLOW + unsaved FLOW_UNSAVED blocks: " + blocks);
        AssistantPageContextService.ContextBlock saved = blocks.get(0);
        AssistantPageContextService.ContextBlock unsaved = blocks.get(1);
        assertEquals("FLOW", saved.source(), "first block is the saved baseline: " + saved);
        assertEquals("FLOW_UNSAVED", unsaved.source(), "second block is the live state: " + unsaved);
        // Saved block still carries the persisted yaml; the live marker never leaks into it.
        assertTrue(saved.body().contains("SAVED-MARKER"), "saved block keeps persisted yaml: " + saved.body());
        assertFalse(saved.body().contains("UNSAVED-LIVE-MARKER"), "saved block must not show live edits: " + saved.body());
        // Unsaved block carries the live yaml, selection, and validation errors; secrets are redacted.
        assertTrue(unsaved.body().contains("UNSAVED-LIVE-MARKER"), "unsaved block has live yaml: " + unsaved.body());
        assertTrue(unsaved.body().contains("node-a"), "unsaved block has selectedNodeId: " + unsaved.body());
        assertTrue(unsaved.body().contains("DRAFT: missing required field"), "unsaved block has validationErrors: " + unsaved.body());
        assertTrue(unsaved.body().contains("[REDACTED:password]"), "live yaml secret must be redacted: " + unsaved.body());
        assertFalse(unsaved.body().contains("sk-ant-livekeyvalue"), "raw live secret must be gone: " + unsaved.body());
    }

    @Test
    void flowEditorNoUnsavedBlockWhenChangesEmpty() {
        User user = user();
        String flowId = "f-1";
        FlowVersion flow = FlowVersion.builder()
                .flowId(flowId).canonicalName("f-1@0.1").version("0.1").title("My Flow")
                .status(FlowStatus.DRAFT).lifecycleStatus(FlowLifecycleStatus.ACTIVE)
                .flowYaml("id: f-1\n").build();
        when(flowQueryUseCase.getLatest(flowId)).thenReturn(flow);

        // ctx() helper omits changes -> defaults to empty list -> no FLOW_UNSAVED block.
        List<AssistantPageContextService.ContextBlock> blocks = service.resolve(AssistantScreen.FLOW_EDITOR,
                ctx(AssistantScreen.FLOW_EDITOR, "/flows/" + flowId, new ChatContext.EntityId("FLOW", flowId)), user);

        assertEquals(1, blocks.size(), "no live state => only the saved FLOW block: " + blocks);
        assertEquals("FLOW", blocks.get(0).source());
    }

    // -------------------- FLOW editor create screen: live draft WITHOUT a flow entity --------------------

    @Test
    void flowEditorCreateModeEmitsUnsavedBlockWithoutFlowEntity() {
        User user = user();
        ChatContext ctx = new ChatContext(
                "q",
                new ChatContext.UiContext(AssistantScreen.FLOW_EDITOR, "/flows/create", "create", null),
                List.of(),
                List.of(new ChatChange(
                        "id: new\nnodes:\n  - id: CREATE-LIVE-MARKER\n",
                        null,
                        List.of("Unreachable node: b"))));

        List<AssistantPageContextService.ContextBlock> blocks =
                service.resolve(AssistantScreen.FLOW_EDITOR, ctx, user);

        assertEquals(1, blocks.size(), "create screen has no saved flow => only FLOW_UNSAVED: " + blocks);
        AssistantPageContextService.ContextBlock unsaved = blocks.get(0);
        assertEquals("FLOW_UNSAVED", unsaved.source());
        assertEquals("new", unsaved.id(), "unsaved block is keyed 'new' (the proposals-skill contract)");
        assertTrue(unsaved.body().contains("CREATE-LIVE-MARKER"), "live draft reaches the assistant: " + unsaved.body());
        assertTrue(unsaved.body().contains("Unreachable node: b"), "problems bar list reaches the assistant: " + unsaved.body());
        verify(authorizationService).requireCatalogView(user);
        verify(flowQueryUseCase, never()).getLatest(any());
    }

    @Test
    void flowEditorCreateModeWithoutChangesYieldsNothing() {
        User user = user();
        ChatContext ctx = new ChatContext(
                "q",
                new ChatContext.UiContext(AssistantScreen.FLOW_EDITOR, "/flows/create", "create", null),
                List.of());

        assertTrue(service.resolve(AssistantScreen.FLOW_EDITOR, ctx, user).isEmpty(),
                "no entity id + no live draft => no blocks at all");
        verify(authorizationService, never()).requireCatalogView(any());
    }

    @Test
    void skillsListEmitsSkillMetadata() {
        User user = user();
        SkillVersion sv = SkillVersion.builder()
                .skillId("s-1").canonicalName("s-1@0.1").version("0.1").name("My Skill")
                .description("d").scope("PLATFORM").skillMarkdown("secret-skill-body-marker-XYZ").build();
        when(skillQueryUseCase.listLatest()).thenReturn(List.of(new SkillSummaryResult(sv)));

        String json = body(service.resolve(AssistantScreen.SKILLS, ctx(AssistantScreen.SKILLS, "/skills"), user));

        assertTrue(json.contains("My Skill"), json);
        // list block never inlines the markdown body
        assertFalse(json.contains("secret-skill-body-marker-XYZ"), "list block must omit skillMarkdown: " + json);
    }

    // -------------------- SKILL editor redacts markdown --------------------

    @Test
    void skillEditorRedactsMarkdown() {
        User user = user();
        String skillId = "s-1";
        SkillVersion sv = SkillVersion.builder()
                .skillId(skillId).name("My Skill").canonicalName("s-1@0.1").version("0.1")
                .skillMarkdown("body\napi_key: sk-ant-skillsecretvalue\n").build();
        when(skillQueryUseCase.getLatest(skillId)).thenReturn(new SkillResult(sv));

        String json = body(service.resolve(AssistantScreen.SKILL_EDITOR,
                ctx(AssistantScreen.SKILL_EDITOR, "/skills/" + skillId, new ChatContext.EntityId("SKILL", skillId)), user));

        assertTrue(json.contains("[REDACTED:password]"), json);
        assertFalse(json.contains("sk-ant-skillsecret"), json);
        verify(authorizationService).requireCatalogView(user);
    }

    // -------------------- REQUESTS: operator gate (empty for non-operators) --------------------

    @Test
    void requestsEmptyForNonOperator() {
        User user = user();
        when(authorizationService.isPlatformOperator(user)).thenReturn(false);

        List<AssistantPageContextService.ContextBlock> blocks =
                service.resolve(AssistantScreen.REQUESTS, ctx(AssistantScreen.REQUESTS, "/requests"), user);

        assertTrue(blocks.isEmpty(), "non-operator must get no requests block: " + blocks);
        verify(publicationQueryUseCase, never()).listRequests(any());
    }

    @Test
    void requestsEmitsForOperator() {
        User user = user();
        when(authorizationService.isPlatformOperator(user)).thenReturn(true);
        when(publicationQueryUseCase.listRequests(any())).thenReturn(List.of(
                PublicationRequest.builder().id(UUID.randomUUID()).canonicalName("flow-x@0.1")
                        .version("0.1").status(PublicationStatus.PENDING_APPROVAL)
                        .approvalCount(0).requiredApprovals(1).build()));
        when(publicationQueryUseCase.listJobs(any())).thenReturn(List.<PublicationJob>of());

        String json = body(service.resolve(AssistantScreen.REQUESTS, ctx(AssistantScreen.REQUESTS, "/requests"), user));

        assertTrue(json.contains("flow-x@0.1"), json);
        assertTrue(json.contains("PENDING_APPROVAL"), json);
    }

    // -------------------- USERS: admin gate (empty for non-admins, no throw) --------------------

    @Test
    void usersEmptyForNonAdminWithoutThrowing() {
        User user = user();
        org.mockito.Mockito.doThrow(new ForbiddenException("admin only"))
                .when(authorizationService).requireUsersManage(any());

        List<AssistantPageContextService.ContextBlock> blocks =
                service.resolve(AssistantScreen.USERS, ctx(AssistantScreen.USERS, "/users"), user);

        assertTrue(blocks.isEmpty(), "non-admin must get an empty block, not an exception: " + blocks);
        verify(teamService, never()).list();
        verify(userManagementQueryUseCase, never()).listAll();
    }

    // -------------------- SETTINGS: secrets never inlined --------------------

    @Test
    void settingsExcludesSecrets() {
        User user = user();
        SettingsService.RuntimeSettings settings = new SettingsService.RuntimeSettings(
                "/ws", "claude", null, 0, 0, 0, 0, 2, 3, 130000, 180, 10, 3, 10, "0 0 * * * *", 10, 7, false, null, null, null, null, false, false,
                null, null, null, false, null,
                "SECRET-SSH-KEY-XYZ", null, null, null, null, null, null, null, null, null);
        when(settingsQueryUseCase.getRuntimeSettings(any(GetRuntimeSettingsQuery.class))).thenReturn(settings);
        when(authorizationService.isPlatformOperator(user)).thenReturn(false);

        String json = body(service.resolve(AssistantScreen.SETTINGS, ctx(AssistantScreen.SETTINGS, "/settings"), user));

        assertTrue(json.contains("claude"), "codingAgent must appear: " + json);
        assertTrue(json.contains("/ws"), "workspaceRoot must appear: " + json);
        assertFalse(json.contains("SECRET-SSH-KEY-XYZ"), "SSH private key must NEVER be inlined: " + json);
    }

    // -------------------- BENCHMARK v2: role-gated registry / suite detail --------------------

    @Test
    void benchmarkRegistryEmitsSuitesForBenchmarkRole() {
        User user = User.builder().id(UUID.randomUUID()).globalRole(GlobalRole.ADMIN).build();
        when(benchSuiteService.listSuites(null, null)).thenReturn(List.of(new SuiteSummaryView(
                UUID.randomUUID(), "sonnet-vs-haiku", "RUNNING", 2, 3, 4, 4, 6,
                List.of(-0.5, -1.5), List.of(-0.5, -1.5), List.of(1, 2), null, "Alpha",
                "AUTO_APPROVE", null, "admin", null)));

        String json = body(service.resolve(AssistantScreen.BENCHMARK, ctx(AssistantScreen.BENCHMARK, "/benchmark"), user));

        assertTrue(json.contains("sonnet-vs-haiku"), json);
        assertTrue(json.contains("running"), json);
        // the static contract (statuses/actions of the REST surface) rides along
        assertTrue(json.contains("auto_approve"), json);
        assertTrue(json.contains("rerun cell"), json);
    }

    @Test
    void benchmarkEmptyWithoutBenchmarkRole() {
        User user = user(); // no global/team role -> not ADMIN/FLOW_CONFIGURATOR

        List<AssistantPageContextService.ContextBlock> blocks =
                service.resolve(AssistantScreen.BENCHMARK, ctx(AssistantScreen.BENCHMARK, "/benchmark"), user);

        assertTrue(blocks.isEmpty(), "non-benchmark role must get no bench block: " + blocks);
        verify(benchSuiteService, never()).listSuites(any(), any());
        verify(benchSuiteService, never()).getSuite(any());
    }

    @Test
    void benchmarkSuiteDetailEmitsCellsFromRoute() {
        User user = User.builder().id(UUID.randomUUID()).globalRole(GlobalRole.FLOW_CONFIGURATOR).build();
        UUID suiteId = UUID.randomUUID();
        UUID taskId = UUID.randomUUID();
        SuiteSummaryView summary = new SuiteSummaryView(suiteId, "exp-1", "COMPLETED", 2, 1, 2, 2, 2,
                List.of(-0.5, -1.5), List.of(-0.5, -1.5), List.of(1, 1), null, "Alpha",
                "MANUAL", "judge@1", "admin", null);
        when(benchSuiteService.getSuite(suiteId)).thenReturn(new SuiteDetailsView(
                summary,
                List.of(new BenchSuiteConfig.Variant(0, "cand", "Candidate", "flow@0.1", "0.1", "claude")),
                List.of(new SuiteDetailsView.SuiteTaskView(taskId, "task-1", "Fix bug", List.of("api"), null)),
                List.of(new SuiteDetailsView.CellView(UUID.randomUUID(), taskId, "cand", 1, "DONE",
                        null, null, UUID.randomUUID(),
                        List.of(new JudgeOutRecord("Корректность", 4.0, null, null, false, null, null)),
                        false, 4.0, 0, null, null))));

        String json = body(service.resolve(AssistantScreen.BENCHMARK,
                ctx(AssistantScreen.BENCHMARK, "/benchmark/" + suiteId), user));

        assertTrue(json.contains("Корректность"), json);
        assertTrue(json.contains("done"), json);
        assertTrue(json.contains("task-1"), json);
        assertTrue(json.contains("manual"), json);
        // judgeOut keeps score data but never drops the metric key
        assertTrue(json.contains("4.0"), json);
    }

    // -------------------- unknown / run-centric screens yield nothing --------------------

    @Test
    void runCentricScreensYieldNothing() {
        User user = user();
        assertTrue(service.resolve(AssistantScreen.RUN_CONSOLE, ctx(AssistantScreen.RUN_CONSOLE, "/run-console"), user).isEmpty());
        assertTrue(service.resolve(null, ctx(AssistantScreen.OVERVIEW, "/overview"), user).isEmpty());
    }
}
