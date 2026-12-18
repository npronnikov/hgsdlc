package ru.hgd.sdlc.application.execution.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mockito;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import ru.hgd.sdlc.application.authz.AuthorizationService;
import ru.hgd.sdlc.application.catalog.workflow.FlowYamlParser;
import ru.hgd.sdlc.application.catalog.workflow.port.out.WorkflowRepository;
import ru.hgd.sdlc.application.catalog.workflow.result.FlowModel;
import ru.hgd.sdlc.application.catalog.workflow.result.NodeModel;
import ru.hgd.sdlc.application.execution.port.out.LegacyRunPreparation;
import ru.hgd.sdlc.application.execution.mcp.McpRunSnapshotService;
import ru.hgd.sdlc.application.execution.mcp.McpSettingsResolver;
import ru.hgd.sdlc.application.execution.result.McpRefIssue;
import ru.hgd.sdlc.application.settings.mcp.McpServerSettingsRepository;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.catalog.workflow.FlowStatus;
import ru.hgd.sdlc.domain.catalog.workflow.FlowVersion;
import ru.hgd.sdlc.domain.project.Project;
import ru.hgd.sdlc.domain.project.ProjectStatus;
import ru.hgd.sdlc.domain.settings.mcp.McpServerSettingEntity;
import ru.hgd.sdlc.domain.settings.mcp.McpTransport;
import ru.hgd.sdlc.domain.shared.ForbiddenException;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.shared.util.ChecksumUtil;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RunMcpPreflightServiceTest {
    private static final UUID PROJECT_ID = UUID.randomUUID();
    private static final String FLOW_NAME = "flow@1.0";
    private static final String FLOW_YAML = "id: flow\n";

    private final AuthorizationService authorization = Mockito.mock(AuthorizationService.class);
    private final WorkflowRepository flows = Mockito.mock(WorkflowRepository.class);
    private final FlowYamlParser parser = Mockito.mock(FlowYamlParser.class);
    private final McpServerSettingsRepository settings = Mockito.mock(McpServerSettingsRepository.class);
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final McpRunSnapshotService snapshots = Mockito.spy(new McpRunSnapshotService(
            new McpSettingsResolver(settings, objectMapper), objectMapper));
    private final RunMcpPreflightService service = new RunMcpPreflightService(
            authorization, flows, new StaticListableBeanFactory().getBeanProvider(LegacyRunPreparation.class),
            parser, snapshots);
    private final User user = User.builder().id(UUID.randomUUID()).username("tester").build();

    @Test
    void preflightReturnsIssuesForAuthorizedProjectAndPublishedFlow() {
        FlowModel model = FlowModel.builder().nodes(List.of(NodeModel.builder().id("ai").type("ai")
                .mcpRefs(List.of("enabled", "demo-ticket", "disabled")).build())).build();
        List<McpRefIssue> issues = List.of(
                new McpRefIssue("ai", "demo-ticket", "MCP_REF_NOT_FOUND"),
                new McpRefIssue("ai", "disabled", "MCP_REF_DISABLED"));
        arrange(FlowStatus.PUBLISHED, model);
        Mockito.when(settings.findGlobal()).thenReturn(List.of(setting("enabled", null, true),
                setting("disabled", null, true)));
        Mockito.when(settings.findByProjectId(PROJECT_ID)).thenReturn(List.of(setting("disabled", PROJECT_ID, false)));

        assertEquals(issues, service.preflight(PROJECT_ID, FLOW_NAME, false, user));
        Mockito.verify(snapshots).checkAvailability(PROJECT_ID, model);
    }

    @Test
    void draftRequiresDebugMode() {
        arrange(FlowStatus.DRAFT, FlowModel.builder().build());

        assertThrows(ValidationException.class, () -> service.preflight(PROJECT_ID, FLOW_NAME, false, user));
        Mockito.verifyNoInteractions(parser, snapshots, settings);
        assertEquals(List.of(), service.preflight(PROJECT_ID, FLOW_NAME, true, user));
    }

    @Test
    void preflightUsesLaunchPermissionBeforeReadingFlow() {
        Mockito.when(authorization.requireLaunchFromRunConsole(PROJECT_ID, user))
                .thenThrow(new ForbiddenException("Forbidden"));

        assertThrows(ForbiddenException.class, () -> service.preflight(PROJECT_ID, FLOW_NAME, false, user));
        Mockito.verifyNoInteractions(flows, parser, snapshots, settings);
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = "incorrect-checksum")
    void publishedFlowRequiresValidStoredChecksumBeforeParsingOrCheckingMcp(String checksum) {
        var flow = arrange(FlowStatus.PUBLISHED, FlowModel.builder().build());
        flow.setChecksum(checksum);

        ValidationException error = assertThrows(ValidationException.class,
                () -> service.preflight(PROJECT_ID, FLOW_NAME, false, user));
        assertTrue(error.getMessage().contains("checksum"));
        assertTrue(error.getMessage().contains(FLOW_NAME));
        Mockito.verifyNoInteractions(parser, snapshots, settings);
    }

    private FlowVersion arrange(FlowStatus status, FlowModel model) {
        Mockito.when(authorization.requireLaunchFromRunConsole(PROJECT_ID, user))
                .thenReturn(Project.builder().id(PROJECT_ID).status(ProjectStatus.ACTIVE).build());
        FlowVersion flow = FlowVersion.builder().id(UUID.randomUUID()).flowId("flow")
                .canonicalName(FLOW_NAME).status(status).flowYaml(FLOW_YAML)
                .checksum(status == FlowStatus.PUBLISHED ? ChecksumUtil.sha256(FLOW_YAML) : null).build();
        Mockito.when(flows.findFirstByCanonicalName(FLOW_NAME)).thenReturn(Optional.of(flow));
        Mockito.when(parser.parse(FLOW_YAML)).thenReturn(model);
        return flow;
    }

    private McpServerSettingEntity setting(String name, UUID project, boolean enabled) {
        return McpServerSettingEntity.builder().canonicalName(name).projectId(project).enabled(enabled)
                .transport(McpTransport.STDIO).requiredEnvJson("[]")
                .configJson("{\"connection\":{\"type\":\"LOCAL_COMMAND\",\"command\":\"npx\"}}")
                .build();
    }
}
