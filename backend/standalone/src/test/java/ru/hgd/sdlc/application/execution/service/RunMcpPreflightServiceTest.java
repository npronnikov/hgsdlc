package ru.hgd.sdlc.application.execution.service;

import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import ru.hgd.sdlc.application.authz.AuthorizationService;
import ru.hgd.sdlc.application.catalog.workflow.FlowYamlParser;
import ru.hgd.sdlc.application.catalog.workflow.port.out.WorkflowRepository;
import ru.hgd.sdlc.application.catalog.workflow.result.FlowModel;
import ru.hgd.sdlc.application.execution.port.out.LegacyRunPreparation;
import ru.hgd.sdlc.application.execution.mcp.McpRunSnapshotService;
import ru.hgd.sdlc.application.execution.result.McpRefIssue;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.catalog.workflow.FlowStatus;
import ru.hgd.sdlc.domain.catalog.workflow.FlowVersion;
import ru.hgd.sdlc.domain.project.Project;
import ru.hgd.sdlc.domain.project.ProjectStatus;
import ru.hgd.sdlc.domain.shared.ForbiddenException;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class RunMcpPreflightServiceTest {
    private static final UUID PROJECT_ID = UUID.randomUUID();
    private static final String FLOW_NAME = "flow@1.0";

    private final AuthorizationService authorization = Mockito.mock(AuthorizationService.class);
    private final WorkflowRepository flows = Mockito.mock(WorkflowRepository.class);
    private final LegacyRunPreparation content = Mockito.mock(LegacyRunPreparation.class);
    private final FlowYamlParser parser = Mockito.mock(FlowYamlParser.class);
    private final McpRunSnapshotService snapshots = Mockito.mock(McpRunSnapshotService.class);
    private final RunMcpPreflightService service = new RunMcpPreflightService(
            authorization, flows, new StaticListableBeanFactory(Map.of("legacyPreparation", content))
                    .getBeanProvider(LegacyRunPreparation.class), parser, snapshots);
    private final User user = User.builder().id(UUID.randomUUID()).username("tester").build();

    @Test
    void preflightReturnsIssuesForAuthorizedProjectAndPublishedFlow() {
        FlowModel model = FlowModel.builder().build();
        List<McpRefIssue> issues = List.of(
                new McpRefIssue("ai", "demo-ticket", "MCP_REF_NOT_FOUND"));
        arrange(FlowStatus.PUBLISHED, model);
        Mockito.when(snapshots.checkAvailability(PROJECT_ID, model)).thenReturn(issues);

        assertEquals(issues, service.preflight(PROJECT_ID, FLOW_NAME, false, user));
        Mockito.verify(snapshots).checkAvailability(PROJECT_ID, model);
    }

    @Test
    void draftRequiresDebugMode() {
        arrange(FlowStatus.DRAFT, FlowModel.builder().build());

        assertThrows(ValidationException.class, () -> service.preflight(PROJECT_ID, FLOW_NAME, false, user));
        assertEquals(List.of(), service.preflight(PROJECT_ID, FLOW_NAME, true, user));
    }

    @Test
    void preflightUsesLaunchPermissionBeforeReadingFlow() {
        Mockito.when(authorization.requireLaunchFromRunConsole(PROJECT_ID, user))
                .thenThrow(new ForbiddenException("Forbidden"));

        assertThrows(ForbiddenException.class, () -> service.preflight(PROJECT_ID, FLOW_NAME, false, user));
        Mockito.verifyNoInteractions(flows, content, parser, snapshots);
    }

    private void arrange(FlowStatus status, FlowModel model) {
        Mockito.when(authorization.requireLaunchFromRunConsole(PROJECT_ID, user))
                .thenReturn(Project.builder().id(PROJECT_ID).status(ProjectStatus.ACTIVE).build());
        FlowVersion flow = FlowVersion.builder().id(UUID.randomUUID()).flowId("flow")
                .canonicalName(FLOW_NAME).status(status).flowYaml("yaml").build();
        Mockito.when(flows.findFirstByCanonicalName(FLOW_NAME)).thenReturn(Optional.of(flow));
        Mockito.when(content.resolveFlowYaml(flow)).thenReturn("yaml");
        Mockito.when(parser.parse("yaml")).thenReturn(model);
    }
}
