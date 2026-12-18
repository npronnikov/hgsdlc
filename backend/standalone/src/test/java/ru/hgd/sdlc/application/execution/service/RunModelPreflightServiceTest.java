package ru.hgd.sdlc.application.execution.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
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
import ru.hgd.sdlc.application.execution.acp.AcpModelInfo;
import ru.hgd.sdlc.application.execution.command.RunModelPreflightCommand;
import ru.hgd.sdlc.application.execution.exception.RunModelException;
import ru.hgd.sdlc.application.execution.port.out.LegacyRunPreparation;
import ru.hgd.sdlc.application.execution.port.out.WorkerModelCatalogRefresh;
import ru.hgd.sdlc.application.execution.port.out.WorkerModelCatalogStore;
import ru.hgd.sdlc.application.execution.port.out.WorkerModelCatalogStore.CatalogModels;
import ru.hgd.sdlc.application.execution.port.out.WorkerModelCatalogStore.CheckState;
import ru.hgd.sdlc.application.execution.port.out.WorkerModelCatalogStore.CheckStatus;
import ru.hgd.sdlc.application.execution.port.out.WorkerModelCatalogStore.Lookup;
import ru.hgd.sdlc.application.execution.port.out.WorkerModelCatalogStore.Selection;
import ru.hgd.sdlc.application.execution.result.RunModelPreflightResult;
import ru.hgd.sdlc.application.settings.RuntimeModelSelection;
import ru.hgd.sdlc.application.settings.WorkerExecutionSettings;
import ru.hgd.sdlc.application.settings.port.out.WorkerSettingQueries;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.catalog.workflow.FlowLifecycleStatus;
import ru.hgd.sdlc.domain.catalog.workflow.FlowStatus;
import ru.hgd.sdlc.domain.catalog.workflow.FlowVersion;
import ru.hgd.sdlc.domain.project.Project;
import ru.hgd.sdlc.domain.project.ProjectStatus;
import ru.hgd.sdlc.domain.settings.SystemSetting;
import ru.hgd.sdlc.domain.shared.ForbiddenException;
import ru.hgd.sdlc.domain.shared.NotFoundException;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.shared.util.ChecksumUtil;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

class RunModelPreflightServiceTest {
    private static final UUID PROJECT_ID = UUID.randomUUID();
    private static final String CANONICAL_NAME = "preflight-flow@1.0";
    private static final String FLOW_YAML = "id: preflight-flow\nversion: '1.0'\n";
    private static final Selection SELECTION = new Selection("codex", "local", 7);
    private static final CatalogModels CATALOG = new CatalogModels(List.of(
            new AcpModelInfo("model-a", "Model A", "first"),
            new AcpModelInfo("model-b", "Model B", null)
    ), SELECTION.catalogKey(), SELECTION.executionProfileKey(), "0", 9, SELECTION.settingsRevision());

