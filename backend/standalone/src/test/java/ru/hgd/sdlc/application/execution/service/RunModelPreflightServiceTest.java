package ru.hgd.sdlc.application.execution.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import ru.hgd.sdlc.application.authz.AuthorizationService;
import ru.hgd.sdlc.application.catalog.workflow.FlowYamlParser;
import ru.hgd.sdlc.application.catalog.workflow.port.out.WorkflowRepository;
import ru.hgd.sdlc.application.catalog.workflow.result.FlowModel;
import ru.hgd.sdlc.application.catalog.workflow.result.NodeModel;
import ru.hgd.sdlc.application.execution.acp.AcpModelInfo;
import ru.hgd.sdlc.application.execution.command.RunModelPreflightCommand;
import ru.hgd.sdlc.application.execution.exception.AcpProcessLimitReachedException;
import ru.hgd.sdlc.application.execution.exception.RunModelException;
import ru.hgd.sdlc.application.execution.port.out.CodingAgentModelCatalogPort;
import ru.hgd.sdlc.application.execution.port.out.LegacyRunPreparation;
import ru.hgd.sdlc.application.execution.result.RunModelPreflightResult;
import ru.hgd.sdlc.application.settings.port.out.SettingsRepository;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.catalog.workflow.FlowLifecycleStatus;
import ru.hgd.sdlc.domain.catalog.workflow.FlowStatus;
import ru.hgd.sdlc.domain.catalog.workflow.FlowVersion;
import ru.hgd.sdlc.domain.project.Project;
import ru.hgd.sdlc.domain.project.ProjectStatus;
import ru.hgd.sdlc.domain.shared.ForbiddenException;
import ru.hgd.sdlc.domain.shared.NotFoundException;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

class RunModelPreflightServiceTest {
    private static final UUID PROJECT_ID = UUID.randomUUID();
    private static final String CANONICAL_NAME = "preflight-flow@1.0";

    private final AuthorizationService authorizationService = Mockito.mock(AuthorizationService.class);
    private final WorkflowRepository workflowRepository = Mockito.mock(WorkflowRepository.class);
    private final LegacyRunPreparation legacyPreparation = Mockito.mock(LegacyRunPreparation.class);
    private final FlowYamlParser flowYamlParser = Mockito.mock(FlowYamlParser.class);
    private final CodingAgentModelCatalogPort catalogPort = Mockito.mock(CodingAgentModelCatalogPort.class);
    private final RunModelPreflightService service = new RunModelPreflightService(
            authorizationService,
            workflowRepository,
            new StaticListableBeanFactory(Map.of("legacyPreparation", legacyPreparation))
                    .getBeanProvider(LegacyRunPreparation.class),
            flowYamlParser,
            new RunModelResolutionService(
                    catalogPort,
                    new ObjectMapper().findAndRegisterModules(),
                    Mockito.mock(SettingsRepository.class)
            )
    );
    private final User user = User.builder()
            .id(UUID.randomUUID())
            .username("test")
            .displayName("test")
            .createdAt(Instant.now())
            .build();

    @BeforeEach
    void setUp() {
        Mockito.when(authorizationService.requireLaunchFromRunConsole(PROJECT_ID, user)).thenReturn(activeProject());
        Mockito.when(legacyPreparation.resolveFlowYaml(Mockito.any())).thenReturn("flow-yaml");
        Mockito.when(flowYamlParser.parse("flow-yaml")).thenReturn(flowModel());
        Mockito.when(catalogPort.loadModels("codex")).thenReturn(List.of(
                new AcpModelInfo("model-a", "Model A", "first"),
                new AcpModelInfo("model-b", "Model B", null)
        ));
    }

