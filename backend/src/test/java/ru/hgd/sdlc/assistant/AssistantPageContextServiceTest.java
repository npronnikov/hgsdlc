package ru.hgd.sdlc.assistant;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import ru.hgd.sdlc.application.assistant.model.AssistantScreen;
import ru.hgd.sdlc.application.assistant.model.ChatContext;
import ru.hgd.sdlc.application.assistant.service.AssistantPageContextService;
import ru.hgd.sdlc.application.auth.port.in.UserManagementQueryUseCase;
import ru.hgd.sdlc.application.authz.AuthorizationService;
import ru.hgd.sdlc.application.benchmark.port.in.BenchmarkQueryUseCase;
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
import ru.hgd.sdlc.application.publication.port.in.PublicationQueryUseCase;
import ru.hgd.sdlc.application.settings.SettingsService;
import ru.hgd.sdlc.application.settings.port.in.SettingsQueryUseCase;
import ru.hgd.sdlc.application.settings.query.GetRuntimeSettingsQuery;
import ru.hgd.sdlc.application.team.TeamService;
import ru.hgd.sdlc.domain.auth.User;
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
    private BenchmarkQueryUseCase benchmarkQueryUseCase;
    private PublicationQueryUseCase publicationQueryUseCase;
    private ProjectAutonomyQueryUseCase projectAutonomyQueryUseCase;
    private ProjectQueryUseCase projectQueryUseCase;
    private ProjectPublicationTemplateService projectPublicationTemplateService;
    private RepositoryRulesBootstrapSection repositoryRulesBootstrapSection;
    private SettingsQueryUseCase settingsQueryUseCase;
    private ExecutionQueryUseCase executionQueryUseCase;
    private TeamService teamService;
    private UserManagementQueryUseCase userManagementQueryUseCase;
    private AssistantPageContextService service;

    @BeforeEach
    void setUp() {
        authorizationService = mock(AuthorizationService.class);
        runtimeQueryService = mock(RuntimeQueryService.class);
        overviewQueryUseCase = mock(OverviewQueryUseCase.class);
        flowQueryUseCase = mock(FlowQueryUseCase.class);
        skillQueryUseCase = mock(SkillQueryUseCase.class);
        subagentQueryUseCase = mock(SubagentQueryUseCase.class);
        benchmarkQueryUseCase = mock(BenchmarkQueryUseCase.class);
        publicationQueryUseCase = mock(PublicationQueryUseCase.class);
        projectAutonomyQueryUseCase = mock(ProjectAutonomyQueryUseCase.class);
        projectQueryUseCase = mock(ProjectQueryUseCase.class);
        projectPublicationTemplateService = mock(ProjectPublicationTemplateService.class);
        repositoryRulesBootstrapSection = mock(RepositoryRulesBootstrapSection.class);
        settingsQueryUseCase = mock(SettingsQueryUseCase.class);
        executionQueryUseCase = mock(ExecutionQueryUseCase.class);
        teamService = mock(TeamService.class);
        userManagementQueryUseCase = mock(UserManagementQueryUseCase.class);
        service = new AssistantPageContextService(
                authorizationService, runtimeQueryService, overviewQueryUseCase,
                flowQueryUseCase, skillQueryUseCase, subagentQueryUseCase,
                benchmarkQueryUseCase, publicationQueryUseCase, projectAutonomyQueryUseCase,
                projectQueryUseCase, projectPublicationTemplateService, repositoryRulesBootstrapSection,
                settingsQueryUseCase, executionQueryUseCase, teamService, userManagementQueryUseCase,
                new ObjectMapper());
    }

    private static User user() {
        return User.builder().id(UUID.randomUUID()).build();
    }

    private static ChatContext ctx(AssistantScreen screen, String route, ChatContext.EntityId... ids) {
        return new ChatContext(
                "q",
                new ChatContext.UiContext(screen, route, "view", null, null),
                List.of(ids),
                List.of());
    }

    private static String body(List<AssistantPageContextService.ContextBlock> blocks) {
        assertEquals(1, blocks.size(), "expected exactly one block: " + blocks);
        return blocks.get(0).body();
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
                ctx(AssistantScreen.FLOW_EDITOR, "/flows/" + flowId, new ChatContext.EntityId("FLOW", flowId, null)), user));

        assertTrue(json.contains("flowYaml"), json);
        assertTrue(json.contains("[REDACTED:api_key]"), "secret in flowYaml must be redacted: " + json);
        assertFalse(json.contains("sk-ant-editorsecret"), "raw secret must be gone: " + json);
        // requireCatalogView is the gate (not requireCatalogEdit).
        verify(authorizationService).requireCatalogView(user);
    }

    // -------------------- SKILLS list --------------------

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
                ctx(AssistantScreen.SKILL_EDITOR, "/skills/" + skillId, new ChatContext.EntityId("SKILL", skillId, null)), user));

        assertTrue(json.contains("[REDACTED:api_key]"), json);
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
                "/ws", "claude", 0, 0, 0, 0, false, null, null, null, null, false, false,
                null, null, false, null,
                "SECRET-SSH-KEY-XYZ", null, null, null, null, null, null, null, null, null);
        when(settingsQueryUseCase.getRuntimeSettings(any(GetRuntimeSettingsQuery.class))).thenReturn(settings);
        when(authorizationService.isPlatformOperator(user)).thenReturn(false);

        String json = body(service.resolve(AssistantScreen.SETTINGS, ctx(AssistantScreen.SETTINGS, "/settings"), user));

        assertTrue(json.contains("claude"), "codingAgent must appear: " + json);
        assertTrue(json.contains("/ws"), "workspaceRoot must appear: " + json);
        assertFalse(json.contains("SECRET-SSH-KEY-XYZ"), "SSH private key must NEVER be inlined: " + json);
    }

    // -------------------- unknown / run-centric screens yield nothing --------------------

    @Test
    void runCentricScreensYieldNothing() {
        User user = user();
        assertTrue(service.resolve(AssistantScreen.RUN_CONSOLE, ctx(AssistantScreen.RUN_CONSOLE, "/run-console"), user).isEmpty());
        assertTrue(service.resolve(null, ctx(AssistantScreen.OVERVIEW, "/overview"), user).isEmpty());
    }
}