    private final AuthorizationService authorizationService = Mockito.mock(AuthorizationService.class);
    private final WorkflowRepository workflowRepository = Mockito.mock(WorkflowRepository.class);
    private final FlowYamlParser flowYamlParser = Mockito.mock(FlowYamlParser.class);
    private final WorkerModelCatalogStore catalogStore = Mockito.mock(WorkerModelCatalogStore.class);
    private final WorkerModelCatalogRefresh refresh = Mockito.mock(WorkerModelCatalogRefresh.class);
    private final WorkerSettingQueries settings = Mockito.mock(WorkerSettingQueries.class);
    private final RunModelPreflightService service = new RunModelPreflightService(
            authorizationService,
            workflowRepository,
            new StaticListableBeanFactory().getBeanProvider(LegacyRunPreparation.class),
            flowYamlParser,
            new RunModelResolutionService(
                    new SharedWorkerModelCatalog(new RuntimeModelSelection(() -> "codex", settings,
                            SELECTION.executionProfileKey()), catalogStore,
                            new StaticListableBeanFactory(Map.of("refresh", refresh))
                                    .getBeanProvider(WorkerModelCatalogRefresh.class), settings),
                    new ObjectMapper().findAndRegisterModules(),
                    settings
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
        Mockito.when(flowYamlParser.parse(FLOW_YAML)).thenReturn(flowModel());
        Mockito.when(settings.findById(WorkerExecutionSettings.REVISION_KEY)).thenReturn(Optional.of(
                SystemSetting.builder().settingValue(Long.toString(SELECTION.settingsRevision())).build()));
        Mockito.when(catalogStore.readOrRequest(SELECTION)).thenReturn(new Lookup(Optional.of(CATALOG), Optional.empty()));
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
        Assertions.assertEquals(new RunModelPreflightResult.CatalogVersion(CATALOG.profileKey(),
                CATALOG.executionProfileKey(), CATALOG.profileRevision(), CATALOG.catalogRevision()), result.catalog());
        Mockito.verify(flowYamlParser).parse(FLOW_YAML);
        Mockito.verifyNoInteractions(refresh);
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
        UUID checkId = unavailableCatalog(CheckState.WAITING_FOR_WORKER);

        RunModelException exception = Assertions.assertThrows(
                RunModelException.class,
                () -> service.preflight(command("model-a"), user)
        );

        Assertions.assertEquals("CODING_AGENT_MODEL_CATALOG_UNAVAILABLE", exception.getErrorCode());
        Mockito.verify(catalogStore).checkStatus(Mockito.eq(SELECTION), Mockito.eq(checkId), Mockito.any(Duration.class));
        Mockito.verifyNoInteractions(refresh);
    }

    @Test
    void preflightRefusesReadinessWhileDiscoveryWorkerIsBusy() {
        stubPublishedFlow(publishedFlow(FlowStatus.PUBLISHED, FlowLifecycleStatus.ACTIVE));
        UUID checkId = unavailableCatalog(CheckState.QUEUED);
        Mockito.when(refresh.refresh(SELECTION, checkId)).thenReturn(false);

        RunModelException exception = Assertions.assertThrows(
                RunModelException.class,
                () -> service.preflight(command("model-a"), user)
        );

        Assertions.assertEquals("CODING_AGENT_MODEL_CATALOG_UNAVAILABLE", exception.getErrorCode());
        Mockito.verify(refresh).refresh(SELECTION, checkId);
        Mockito.verify(catalogStore).read(SELECTION);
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
        Mockito.verifyNoInteractions(catalogStore, refresh);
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
        Mockito.verify(flowYamlParser).parse(FLOW_YAML);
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

    @Test
    void preflightRejectsMissingStoredFlowYaml() {
        FlowVersion flow = publishedFlow(FlowStatus.PUBLISHED, FlowLifecycleStatus.ACTIVE);
        flow.setFlowYaml(null);
        stubPublishedFlow(flow);

        ValidationException exception = Assertions.assertThrows(ValidationException.class,
                () -> service.preflight(command("model-a"), user));

        Assertions.assertEquals("stored flow_yaml is empty for " + CANONICAL_NAME, exception.getMessage());
        Mockito.verifyNoInteractions(flowYamlParser, catalogStore, refresh);
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = "sha256:invalid")
    void preflightRejectsMissingOrMismatchedStoredFlowChecksum(String checksum) {
        FlowVersion flow = publishedFlow(FlowStatus.PUBLISHED, FlowLifecycleStatus.ACTIVE);
        flow.setChecksum(checksum);
        stubPublishedFlow(flow);

        ValidationException exception = Assertions.assertThrows(ValidationException.class,
                () -> service.preflight(command("model-a"), user));

        Assertions.assertEquals("Stored catalog content checksum is missing or mismatched for " + CANONICAL_NAME,
                exception.getMessage());
        Mockito.verifyNoInteractions(flowYamlParser, catalogStore, refresh);
    }

    private UUID unavailableCatalog(CheckState state) {
        UUID checkId = UUID.randomUUID();
        Mockito.when(catalogStore.readOrRequest(SELECTION))
                .thenReturn(new Lookup(Optional.empty(), Optional.of(checkId)));
        Mockito.when(catalogStore.checkStatus(Mockito.eq(SELECTION), Mockito.eq(checkId), Mockito.any(Duration.class)))
                .thenReturn(new CheckStatus(checkId, state, null, 0, null));
        Mockito.when(catalogStore.read(SELECTION)).thenReturn(Optional.empty());
        return checkId;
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
                .flowYaml(FLOW_YAML)
                .checksum(status == FlowStatus.DRAFT ? null : "sha256:" + ChecksumUtil.sha256(FLOW_YAML))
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