    @Test
    void preflightReturnsCatalogWithWouldBeReplacements() {
        stubPublishedFlow(publishedFlow(FlowStatus.PUBLISHED, FlowLifecycleStatus.ACTIVE));

        RunModelPreflightResult result = service.preflight(command("model-b"), user);

        Assertions.assertEquals(
                List.of(
                        new RunModelPreflightResult.ModelOption("model-a", "Model A", "first"),
                        new RunModelPreflightResult.ModelOption("model-b", "Model B", null)
                ),
                result.availableModels()
        );
        Assertions.assertEquals("model-b", result.selectedModel());
        Assertions.assertEquals(List.of("ai-blank"), result.defaultedNodeIds());
        Assertions.assertEquals(
                List.of(new RunModelPreflightResult.UnavailableModelNode("ai-stale", "legacy-model", "model-b")),
                result.unavailableModelNodes()
        );
    }

    @Test
    void preflightDefaultsSelectionToFirstCatalogModel() {
        stubPublishedFlow(publishedFlow(FlowStatus.PUBLISHED, FlowLifecycleStatus.ACTIVE));

        RunModelPreflightResult result = service.preflight(command(null), user);

        Assertions.assertEquals("model-a", result.selectedModel());
        Assertions.assertEquals(List.of("ai-blank"), result.defaultedNodeIds());
        Assertions.assertEquals(
                List.of(new RunModelPreflightResult.UnavailableModelNode("ai-stale", "legacy-model", "model-a")),
                result.unavailableModelNodes()
        );
    }

    @Test
    void preflightPropagatesCatalogUnavailable() {
        stubPublishedFlow(publishedFlow(FlowStatus.PUBLISHED, FlowLifecycleStatus.ACTIVE));
        Mockito.when(catalogPort.loadModels("codex")).thenThrow(RunModelException.catalogUnavailable());

        RunModelException exception = Assertions.assertThrows(
                RunModelException.class,
                () -> service.preflight(command("model-a"), user)
        );

        Assertions.assertEquals("CODING_AGENT_MODEL_CATALOG_UNAVAILABLE", exception.getErrorCode());
    }

    @Test
    void preflightPropagatesCapacityLimitWithoutMaskingItAsCatalogUnavailable() {
        stubPublishedFlow(publishedFlow(FlowStatus.PUBLISHED, FlowLifecycleStatus.ACTIVE));
        Mockito.when(catalogPort.loadModels("codex")).thenThrow(new AcpProcessLimitReachedException(
                "ACP process limit reached",
                Map.of("max_live_processes", 5, "live_processes", 5, "process_kind", "model_probe")
        ));

        AcpProcessLimitReachedException exception = Assertions.assertThrows(
                AcpProcessLimitReachedException.class,
                () -> service.preflight(command("model-a"), user)
        );

        Assertions.assertEquals("ACP_PROCESS_LIMIT_REACHED", exception.getErrorCode());
    }

    @Test
    void preflightRejectsProductOwnerLaunchingFromRunConsole() {
        Mockito.when(authorizationService.requireLaunchFromRunConsole(PROJECT_ID, user))
                .thenThrow(new ForbiddenException("PRODUCT_OWNER cannot launch from run console"));

        Assertions.assertThrows(
                ForbiddenException.class,
                () -> service.preflight(command("model-a"), user)
        );
        Mockito.verifyNoInteractions(workflowRepository);
    }

    @Test
    void preflightRejectsArchivedProject() {
        Project archived = Project.builder()
                .id(PROJECT_ID)
                .name("Project")
                .status(ProjectStatus.ARCHIVED)
                .createdAt(Instant.now())
                .updatedAt(Instant.now())
                .build();
        Mockito.when(authorizationService.requireLaunchFromRunConsole(PROJECT_ID, user)).thenReturn(archived);

        ValidationException exception = Assertions.assertThrows(
                ValidationException.class,
                () -> service.preflight(command("model-a"), user)
        );

        Assertions.assertTrue(exception.getMessage().contains("archived"));
    }

    @Test
    void preflightRejectsMissingProjectId() {
        ValidationException exception = Assertions.assertThrows(
                ValidationException.class,
                () -> service.preflight(new RunModelPreflightCommand(null, CANONICAL_NAME, "model-a"), user)
        );

        Assertions.assertEquals("project_id is required", exception.getMessage());
    }

    @Test
    void preflightRejectsBlankFlowCanonicalName() {
        ValidationException exception = Assertions.assertThrows(
                ValidationException.class,
                () -> service.preflight(new RunModelPreflightCommand(PROJECT_ID, "  ", "model-a"), user)
        );

        Assertions.assertEquals("flow_canonical_name is required", exception.getMessage());
    }

    @Test
    void preflightRejectsUnknownFlow() {
        Mockito.when(workflowRepository.findFirstByCanonicalName(CANONICAL_NAME)).thenReturn(Optional.empty());

        Assertions.assertThrows(
                NotFoundException.class,
                () -> service.preflight(command("model-a"), user)
        );
    }

    @Test
    void preflightRejectsUnpublishedFlow() {
        FlowVersion draft = publishedFlow(FlowStatus.DRAFT, FlowLifecycleStatus.ACTIVE);
        stubPublishedFlow(draft);

        ValidationException exception = Assertions.assertThrows(
                ValidationException.class,
                () -> service.preflight(command("model-a"), user)
        );

        Assertions.assertEquals("Flow is not published: " + CANONICAL_NAME, exception.getMessage());
    }

    @Test
    void debugPreflightAcceptsDraftFlow() {
        stubPublishedFlow(publishedFlow(FlowStatus.DRAFT, FlowLifecycleStatus.ACTIVE));

        RunModelPreflightResult result = service.preflight(
                new RunModelPreflightCommand(PROJECT_ID, CANONICAL_NAME, "model-b", true), user);

        Assertions.assertEquals("model-b", result.selectedModel());
        Assertions.assertEquals(1, result.unavailableModelNodes().size());
    }

    @Test
    void preflightRejectsDeprecatedFlow() {
        FlowVersion deprecated = publishedFlow(FlowStatus.PUBLISHED, FlowLifecycleStatus.DEPRECATED);
        stubPublishedFlow(deprecated);

        ValidationException exception = Assertions.assertThrows(
                ValidationException.class,
                () -> service.preflight(command("model-a"), user)
        );

        Assertions.assertEquals("Flow is deprecated and cannot be launched: " + CANONICAL_NAME, exception.getMessage());
    }

    private RunModelPreflightCommand command(String selectedModel) {
        return new RunModelPreflightCommand(PROJECT_ID, CANONICAL_NAME, selectedModel);
    }

    private Project activeProject() {
        return Project.builder()
                .id(PROJECT_ID)
                .name("Project")
                .status(ProjectStatus.ACTIVE)
                .createdAt(Instant.now())
                .updatedAt(Instant.now())
                .build();
    }

    private FlowVersion publishedFlow(FlowStatus status, FlowLifecycleStatus lifecycleStatus) {
        return FlowVersion.builder()
                .id(UUID.randomUUID())
                .flowId("preflight-flow")
                .version("1.0")
                .canonicalName(CANONICAL_NAME)
                .status(status)
                .lifecycleStatus(lifecycleStatus)
                .codingAgent("codex")
                .flowYaml("flow-yaml")
                .build();
    }

    private void stubPublishedFlow(FlowVersion flow) {
        Mockito.when(workflowRepository.findFirstByCanonicalName(CANONICAL_NAME))
                .thenReturn(Optional.of(flow));
    }

    private FlowModel flowModel() {
        return FlowModel.builder()
                .id("preflight-flow")
                .version("1.0")
                .canonicalName(CANONICAL_NAME)
                .startNodeId("ai-blank")
                .nodes(List.of(
                        NodeModel.builder().id("ai-blank").nodeKind("ai").build(),
                        NodeModel.builder().id("ai-stale").nodeKind("ai").model("legacy-model").build(),
                        NodeModel.builder().id("approve").nodeKind("human_approval").model("do-not-touch").build()
                ))
                .build();
    }
}
