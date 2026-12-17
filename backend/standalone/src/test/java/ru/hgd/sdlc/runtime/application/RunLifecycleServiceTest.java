package ru.hgd.sdlc.runtime.application;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import ru.hgd.sdlc.application.execution.CatalogContentResolver;
import ru.hgd.sdlc.application.execution.RunCreationTxService;
import ru.hgd.sdlc.application.execution.RunStateTxService;
import ru.hgd.sdlc.application.execution.AuditTxService;
import ru.hgd.sdlc.application.execution.command.CreateRunCommand;
import ru.hgd.sdlc.application.execution.command.RunModelReplacementEntry;
import ru.hgd.sdlc.application.execution.acp.AcpModelInfo;
import ru.hgd.sdlc.application.execution.exception.RunModelException;
import ru.hgd.sdlc.application.execution.model.RunModelResolution;
import ru.hgd.sdlc.application.execution.mcp.McpRunSnapshot;
import ru.hgd.sdlc.application.execution.mcp.McpRunSnapshotService;
import ru.hgd.sdlc.application.execution.mcp.McpSettingsResolver;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.application.execution.port.out.AcpProcessLifecyclePort;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.config.RuntimeRetryProperties;
import ru.hgd.sdlc.application.execution.port.out.LegacyRunPreparation;
import ru.hgd.sdlc.application.execution.service.LegacyRunCreationWorkspace;
import ru.hgd.sdlc.application.execution.service.LegacyRunPreparationAdapter;
import ru.hgd.sdlc.application.execution.service.OwnedRunAdmission;
import ru.hgd.sdlc.application.execution.service.RunCreationPreparationService;
import ru.hgd.sdlc.application.execution.service.RunLifecycleService;
import ru.hgd.sdlc.application.execution.service.RuntimeStartupAdmission;
import ru.hgd.sdlc.application.execution.service.DebugContinuationTxService;
import ru.hgd.sdlc.application.execution.service.RunModelResolutionService;
import ru.hgd.sdlc.application.execution.service.RunUserFilePreparation;
import ru.hgd.sdlc.application.execution.service.RunUserFileService;
import ru.hgd.sdlc.application.execution.service.RunWorkspaceCleanupService;
import ru.hgd.sdlc.application.execution.service.RunPublishService;
import ru.hgd.sdlc.application.execution.service.LegacyRunStepService;
import ru.hgd.sdlc.application.execution.service.AiInstructionEnvVarScanner;
import ru.hgd.sdlc.application.execution.support.CreateRunValidator;
import ru.hgd.sdlc.application.execution.support.DebugWorkerEpochService;
import ru.hgd.sdlc.application.execution.support.FlowSnapshotPathNormalizer;
import ru.hgd.sdlc.application.execution.support.JsonPayloads;
import ru.hgd.sdlc.application.execution.support.RevisitWorkspaceService;
import ru.hgd.sdlc.application.execution.support.MultirepoFlowPathService;
import ru.hgd.sdlc.application.execution.support.RunRepositorySelectionService;
import ru.hgd.sdlc.application.execution.support.RunWorkspaceBootstrap;
import ru.hgd.sdlc.application.execution.support.RunWorkspacePaths;
import ru.hgd.sdlc.application.execution.support.RunWorkflowLockService;
import ru.hgd.sdlc.application.execution.support.WorkspaceFs;
import ru.hgd.sdlc.application.authz.AuthorizationService;
import ru.hgd.sdlc.application.catalog.workflow.FlowYamlParser;
import ru.hgd.sdlc.application.catalog.workflow.port.out.WorkflowRepository;
import ru.hgd.sdlc.application.catalog.workflow.result.ExecutionContextEntry;
import ru.hgd.sdlc.application.catalog.workflow.result.FlowModel;
import ru.hgd.sdlc.application.catalog.workflow.result.FlowGroupModel;
import ru.hgd.sdlc.application.catalog.workflow.result.NodeModel;
import ru.hgd.sdlc.application.catalog.workflow.result.PathRequirement;
import ru.hgd.sdlc.application.project.port.out.ProjectRepository;
import ru.hgd.sdlc.application.externalgate.service.ExternalGateBindingService;
import ru.hgd.sdlc.application.settings.SettingsService;
import ru.hgd.sdlc.application.settings.ScmProviderUsageService;
import ru.hgd.sdlc.application.settings.mcp.McpServerSettingsRepository;
import ru.hgd.sdlc.application.shared.port.out.ClockPort;
import ru.hgd.sdlc.application.shared.port.out.IdentityPort;
import ru.hgd.sdlc.application.shared.port.out.WorkspacePort;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.catalog.workflow.FlowLifecycleStatus;
import ru.hgd.sdlc.domain.catalog.workflow.FlowStatus;
import ru.hgd.sdlc.domain.catalog.workflow.FlowVersion;
import ru.hgd.sdlc.domain.execution.AcpProcessStatus;
import ru.hgd.sdlc.domain.execution.ActorType;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.AiSessionMode;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.NodeExecutionStatus;
import ru.hgd.sdlc.domain.execution.RunGateMode;
import ru.hgd.sdlc.domain.execution.RunLaunchSource;
import ru.hgd.sdlc.domain.execution.RunPublishMode;
import ru.hgd.sdlc.domain.execution.RunPublishStatus;
import ru.hgd.sdlc.domain.execution.RunRepositoryEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.project.Project;
import ru.hgd.sdlc.domain.project.ProjectRepositoryEntity;
import ru.hgd.sdlc.domain.project.ProjectStatus;
import ru.hgd.sdlc.domain.settings.mcp.McpServerSettingEntity;
import ru.hgd.sdlc.domain.settings.mcp.McpTransport;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.NotFoundException;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import org.springframework.test.util.ReflectionTestUtils;

class RunLifecycleServiceTest {

    private static final List<String> DEFAULT_RETRYABLE_NODE_ERROR_CODES = List.of(
            "NODE_VALIDATION_FAILED",
            "AGENT_EXECUTION_FAILED",
            "AGENT_SESSION_RESUME_FAILED",
            "ACP_REQUEST_FAILED",
            "ACP_TIMEOUT",
            "NODE_SUMMARY_VALIDATION_FAILED",
            "MAX_LOOP_COUNT_EXCEEDED",
            "COMMAND_EXECUTION_FAILED"
    );

    private ExecutionRunRepository runRepository;
    private ExecutionNodeExecutionRepository nodeExecutionRepository;
    private ProjectRepository projectRepository;
    private WorkflowRepository flowVersionRepository;
    private RunStateTxService runStateTxService;
    private RunCreationTxService runCreationTxService;
    private AuditTxService auditTxService;
    private LegacyRunStepService runStepService;
    private FlowYamlParser flowYamlParser;
    private SettingsService settingsService;
    private CatalogContentResolver catalogContentResolver;
    private IdentityPort identityPort;
    private RunPublishService runPublishService;
    private CreateRunValidator createRunValidator;
    private RevisitWorkspaceService revisitWorkspaceService;
    private AuthorizationService authorizationService;
    private ObjectMapper objectMapper;
    private JsonPayloads jsonPayloads;
    private RunWorkspacePaths runWorkspacePaths;
    private WorkspaceFs workspaceFs;
    private ClockPort clockPort;
    private RunRepositorySelectionService runRepositorySelectionService;
    private MultirepoFlowPathService multirepoFlowPathService;
    private AcpProcessLifecyclePort acpProcessLifecyclePort;
    private RuntimeRetryProperties runtimeRetryProperties;
    private RunWorkspaceCleanupService runWorkspaceCleanupService;
    private RunUserFilePreparation runUserFilePreparation;
    private RunUserFileService runUserFileService;
    private WorkspacePort workspacePort;
    private RunLifecycleService service;
    private RunCreationPreparationService preparation;
    private DebugWorkerEpochService workerEpochs;

    @BeforeEach
    void setUp() {
        runRepository = Mockito.mock(ExecutionRunRepository.class);
        nodeExecutionRepository = Mockito.mock(ExecutionNodeExecutionRepository.class);
        projectRepository = Mockito.mock(ProjectRepository.class);
        flowVersionRepository = Mockito.mock(WorkflowRepository.class);
        runStateTxService = Mockito.mock(RunStateTxService.class);
        runCreationTxService = Mockito.mock(RunCreationTxService.class);
        runWorkspaceCleanupService = Mockito.mock(RunWorkspaceCleanupService.class);
        auditTxService = Mockito.mock(AuditTxService.class);
        runStepService = Mockito.mock(LegacyRunStepService.class);
        flowYamlParser = Mockito.mock(FlowYamlParser.class);
        settingsService = Mockito.mock(SettingsService.class);
        catalogContentResolver = Mockito.mock(CatalogContentResolver.class);
        identityPort = Mockito.mock(IdentityPort.class);
        runPublishService = Mockito.mock(RunPublishService.class);
        createRunValidator = Mockito.mock(CreateRunValidator.class);
        revisitWorkspaceService = Mockito.mock(RevisitWorkspaceService.class);
        authorizationService = Mockito.mock(AuthorizationService.class);
        objectMapper = new ObjectMapper().findAndRegisterModules();
        jsonPayloads = new JsonPayloads(objectMapper);
        runWorkspacePaths = Mockito.mock(RunWorkspacePaths.class);
        workspaceFs = Mockito.mock(WorkspaceFs.class);
        clockPort = Mockito.mock(ClockPort.class);
        runRepositorySelectionService = Mockito.mock(RunRepositorySelectionService.class);
        multirepoFlowPathService = Mockito.mock(MultirepoFlowPathService.class);
        acpProcessLifecyclePort = Mockito.mock(AcpProcessLifecyclePort.class);
        runtimeRetryProperties = new RuntimeRetryProperties();
        runtimeRetryProperties.setRetryableNodeErrorCodes(DEFAULT_RETRYABLE_NODE_ERROR_CODES);
        runUserFilePreparation = Mockito.spy(new RunUserFilePreparation());
        runUserFileService = Mockito.mock(RunUserFileService.class);
        workspacePort = Mockito.mock(WorkspacePort.class);
        Mockito.lenient().when(createRunValidator.normalizeBranch(Mockito.anyString()))
                .thenAnswer(invocation -> invocation.getArgument(0));
        Mockito.lenient().when(createRunValidator.normalizeBranch(Mockito.isNull())).thenReturn("main");

        workerEpochs = new DebugWorkerEpochService(runRepository);
        service = createLifecycleService(null);
        Mockito.when(runRepositorySelectionService.resolveSelectedRepositories(Mockito.any(), Mockito.anyList()))
                .thenAnswer((invocation) -> List.of(ProjectRepositoryEntity.builder()
                        .id(UUID.randomUUID())
                        .projectId(invocation.getArgument(0))
                        .alias("main")
                        .repoUrl("https://git.example.com/repo.git")
                        .defaultBranch("main")
                        .build()));
        Mockito.when(multirepoFlowPathService.extractProjectPathAliases(Mockito.any())).thenReturn(java.util.Set.of());
    }

    @Test
    void createRunFlowNotFoundThrowsNotFoundException() {
        UUID projectId = UUID.randomUUID();
        CreateRunCommand command = new CreateRunCommand(
                projectId, "main", "missing-flow@1.0", "Implement feature",
                "run_console", "isolated_attempt_sessions", "local", null, null, false
        );

        Project project = Project.builder()
                .id(projectId)
                .status(ProjectStatus.ACTIVE)
                .name("Project")
                .createdAt(Instant.now())
                .updatedAt(Instant.now())
                .build();
        Mockito.when(projectRepository.findById(projectId)).thenReturn(Optional.of(project));
        Mockito.when(flowVersionRepository.findFirstByCanonicalName("missing-flow@1.0"))
                .thenReturn(Optional.empty());

        Assertions.assertThrows(NotFoundException.class, () -> service.createRun(command, null));
    }

    @Test
    void createRunDuplicateActiveRunThrowsConflictException() {
        UUID projectId = UUID.randomUUID();
        CreateRunCommand command = new CreateRunCommand(
                projectId, "main", "my-flow@1.0", "Implement feature",
                "run_console", "isolated_attempt_sessions", "local", null, null, false
        );

        Project project = Project.builder()
                .id(projectId)
                .status(ProjectStatus.ACTIVE)
                .name("Project")
                .createdAt(Instant.now())
                .updatedAt(Instant.now())
                .build();
        FlowVersion flowVersion = FlowVersion.builder()
                .id(UUID.randomUUID())
                .flowId("my-flow")
                .version("1.0")
                .canonicalName("my-flow@1.0")
                .status(FlowStatus.PUBLISHED)
                .lifecycleStatus(FlowLifecycleStatus.ACTIVE)
                .codingAgent("claude")
                .title("My Flow")
                .startNodeId("start")
                .flowYaml("id: my-flow\n")
                .savedBy("admin")
                .savedAt(Instant.now())
                .build();
        FlowModel flowModel = FlowModel.builder()
                .id("my-flow")
                .startNodeId("start")
                .nodes(List.of(NodeModel.builder().id("start").nodeKind("terminal").build()))
                .build();

        Mockito.when(projectRepository.findById(projectId)).thenReturn(Optional.of(project));
        Mockito.when(flowVersionRepository.findFirstByCanonicalName("my-flow@1.0"))
                .thenReturn(Optional.of(flowVersion));
        Mockito.when(catalogContentResolver.resolveFlowYaml(flowVersion)).thenReturn("id: my-flow\n");
        Mockito.when(flowYamlParser.parse("id: my-flow\n")).thenReturn(flowModel);
        Mockito.when(settingsService.isAllowParallelRuns()).thenReturn(false);
        UUID blockingRunId = UUID.randomUUID();
        Mockito.when(runRepository.findLatestActiveNonBenchmarkNonDebugRunByProjectBranchAndStatuses(
                Mockito.eq(projectId), Mockito.any(), Mockito.any()
        )).thenReturn(Optional.of(new ExecutionRunRepository.BlockingRun(
                blockingRunId,
                RunStatus.RUNNING,
                "main"
        )));

        ConflictException ex = Assertions.assertThrows(ConflictException.class, () -> service.createRun(command, null));
        Assertions.assertTrue(ex.getMessage().contains("Cannot start run for target branch 'main'"));
        Assertions.assertTrue(ex.getMessage().contains("blocking run " + blockingRunId));
        Assertions.assertTrue(ex.getMessage().contains("status running"));
        Assertions.assertInstanceOf(ru.hgd.sdlc.application.execution.exception.RunParallelismConflictException.class, ex);
    }

    @Test
    void createRunRejectsStaleInteractiveModelConfirmationBeforePersistence() {
        UUID projectId = UUID.randomUUID();
        List<RunModelReplacementEntry> confirmed = List.of(
                new RunModelReplacementEntry("draft", "legacy", "model-a")
        );
        CreateRunCommand command = new CreateRunCommand(
                projectId,
                "main",
                "my-flow@1.0",
                "Implement feature",
                "run_console",
                "isolated_attempt_sessions",
                "local",
                null,
                null,
                Map.of(),
                List.of(),
                false,
                null,
                null,
                List.of("main"),
                Map.of(),
                null,
                Map.of(),
                "model-a",
                true,
                confirmed,
                List.of()
        );
        Project project = Project.builder()
                .id(projectId)
                .status(ProjectStatus.ACTIVE)
                .name("Project")
                .createdAt(Instant.now())
                .updatedAt(Instant.now())
                .build();
        FlowVersion flowVersion = FlowVersion.builder()
                .id(UUID.randomUUID())
                .flowId("my-flow")
                .version("1.0")
                .canonicalName("my-flow@1.0")
                .status(FlowStatus.PUBLISHED)
                .lifecycleStatus(FlowLifecycleStatus.ACTIVE)
                .codingAgent("codex")
                .title("My Flow")
                .startNodeId("draft")
                .flowYaml("id: my-flow\n")
                .savedBy("admin")
                .savedAt(Instant.now())
                .build();
        FlowModel flowModel = FlowModel.builder()
                .id("my-flow")
                .startNodeId("draft")
                .nodes(List.of(NodeModel.builder().id("draft").nodeKind("ai").model("legacy").build()))
                .build();
        RunModelResolution resolution = new RunModelResolution(
                flowModel,
                List.of(new AcpModelInfo("model-a", "Model A", null)),
                "model-a",
                List.of(),
                List.of(new RunModelResolution.ModelReplacement("draft", "legacy", "model-a")),
                RunModelResolution.Confirmation.IMPLICIT
        );
        RunModelResolutionService modelService = Mockito.mock(RunModelResolutionService.class);
        ReflectionTestUtils.setField(preparation, "runModelResolutionService", modelService);
        Mockito.when(projectRepository.findById(projectId)).thenReturn(Optional.of(project));
        Mockito.when(flowVersionRepository.findFirstByCanonicalName("my-flow@1.0"))
                .thenReturn(Optional.of(flowVersion));
        Mockito.when(catalogContentResolver.resolveFlowYaml(flowVersion)).thenReturn("id: my-flow\n");
        Mockito.when(flowYamlParser.parse("id: my-flow\n")).thenReturn(flowModel);
        Mockito.when(modelService.resolve(flowModel, "codex", "model-a", false)).thenReturn(resolution);
        Mockito.when(modelService.confirmReplacements(resolution, confirmed))
                .thenThrow(RunModelException.confirmationStale());
        Mockito.when(createRunValidator.resolveLaunchSource("run_console"))
                .thenReturn(RunLaunchSource.RUN_CONSOLE);
        User user = Mockito.mock(User.class);
        Mockito.when(authorizationService.requireLaunchFromRunConsole(projectId, user)).thenReturn(project);

        RunModelException exception = Assertions.assertThrows(
                RunModelException.class,
                () -> service.createRun(command, user)
        );

        Assertions.assertEquals("RUN_MODEL_CONFIRMATION_STALE", exception.getErrorCode());
        Mockito.verify(runRepository, Mockito.never()).save(Mockito.any());
    }

    @Test
    void createRunUsesImplicitModelConfirmationForNonInteractiveRunConsoleLaunch() {
        UUID projectId = UUID.randomUUID();
        CreateRunCommand command = new CreateRunCommand(
                projectId,
                "main",
                "my-flow@1.0",
                "Implement feature",
                "run_console",
                "isolated_attempt_sessions",
                "local",
                null,
                null,
                Map.of(),
                List.of(),
                false,
                null,
                null,
                List.of("main"),
                Map.of(),
                null,
                Map.of(),
                "model-a",
                false,
                List.of(),
                List.of()
        );
        Project project = Project.builder()
                .id(projectId)
                .status(ProjectStatus.ACTIVE)
                .name("Project")
                .createdAt(Instant.now())
                .updatedAt(Instant.now())
                .build();
        FlowVersion flowVersion = FlowVersion.builder()
                .id(UUID.randomUUID())
                .flowId("my-flow")
                .version("1.0")
                .canonicalName("my-flow@1.0")
                .status(FlowStatus.PUBLISHED)
                .lifecycleStatus(FlowLifecycleStatus.ACTIVE)
                .codingAgent("codex")
                .title("My Flow")
                .startNodeId("draft")
                .flowYaml("id: my-flow\n")
                .savedBy("admin")
                .savedAt(Instant.now())
                .build();
        FlowModel flowModel = FlowModel.builder()
                .id("my-flow")
                .startNodeId("draft")
                .nodes(List.of(NodeModel.builder().id("draft").nodeKind("ai").model("legacy").build()))
                .build();
        RuntimeException reachedImplicitConfirmation = new RuntimeException("implicit-confirmation");
        RunModelResolutionService modelService = Mockito.mock(RunModelResolutionService.class);
        ReflectionTestUtils.setField(preparation, "runModelResolutionService", modelService);
        Mockito.when(projectRepository.findById(projectId)).thenReturn(Optional.of(project));
        Mockito.when(flowVersionRepository.findFirstByCanonicalName("my-flow@1.0"))
                .thenReturn(Optional.of(flowVersion));
        Mockito.when(catalogContentResolver.resolveFlowYaml(flowVersion)).thenReturn("id: my-flow\n");
        Mockito.when(flowYamlParser.parse("id: my-flow\n")).thenReturn(flowModel);
        Mockito.when(createRunValidator.resolveLaunchSource("run_console"))
                .thenReturn(RunLaunchSource.RUN_CONSOLE);
        Mockito.when(modelService.resolve(flowModel, "codex", "model-a", false))
                .thenThrow(reachedImplicitConfirmation);

        RuntimeException exception = Assertions.assertThrows(
                RuntimeException.class,
                () -> service.createRun(command, null)
        );

        Assertions.assertSame(reachedImplicitConfirmation, exception);
        Mockito.verify(modelService).resolve(flowModel, "codex", "model-a", false);
    }

    @Test
    void createProductUiRunIgnoresExplicitConfirmationFlag() {
        UUID projectId = UUID.randomUUID();
        CreateRunCommand command = new CreateRunCommand(
                projectId,
                "main",
                "my-flow@1.0",
                "Implement feature",
                "product_ui",
                "isolated_attempt_sessions",
                "local",
                null,
                null,
                Map.of(),
                List.of(),
                false,
                null,
                null,
                List.of("main"),
                Map.of(),
                null,
                Map.of(),
                "model-a",
                true,
                List.of(),
                List.of()
        );
        Project project = Project.builder()
                .id(projectId)
                .status(ProjectStatus.ACTIVE)
                .name("Project")
                .createdAt(Instant.now())
                .updatedAt(Instant.now())
                .build();
        FlowVersion flowVersion = FlowVersion.builder()
                .id(UUID.randomUUID())
                .flowId("my-flow")
                .version("1.0")
                .canonicalName("my-flow@1.0")
                .status(FlowStatus.PUBLISHED)
                .lifecycleStatus(FlowLifecycleStatus.ACTIVE)
                .codingAgent("codex")
                .title("My Flow")
                .startNodeId("draft")
                .flowYaml("id: my-flow\n")
                .savedBy("admin")
                .savedAt(Instant.now())
                .build();
        FlowModel flowModel = FlowModel.builder()
                .id("my-flow")
                .startNodeId("draft")
                .nodes(List.of(NodeModel.builder().id("draft").nodeKind("ai").model("legacy").build()))
                .build();
        RuntimeException reachedImplicitConfirmation = new RuntimeException("implicit-confirmation");
        RunModelResolutionService modelService = Mockito.mock(RunModelResolutionService.class);
        ReflectionTestUtils.setField(preparation, "runModelResolutionService", modelService);
        Mockito.when(authorizationService.requireLaunchFromProductUi(Mockito.eq(projectId), Mockito.any(User.class)))
                .thenReturn(project);
        Mockito.when(flowVersionRepository.findFirstByCanonicalName("my-flow@1.0"))
                .thenReturn(Optional.of(flowVersion));
        Mockito.when(catalogContentResolver.resolveFlowYaml(flowVersion)).thenReturn("id: my-flow\n");
        Mockito.when(flowYamlParser.parse("id: my-flow\n")).thenReturn(flowModel);
        Mockito.when(createRunValidator.resolveLaunchSource("product_ui"))
                .thenReturn(RunLaunchSource.PRODUCT_UI);
        Mockito.when(modelService.resolve(flowModel, "codex", "model-a", false))
                .thenThrow(reachedImplicitConfirmation);

        RuntimeException exception = Assertions.assertThrows(
                RuntimeException.class,
                () -> service.createRun(command, Mockito.mock(User.class))
        );

        Assertions.assertSame(reachedImplicitConfirmation, exception);
        Mockito.verify(modelService).resolve(flowModel, "codex", "model-a", false);
    }

    @Test
    void createRunPersistsConfirmedModelResolutionAndResolvedFlowSnapshot() throws Exception {
        UUID projectId = UUID.randomUUID();
        List<RunModelReplacementEntry> confirmed = List.of(
                new RunModelReplacementEntry("draft", "legacy", "model-a")
        );
        CreateRunCommand command = new CreateRunCommand(
                projectId,
                "main",
                "my-flow@1.0",
                "Implement feature",
                "run_console",
                "isolated_attempt_sessions",
                "local",
                null,
                null,
                Map.of(),
                List.of(),
                false,
                null,
                null,
                List.of("main"),
                Map.of(),
                null,
                Map.of(),
                "model-a",
                false,
                confirmed,
                List.of()
        );
        User user = Mockito.mock(User.class);
        FlowModel flowModel = flowWithAiNodeModel("legacy");
        FlowModel resolvedFlow = flowWithAiNodeModel("model-a");
        RunModelResolution resolution = new RunModelResolution(
                resolvedFlow,
                List.of(new AcpModelInfo("model-a", "Model A", null)),
                "model-a",
                List.of(),
                List.of(new RunModelResolution.ModelReplacement("draft", "legacy", "model-a")),
                RunModelResolution.Confirmation.IMPLICIT
        );
        RunModelResolutionService modelService = Mockito.mock(RunModelResolutionService.class);
        ReflectionTestUtils.setField(preparation, "runModelResolutionService", modelService);
        java.util.concurrent.atomic.AtomicReference<Object[]> capturedArgs = stubCreateRunCapturingArgs();
        arrangeSuccessfulModelResolutionLaunch(projectId, user, flowModel);
        Mockito.when(modelService.resolve(flowModel, "claude", "model-a", false)).thenReturn(resolution);
        Mockito.when(modelService.confirmReplacements(resolution, confirmed))
                .thenReturn(resolution.withConfirmation(RunModelResolution.Confirmation.EXPLICIT));

        service.createRun(command, user);

        Object[] args = capturedArgs.get();
        com.fasterxml.jackson.databind.JsonNode flowSnapshot = objectMapper.readTree((String) args[4]);
        Assertions.assertEquals("model-a", flowSnapshot.path("nodes").get(0).path("model").asText());
        com.fasterxml.jackson.databind.JsonNode modelResolution = objectMapper.readTree((String) args[5]);
        Assertions.assertEquals(1, modelResolution.path("version").asInt());
        Assertions.assertEquals("model-a", modelResolution.path("selected_model").asText());
        com.fasterxml.jackson.databind.JsonNode replacement = modelResolution.path("replacements").get(0);
        Assertions.assertEquals("draft", replacement.path("node_id").asText());
        Assertions.assertEquals("legacy", replacement.path("configured_model").asText());
        Assertions.assertEquals("model-a", replacement.path("effective_model").asText());
        Assertions.assertEquals("explicit", modelResolution.path("confirmation").asText());
        com.fasterxml.jackson.databind.JsonNode launchParams = objectMapper.readTree((String) args[17]);
        Assertions.assertEquals("model-a", launchParams.path("runModel").asText());
    }

    @Test
    void createRunConfirmsAllPendingReplacementsWhenBooleanFlagSet() throws Exception {
        UUID projectId = UUID.randomUUID();
        CreateRunCommand command = new CreateRunCommand(
                projectId,
                "main",
                "my-flow@1.0",
                "Implement feature",
                "run_console",
                "isolated_attempt_sessions",
                "local",
                null,
                null,
                Map.of(),
                List.of(),
                false,
                null,
                null,
                List.of("main"),
                Map.of(),
                null,
                Map.of(),
                "model-a",
                true,
                List.of(),
                List.of()
        );
        User user = Mockito.mock(User.class);
        FlowModel flowModel = flowWithAiNodeModel("legacy");
        FlowModel resolvedFlow = flowWithAiNodeModel("model-a");
        RunModelResolution resolution = new RunModelResolution(
                resolvedFlow,
                List.of(new AcpModelInfo("model-a", "Model A", null)),
                "model-a",
                List.of(),
                List.of(new RunModelResolution.ModelReplacement("draft", "legacy", "model-a")),
                RunModelResolution.Confirmation.IMPLICIT
        );
        List<RunModelReplacementEntry> allReplacements = List.of(
                new RunModelReplacementEntry("draft", "legacy", "model-a")
        );
        RunModelResolutionService modelService = Mockito.mock(RunModelResolutionService.class);
        ReflectionTestUtils.setField(preparation, "runModelResolutionService", modelService);
        java.util.concurrent.atomic.AtomicReference<Object[]> capturedArgs = stubCreateRunCapturingArgs();
        arrangeSuccessfulModelResolutionLaunch(projectId, user, flowModel);
        Mockito.when(modelService.resolve(flowModel, "claude", "model-a", false)).thenReturn(resolution);
        Mockito.when(modelService.confirmReplacements(resolution, allReplacements))
                .thenReturn(resolution.withConfirmation(RunModelResolution.Confirmation.EXPLICIT));

        service.createRun(command, user);

        Mockito.verify(modelService).confirmReplacements(resolution, allReplacements);
        com.fasterxml.jackson.databind.JsonNode modelResolution = objectMapper.readTree((String) capturedArgs.get()[5]);
        Assertions.assertEquals("explicit", modelResolution.path("confirmation").asText());
    }

    @Test
    void createRunSkipsModelResolutionWhenFlowHasNoAiNodes() {
        UUID projectId = UUID.randomUUID();
        CreateRunCommand command = new CreateRunCommand(
                projectId,
                "main",
                "my-flow@1.0",
                "Implement feature",
                "run_console",
                "isolated_attempt_sessions",
                "local",
                null,
                null,
                Map.of(),
                List.of(),
                false,
                null,
                null,
                List.of("main"),
                Map.of(),
                null,
                Map.of(),
                "model-a",
                false,
                List.of(),
                List.of()
        );
        FlowModel flowModel = FlowModel.builder()
                .id("my-flow")
                .startNodeId("check")
                .nodes(List.of(
                        NodeModel.builder().id("check").nodeKind("command").instruction("make check").build(),
                        NodeModel.builder().id("done").nodeKind("terminal").build()
                ))
                .build();
        RunModelResolutionService modelService = Mockito.mock(RunModelResolutionService.class);
        ReflectionTestUtils.setField(preparation, "runModelResolutionService", modelService);
        java.util.concurrent.atomic.AtomicReference<Object[]> capturedArgs = stubCreateRunCapturingArgs();
        Project project = Project.builder()
                .id(projectId)
                .status(ProjectStatus.ACTIVE)
                .name("Project")
                .createdAt(Instant.now())
                .updatedAt(Instant.now())
                .build();
        FlowVersion flowVersion = FlowVersion.builder()
                .id(UUID.randomUUID())
                .flowId("my-flow")
                .version("1.0")
                .canonicalName("my-flow@1.0")
                .status(FlowStatus.PUBLISHED)
                .lifecycleStatus(FlowLifecycleStatus.ACTIVE)
                .codingAgent("claude")
                .title("My Flow")
                .startNodeId("check")
                .flowYaml("id: my-flow\n")
                .savedBy("admin")
                .savedAt(Instant.now())
                .build();
        Mockito.when(projectRepository.findById(projectId)).thenReturn(Optional.of(project));
        Mockito.when(createRunValidator.resolveLaunchSource("run_console")).thenReturn(RunLaunchSource.RUN_CONSOLE);
        Mockito.when(flowVersionRepository.findFirstByCanonicalName("my-flow@1.0"))
                .thenReturn(Optional.of(flowVersion));
        Mockito.when(catalogContentResolver.resolveFlowYaml(flowVersion)).thenReturn("id: my-flow\n");
        Mockito.when(flowYamlParser.parse("id: my-flow\n")).thenReturn(flowModel);
        Mockito.when(settingsService.isAllowParallelRuns()).thenReturn(true);
        Mockito.when(settingsService.getWorkspaceRoot()).thenReturn("/tmp/workspace");
        Mockito.when(createRunValidator.resolveAiSessionMode("isolated_attempt_sessions"))
                .thenReturn(AiSessionMode.ISOLATED_ATTEMPT_SESSIONS);
        Mockito.when(createRunValidator.resolvePublishMode("local")).thenReturn(RunPublishMode.LOCAL);
        Mockito.when(createRunValidator.resolveGateMode(null)).thenReturn(RunGateMode.REQUIRE_ALL_GATES);
        Mockito.when(createRunValidator.resolveWorkBranch(Mockito.any(), Mockito.isNull(), Mockito.eq("main"), Mockito.anyBoolean()))
                .thenReturn("run/work");
        Mockito.when(runWorkspacePaths.resolveRunWorkspaceRoot(Mockito.eq("/tmp/workspace"), Mockito.any()))
                .thenReturn(Path.of("/tmp/workspace/runs/run-1"));
        Mockito.when(identityPort.resolveActorId(null)).thenReturn("system");
        Mockito.when(clockPort.now()).thenReturn(Instant.parse("2026-07-11T00:00:00Z"));

        service.createRun(command, null);

        Mockito.verifyNoInteractions(modelService);
        Assertions.assertNull(capturedArgs.get()[5]);
    }

    @Test
    void createRunFailsWhenRequiredEnvMissing() {
        UUID projectId = UUID.randomUUID();
        CreateRunCommand command = new CreateRunCommand(
                projectId,
                "main",
                "my-flow@1.0",
                "Implement feature",
                "run_console",
                "isolated_attempt_sessions",
                "local",
                null,
                null,
                Map.of("ticket", "ABC-1"),
                false
        );

        Project project = Project.builder()
                .id(projectId)
                .status(ProjectStatus.ACTIVE)
                .name("Project")
                .createdAt(Instant.now())
                .updatedAt(Instant.now())
                .build();
        FlowVersion flowVersion = FlowVersion.builder()
                .id(UUID.randomUUID())
                .flowId("my-flow")
                .version("1.0")
                .canonicalName("my-flow@1.0")
                .status(FlowStatus.PUBLISHED)
                .lifecycleStatus(FlowLifecycleStatus.ACTIVE)
                .codingAgent("claude")
                .title("My Flow")
                .startNodeId("draft")
                .flowYaml("id: my-flow\n")
                .savedBy("admin")
                .savedAt(Instant.now())
                .build();
        FlowModel flowModel = FlowModel.builder()
                .id("my-flow")
                .startNodeId("draft")
                .nodes(List.of(
                        NodeModel.builder()
                                .id("draft")
                                .nodeKind("ai")
                                .instruction("Work with ${env.ticket} and ${env[\"team\"]}")
                                .build(),
                        NodeModel.builder().id("done").nodeKind("terminal").build()
                ))
                .build();

        Mockito.when(projectRepository.findById(projectId)).thenReturn(Optional.of(project));
        Mockito.when(flowVersionRepository.findFirstByCanonicalName("my-flow@1.0"))
                .thenReturn(Optional.of(flowVersion));
        Mockito.when(catalogContentResolver.resolveFlowYaml(flowVersion)).thenReturn("id: my-flow\n");
        Mockito.when(flowYamlParser.parse("id: my-flow\n")).thenReturn(flowModel);

        ValidationException ex = Assertions.assertThrows(ValidationException.class, () -> service.createRun(command, null));
        Assertions.assertTrue(ex.getMessage().contains("Missing env variables"));
        Assertions.assertTrue(ex.getMessage().contains("team"));
    }

    @Test
    void createRunStoresNormalizedSingleRepositoryFlowSnapshot() throws Exception {
        UUID projectId = UUID.randomUUID();
        CreateRunCommand command = new CreateRunCommand(
                projectId,
                "main",
                "my-flow@1.0",
                "Implement feature",
                "run_console",
                "isolated_attempt_sessions",
                "local",
                null,
                null,
                false
        );
        Project project = Project.builder()
                .id(projectId)
                .status(ProjectStatus.ACTIVE)
                .name("Project")
                .createdAt(Instant.now())
                .updatedAt(Instant.now())
                .build();
        FlowVersion flowVersion = FlowVersion.builder()
                .id(UUID.randomUUID())
                .flowId("my-flow")
                .version("1.0")
                .canonicalName("my-flow@1.0")
                .status(FlowStatus.PUBLISHED)
                .lifecycleStatus(FlowLifecycleStatus.ACTIVE)
                .codingAgent("codex")
                .title("My Flow")
                .startNodeId("draft")
                .flowYaml("id: my-flow\n")
                .savedBy("admin")
                .savedAt(Instant.now())
                .build();
        NodeModel draftNode = NodeModel.builder()
                .id("draft")
                .nodeKind("ai")
                .executionContext(List.of(
                        ExecutionContextEntry.builder()
                                .scope("project")
                                .path("docs/input.md")
                                .build(),
                        ExecutionContextEntry.builder()
                                .scope("run")
                                .path("notes/input.md")
                                .build()
                ))
                .producedArtifacts(List.of(PathRequirement.builder()
                        .scope("project")
                        .path("openspec/changes/*/proposal.md")
                        .build()))
                .expectedMutations(List.of(PathRequirement.builder()
                        .scope("project")
                        .path("./src\\main\\java\\App.java")
                        .build()))
                .build();
        FlowModel flowModel = FlowModel.builder()
                .id("my-flow")
                .startNodeId("draft")
                .nodes(List.of(draftNode))
                .build();

        flowModel.setGroups(List.of(new FlowGroupModel("specification", "Specification")));
        flowModel.setEnvFields(List.of(new ru.hgd.sdlc.application.catalog.workflow.result.FlowEnvFieldModel(
                "check_name", "Название проверки", "Например, Проверка Jenkins")));
        draftNode.setGroupId("specification");

        Mockito.when(projectRepository.findById(projectId)).thenReturn(Optional.of(project));
        Mockito.when(flowVersionRepository.findFirstByCanonicalName("my-flow@1.0"))
                .thenReturn(Optional.of(flowVersion));
        Mockito.when(catalogContentResolver.resolveFlowYaml(flowVersion)).thenReturn("id: my-flow\n");
        Mockito.when(flowYamlParser.parse("id: my-flow\n")).thenReturn(flowModel);
        Mockito.when(settingsService.isAllowParallelRuns()).thenReturn(true);
        Mockito.when(settingsService.getWorkspaceRoot()).thenReturn("/tmp/workspace");
        Mockito.when(createRunValidator.resolveLaunchSource("run_console")).thenReturn(RunLaunchSource.RUN_CONSOLE);
        Mockito.when(createRunValidator.normalizeBranch("main")).thenReturn("main");
        Mockito.when(createRunValidator.resolveAiSessionMode("isolated_attempt_sessions"))
                .thenReturn(AiSessionMode.ISOLATED_ATTEMPT_SESSIONS);
        Mockito.when(createRunValidator.resolvePublishMode("local")).thenReturn(RunPublishMode.LOCAL);
        Mockito.when(createRunValidator.resolveGateMode(null)).thenReturn(RunGateMode.REQUIRE_ALL_GATES);
        Mockito.when(createRunValidator.resolveWorkBranch(Mockito.any(), Mockito.isNull(), Mockito.eq("main"), Mockito.anyBoolean()))
                .thenReturn("main");
        Mockito.when(runWorkspacePaths.resolveRunWorkspaceRoot(Mockito.eq("/tmp/workspace"), Mockito.any()))
                .thenReturn(Path.of("/tmp/workspace/runs/run-1"));
        Mockito.when(identityPort.resolveActorId(null)).thenReturn("system");
        Mockito.when(clockPort.now()).thenReturn(Instant.parse("2026-07-11T00:00:00Z"));
        Mockito.when(runCreationTxService.createRun(
                Mockito.any(),
                Mockito.any(),
                Mockito.any(),
                Mockito.any(),
                Mockito.any(),
                Mockito.any(),
                Mockito.any(),
                Mockito.any(),
                Mockito.any(),
                Mockito.any(),
                Mockito.any(),
                Mockito.any(),
                Mockito.any(),
                Mockito.any(),
                Mockito.any(),
                Mockito.any(),
                Mockito.any(),
                Mockito.any(),
                Mockito.any(),
                Mockito.any(),
                Mockito.any(),
                Mockito.any(),
                Mockito.any(),
                Mockito.anyBoolean(),
                Mockito.any(),
                Mockito.any(),
                Mockito.any(),
                Mockito.any(),
                Mockito.any(),
                Mockito.any(),
                Mockito.any(),
                Mockito.isNull(),
                Mockito.any(),
                Mockito.isNull()
        )).thenAnswer((invocation) -> RunEntity.builder()
                .id(invocation.getArgument(0))
                .flowSnapshotJson(invocation.getArgument(4))
                .status(RunStatus.CREATED)
                .build());

        service.createRun(command, null);

        ArgumentCaptor<String> flowSnapshotCaptor = ArgumentCaptor.forClass(String.class);
        Mockito.verify(runCreationTxService).createRun(
                Mockito.any(),
                Mockito.eq(projectId),
                Mockito.eq("main"),
                Mockito.eq("my-flow@1.0"),
                flowSnapshotCaptor.capture(),
                Mockito.isNull(),
                Mockito.eq(RunLaunchSource.RUN_CONSOLE),
                Mockito.eq(AiSessionMode.ISOLATED_ATTEMPT_SESSIONS),
                Mockito.isNull(),
                Mockito.eq(RunPublishMode.LOCAL),
                Mockito.eq("main"),
                Mockito.any(),
                Mockito.any(),
                Mockito.any(),
                Mockito.eq("draft"),
                Mockito.eq("Implement feature"),
                Mockito.any(),
                Mockito.any(),
                Mockito.any(),
                Mockito.eq(Path.of("/tmp/workspace/runs/run-1").toString()),
                Mockito.eq("system"),
                Mockito.eq(Instant.parse("2026-07-11T00:00:00Z")),
                Mockito.eq(RunGateMode.REQUIRE_ALL_GATES),
                Mockito.eq(false),
                Mockito.isNull(),
                Mockito.isNull(),
                Mockito.any(),
                Mockito.isNull(),
                Mockito.any(),
                Mockito.any(),
                Mockito.any(),
                Mockito.isNull(),
                Mockito.any(),
                Mockito.isNull()
        );
        FlowModel savedSnapshot = objectMapper.readValue(flowSnapshotCaptor.getValue(), FlowModel.class);
        NodeModel savedNode = savedSnapshot.getNodes().getFirst();

        Assertions.assertEquals(List.of(new FlowGroupModel("specification", "Specification")), savedSnapshot.getGroups());
        Assertions.assertEquals("specification", savedNode.getGroupId());
        Assertions.assertEquals(flowModel.getEnvFields(), savedSnapshot.getEnvFields());
        Assertions.assertEquals("main/docs/input.md", savedNode.getExecutionContext().getFirst().getPath());
        Assertions.assertEquals("notes/input.md", savedNode.getExecutionContext().get(1).getPath());
        Assertions.assertEquals("main/openspec/changes/*/proposal.md", savedNode.getProducedArtifacts().getFirst().getPath());
        Assertions.assertEquals("main/src/main/java/App.java", savedNode.getExpectedMutations().getFirst().getPath());
        verifyRunRepositoriesPassedToCreateRun((List<RunRepositoryEntity> repositories) ->
                repositories.size() == 1
                        && "main".equals(repositories.getFirst().getAlias())
                        && "main".equals(repositories.getFirst().getTargetBranch())
                        && "main".equals(repositories.getFirst().getWorkBranch())
        );
    }

    @Test
    void createRunUsesProjectRepositoryDefaultBranchesWhenTargetBranchMissing() {
        UUID projectId = UUID.randomUUID();
        List<ProjectRepositoryEntity> repositories = List.of(
                projectRepository(projectId, "main", "https://git.example.com/main.git", "trunk"),
                projectRepository(projectId, "frontend", "https://git.example.com/frontend.git", "develop")
        );
        arrangeSuccessfulCreateRun(projectId, repositories);
        CreateRunCommand command = new CreateRunCommand(
                projectId,
                null,
                "my-flow@1.0",
                "Implement feature",
                "run_console",
                "isolated_attempt_sessions",
                "local",
                null,
                null,
                Map.of(),
                List.of(),
                false,
                null,
                null,
                List.of("main", "frontend"),
                Map.of(),
                Map.of()
        );

        service.createRun(command, null);

        Mockito.verify(runCreationTxService).createRun(
                Mockito.any(),
                Mockito.eq(projectId),
                Mockito.eq("trunk"),
                Mockito.eq("my-flow@1.0"),
                Mockito.any(),
                Mockito.isNull(),
                Mockito.eq(RunLaunchSource.RUN_CONSOLE),
                Mockito.eq(AiSessionMode.ISOLATED_ATTEMPT_SESSIONS),
                Mockito.isNull(),
                Mockito.eq(RunPublishMode.LOCAL),
                Mockito.eq("run/work"),
                Mockito.any(),
                Mockito.any(),
                Mockito.any(),
                Mockito.eq("draft"),
                Mockito.eq("Implement feature"),
                Mockito.any(),
                Mockito.any(),
                Mockito.any(),
                Mockito.eq(Path.of("/tmp/workspace/runs/run-1").toString()),
                Mockito.eq("system"),
                Mockito.eq(Instant.parse("2026-07-11T00:00:00Z")),
                Mockito.eq(RunGateMode.REQUIRE_ALL_GATES),
                Mockito.eq(false),
                Mockito.isNull(),
                Mockito.isNull(),
                Mockito.any(),
                Mockito.isNull(),
                Mockito.any(),
                Mockito.any(),
                Mockito.any(),
                Mockito.isNull(),
                Mockito.any(),
                Mockito.isNull()
        );
        verifyRunRepositoriesPassedToCreateRun((List<RunRepositoryEntity> saved) ->
                saved.size() == 2
                        && saved.stream().anyMatch(repo -> "main".equals(repo.getAlias())
                                && "trunk".equals(repo.getTargetBranch()))
                        && saved.stream().anyMatch(repo -> "frontend".equals(repo.getAlias())
                                && "develop".equals(repo.getTargetBranch()))
        );
    }

    @Test
    void createRunReturnsMcpWarningWhenReferencedServerMissing() throws Exception {
        UUID projectId = UUID.randomUUID();
        arrangeSuccessfulCreateRun(projectId, List.of(
                projectRepository(projectId, "main", "https://git.example.com/main.git", "main")
        ));
        FlowModel flowModel = FlowModel.builder()
                .id("my-flow")
                .startNodeId("draft")
                .nodes(List.of(
                        NodeModel.builder()
                                .id("draft")
                                .nodeKind("ai")
                                .instruction("Implement")
                                .mcpRefs(List.of("GitHub", "missing"))
                                .build(),
                        NodeModel.builder().id("done").nodeKind("terminal").build()
                ))
                .build();
        Mockito.when(flowYamlParser.parse("id: my-flow\n")).thenReturn(flowModel);
        CreateRunCommand command = new CreateRunCommand(
                projectId,
                null,
                "my-flow@1.0",
                "Implement feature",
                "run_console",
                "isolated_attempt_sessions",
                "local",
                null,
                null,
                Map.of(),
                List.of(),
                false,
                null,
                null,
                List.of("main"),
                Map.of(),
                Map.of()
        );

        McpServerSettingsRepository mcpRepository = Mockito.mock(McpServerSettingsRepository.class);
        Mockito.when(mcpRepository.findGlobal()).thenReturn(List.of(McpServerSettingEntity.builder()
                .id(UUID.randomUUID())
                .canonicalName("github")
                .enabled(true)
                .transport(McpTransport.STDIO)
                .configJson("{\"connection\":{\"type\":\"LOCAL_COMMAND\",\"command\":\"npx\"}}")
                .requiredEnvJson("[]")
                .build()));
        ValidationException error = Assertions.assertThrows(ValidationException.class,
                () -> serviceWithMcp(mcpRepository).createRun(command, null));
        Assertions.assertTrue(error.getMessage().contains("MCP ref 'missing' unavailable for project"));
    }

    @Test
    void singleRepositoryFlowUsesFlowRepositoryAliasWhenMultipleRepositoriesAreSelected() throws Exception {
        UUID projectId = UUID.randomUUID();
        List<ProjectRepositoryEntity> repositories = List.of(
                projectRepository(projectId, "api", "git@example.com:org/api.git", "main"),
                projectRepository(projectId, "web", "git@example.com:org/web.git", "develop")
        );
        arrangeSuccessfulCreateRun(projectId, repositories);
        Mockito.when(flowYamlParser.parse("id: my-flow\n")).thenReturn(FlowModel.builder()
                .id("my-flow")
                .startNodeId("draft")
                .multirepository(false)
                .nodes(List.of(
                        NodeModel.builder()
                                .id("draft")
                                .nodeKind("ai")
                                .instruction("Implement")
                                .expectedMutations(List.of(PathRequirement.builder()
                                        .scope("project")
                                        .path("src/App.java")
                                        .build()))
                                .build(),
                        NodeModel.builder().id("done").nodeKind("terminal").build()
                ))
                .build());
        Mockito.when(multirepoFlowPathService.extractProjectPathAliases(Mockito.any())).thenReturn(Set.of());

        CreateRunCommand command = new CreateRunCommand(
                projectId,
                null,
                "my-flow@1.0",
                "Implement feature",
                "run_console",
                "isolated_attempt_sessions",
                "local",
                null,
                null,
                Map.of(),
                List.of(),
                false,
                null,
                null,
                List.of("api", "web"),
                Map.of(),
                "web",
                Map.of()
        );

        service.createRun(command, null);

        ArgumentCaptor<String> flowSnapshotCaptor = ArgumentCaptor.forClass(String.class);
        Mockito.verify(runCreationTxService).createRun(
                Mockito.any(),
                Mockito.eq(projectId),
                Mockito.eq("develop"),
                Mockito.eq("my-flow@1.0"),
                flowSnapshotCaptor.capture(),
                Mockito.isNull(),
                Mockito.eq(RunLaunchSource.RUN_CONSOLE),
                Mockito.eq(AiSessionMode.ISOLATED_ATTEMPT_SESSIONS),
                Mockito.isNull(),
                Mockito.eq(RunPublishMode.LOCAL),
                Mockito.eq("run/work"),
                Mockito.any(),
                Mockito.any(),
                Mockito.any(),
                Mockito.eq("draft"),
                Mockito.eq("Implement feature"),
                Mockito.any(),
                Mockito.any(),
                Mockito.any(),
                Mockito.eq(Path.of("/tmp/workspace/runs/run-1").toString()),
                Mockito.eq("system"),
                Mockito.eq(Instant.parse("2026-07-11T00:00:00Z")),
                Mockito.eq(RunGateMode.REQUIRE_ALL_GATES),
                Mockito.eq(false),
                Mockito.isNull(),
                Mockito.isNull(),
                Mockito.any(),
                Mockito.isNull(),
                Mockito.any(),
                Mockito.any(),
                Mockito.any(),
                Mockito.isNull(),
                Mockito.any(),
                Mockito.isNull()
        );
        FlowModel savedSnapshot = objectMapper.readValue(flowSnapshotCaptor.getValue(), FlowModel.class);
        Assertions.assertEquals(
                "web/src/App.java",
                savedSnapshot.getNodes().getFirst().getExpectedMutations().getFirst().getPath()
        );
        verifyRunRepositoriesPassedToCreateRun((List<RunRepositoryEntity> saved) ->
                saved.size() == 2
                        && saved.stream().anyMatch(repo -> "api".equals(repo.getAlias()))
                        && saved.stream().anyMatch(repo -> "web".equals(repo.getAlias()))
        );
    }

    @Test
    void singleRepositoryFlowStoresSelectedRepositoryAliasSnapshot() {
        UUID projectId = UUID.randomUUID();
        List<ProjectRepositoryEntity> repositories = List.of(
                projectRepository(projectId, "api", "git@example.com:org/api.git", "develop")
        );
        arrangeSuccessfulCreateRun(projectId, repositories);

        CreateRunCommand command = new CreateRunCommand(
                projectId,
                null,
                "my-flow@1.0",
                "Implement feature",
                "run_console",
                "isolated_attempt_sessions",
                "local",
                null,
                null,
                Map.of(),
                List.of(),
                false,
                null,
                null,
                List.of("api"),
                Map.of(),
                Map.of()
        );

        service.createRun(command, null);

        verifyRunRepositoriesPassedToCreateRun((List<RunRepositoryEntity> saved) ->
                saved.size() == 1
                        && "api".equals(saved.getFirst().getAlias())
                        && "develop".equals(saved.getFirst().getTargetBranch())
        );
    }

    @Test
    void createRunStoresRepositoryBranchOverridesAsEffectiveBranches() {
        UUID projectId = UUID.randomUUID();
        List<ProjectRepositoryEntity> repositories = List.of(
                projectRepository(projectId, "main", "https://git.example.com/main.git", "trunk"),
                projectRepository(projectId, "frontend", "https://git.example.com/frontend.git", "develop")
        );
        arrangeSuccessfulCreateRun(projectId, repositories);
        CreateRunCommand command = new CreateRunCommand(
                projectId,
                null,
                "my-flow@1.0",
                "Implement feature",
                "run_console",
                "isolated_attempt_sessions",
                "local",
                null,
                null,
                Map.of(),
                List.of(),
                false,
                null,
                null,
                List.of("main", "frontend"),
                Map.of(),
                Map.of("frontend", "release/ui")
        );

        service.createRun(command, null);

        verifyRunRepositoriesPassedToCreateRun((List<RunRepositoryEntity> saved) ->
                saved.size() == 2
                        && saved.stream().anyMatch(repo -> "main".equals(repo.getAlias())
                                && "trunk".equals(repo.getTargetBranch()))
                        && saved.stream().anyMatch(repo -> "frontend".equals(repo.getAlias())
                                && "release/ui".equals(repo.getTargetBranch()))
        );
    }

    @Test
    void createRunAllowsExtraSelectedRepositoriesAsContextOnly() {
        UUID projectId = UUID.randomUUID();
        List<ProjectRepositoryEntity> repositories = List.of(
                projectRepository(projectId, "api", "https://git.example.com/api.git", "develop"),
                projectRepository(projectId, "docs", "https://git.example.com/docs.git", "main")
        );
        arrangeSuccessfulCreateRun(projectId, repositories);
        Mockito.when(multirepoFlowPathService.extractProjectPathAliases(Mockito.any()))
                .thenReturn(java.util.Set.of("backend"));
        CreateRunCommand command = new CreateRunCommand(
                projectId,
                null,
                "my-flow@1.0",
                "Implement feature",
                "run_console",
                "isolated_attempt_sessions",
                "local",
                null,
                null,
                Map.of(),
                List.of(),
                false,
                null,
                null,
                List.of("api", "docs"),
                Map.of("backend", "api"),
                Map.of()
        );

        service.createRun(command, null);

        Mockito.verify(multirepoFlowPathService).validateAliasMapping(
                Mockito.eq(java.util.Set.of("backend")),
                Mockito.eq(java.util.Set.of("api", "docs")),
                Mockito.eq(Map.of("backend", "api"))
        );
        verifyRunRepositoriesPassedToCreateRun((List<RunRepositoryEntity> saved) ->
                saved.size() == 2
                        && saved.stream().anyMatch(repo -> "api".equals(repo.getAlias()))
                        && saved.stream().anyMatch(repo -> "docs".equals(repo.getAlias()))
        );
    }

    @Test
    void createRunPrefersRepositoryOverrideOverLegacyTargetBranchForPrimary() {
        UUID projectId = UUID.randomUUID();
        List<ProjectRepositoryEntity> repositories = List.of(
                projectRepository(projectId, "main", "https://git.example.com/main.git", "trunk"),
                projectRepository(projectId, "frontend", "https://git.example.com/frontend.git", "develop")
        );
        arrangeSuccessfulCreateRun(projectId, repositories);
        CreateRunCommand command = new CreateRunCommand(
                projectId,
                "legacy-main",
                "my-flow@1.0",
                "Implement feature",
                "run_console",
                "isolated_attempt_sessions",
                "local",
                null,
                null,
                Map.of(),
                List.of(),
                false,
                null,
                null,
                List.of("main", "frontend"),
                Map.of(),
                Map.of("main", "release/main")
        );

        service.createRun(command, null);

        Mockito.verify(runCreationTxService).createRun(
                Mockito.any(),
                Mockito.eq(projectId),
                Mockito.eq("release/main"),
                Mockito.eq("my-flow@1.0"),
                Mockito.any(),
                Mockito.isNull(),
                Mockito.eq(RunLaunchSource.RUN_CONSOLE),
                Mockito.eq(AiSessionMode.ISOLATED_ATTEMPT_SESSIONS),
                Mockito.isNull(),
                Mockito.eq(RunPublishMode.LOCAL),
                Mockito.eq("run/work"),
                Mockito.any(),
                Mockito.any(),
                Mockito.any(),
                Mockito.eq("draft"),
                Mockito.eq("Implement feature"),
                Mockito.any(),
                Mockito.any(),
                Mockito.any(),
                Mockito.eq(Path.of("/tmp/workspace/runs/run-1").toString()),
                Mockito.eq("system"),
                Mockito.eq(Instant.parse("2026-07-11T00:00:00Z")),
                Mockito.eq(RunGateMode.REQUIRE_ALL_GATES),
                Mockito.eq(false),
                Mockito.isNull(),
                Mockito.isNull(),
                Mockito.any(),
                Mockito.isNull(),
                Mockito.any(),
                Mockito.any(),
                Mockito.any(),
                Mockito.isNull(),
                Mockito.any(),
                Mockito.isNull()
        );
        verifyRunRepositoriesPassedToCreateRun((List<RunRepositoryEntity> saved) ->
                saved.stream().anyMatch(repo -> "main".equals(repo.getAlias())
                        && "release/main".equals(repo.getTargetBranch()))
        );
    }

    @Test
    void createRunRejectsRepositoryBranchOverrideForUnselectedAlias() {
        UUID projectId = UUID.randomUUID();
        List<ProjectRepositoryEntity> repositories = List.of(
                projectRepository(projectId, "main", "https://git.example.com/main.git", "trunk")
        );
        arrangeSuccessfulCreateRun(projectId, repositories);
        CreateRunCommand command = new CreateRunCommand(
                projectId,
                null,
                "my-flow@1.0",
                "Implement feature",
                "run_console",
                "isolated_attempt_sessions",
                "local",
                null,
                null,
                Map.of(),
                List.of(),
                false,
                null,
                null,
                List.of("main"),
                Map.of(),
                Map.of("frontend", "release/ui")
        );

        ValidationException ex = Assertions.assertThrows(ValidationException.class, () -> service.createRun(command, null));

        Assertions.assertEquals("repository_branch_overrides contains unselected alias: frontend", ex.getMessage());
    }

    @ParameterizedTest
    @ValueSource(strings = {"absent", "committed", "unavailable"})
    void createRunDeletesFreshWorkspaceOnlyAfterConfirmedAbsence(String outcome) throws Exception {
        UUID projectId = UUID.randomUUID();
        arrangeSuccessfulCreateRun(projectId, List.of(
                projectRepository(projectId, "main", "https://git.example.com/main.git", "main")
        ));
        RuntimeException insertFailure = new IllegalStateException("insert failed");
        Mockito.when(runCreationTxService.createRun(
                Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(),
                Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(),
                Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(),
                Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(), Mockito.anyBoolean(), Mockito.any(), Mockito.any(),
                Mockito.any(), Mockito.any(),
                Mockito.any(),
                Mockito.any(),
                Mockito.any(),
                Mockito.isNull(),
                Mockito.any(),
                Mockito.isNull()
        )).thenThrow(insertFailure);
        if (outcome.equals("unavailable")) {
            Mockito.when(runCreationTxService.isRunAbsentAfterCreation(Mockito.any(), Mockito.any()))
                    .thenThrow(new IllegalStateException("database unavailable"));
        } else {
            Mockito.when(runCreationTxService.isRunAbsentAfterCreation(Mockito.any(), Mockito.any()))
                    .thenReturn(outcome.equals("absent"));
        }
        Path runRoot = Path.of("/tmp/workspace/runs/run-1");
        Path userCtxDir = runRoot.resolve(".hgsdlc/user_ctx");
        Mockito.when(workspaceFs.exists(runRoot)).thenReturn(true);
        Mockito.when(workspacePort.listDescendantsReverse(runRoot))
                .thenReturn(List.of(userCtxDir.resolve("spec.md"), userCtxDir, runRoot.resolve(".hgsdlc")));
        CreateRunCommand command = new CreateRunCommand(
                projectId,
                null,
                "my-flow@1.0",
                "Implement feature",
                "run_console",
                "isolated_attempt_sessions",
                "local",
                null,
                null,
                Map.of(),
                List.of(),
                false,
                null,
                null,
                List.of("main"),
                Map.of(),
                Map.of()
        );

        RuntimeException thrown = Assertions.assertThrows(RuntimeException.class, () -> service.createRun(command, null));

        Assertions.assertSame(insertFailure, thrown);
        if (!outcome.equals("absent")) {
            Mockito.verify(workspacePort, Mockito.never()).deleteIfExists(Mockito.any());
            return;
        }
        Mockito.verify(workspacePort).deleteIfExists(userCtxDir.resolve("spec.md"));
        Mockito.verify(workspacePort).deleteIfExists(userCtxDir);
        Mockito.verify(workspacePort).deleteIfExists(runRoot.resolve(".hgsdlc"));
        Mockito.verify(workspacePort).deleteIfExists(runRoot);
    }

    @Test
    void createRunSkipsWorkspaceCleanupWhenRunRootWasNeverCreated() throws Exception {
        UUID projectId = UUID.randomUUID();
        arrangeSuccessfulCreateRun(projectId, List.of(
                projectRepository(projectId, "main", "https://git.example.com/main.git", "main")
        ));
        Mockito.doThrow(new ValidationException("too many user files (max 10)"))
                .when(runUserFilePreparation).prepareUserFiles(Mockito.anyList());
        CreateRunCommand command = new CreateRunCommand(
                projectId,
                null,
                "my-flow@1.0",
                "Implement feature",
                "run_console",
                "isolated_attempt_sessions",
                "local",
                null,
                null,
                Map.of(),
                List.of(),
                false,
                null,
                null,
                List.of("main"),
                Map.of(),
                Map.of()
        );

        ValidationException ex = Assertions.assertThrows(ValidationException.class, () -> service.createRun(command, null));

        Assertions.assertEquals("too many user files (max 10)", ex.getMessage());
        Mockito.verify(workspacePort, Mockito.never()).listDescendantsReverse(Mockito.any());
        Mockito.verify(workspacePort, Mockito.never()).deleteIfExists(Mockito.any());
    }

    @Test
    void createRunAppendsUserFilesAuditWithHumanActorAfterInsert() throws Exception {
        UUID projectId = UUID.randomUUID();
        arrangeSuccessfulCreateRun(projectId, List.of(
                projectRepository(projectId, "main", "https://git.example.com/main.git", "main")
        ));
        java.util.concurrent.atomic.AtomicReference<Object[]> capturedArgs = stubCreateRunCapturingArgs();
        Mockito.when(runUserFileService.materializeUserFiles(Mockito.any(), Mockito.anyList()))
                .thenReturn(List.of(new RunUserFileService.StoredUserFile(
                        List.of(".hgsdlc/user_ctx/spec.md"), "spec.md", 11L, "abc123"
                )));
        CreateRunCommand command = new CreateRunCommand(
                projectId,
                null,
                "my-flow@1.0",
                "Implement feature",
                "run_console",
                "isolated_attempt_sessions",
                "local",
                null,
                null,
                Map.of(),
                List.of(),
                false,
                null,
                null,
                List.of("main"),
                Map.of(),
                Map.of()
        );

        service.createRun(command, null);

        Mockito.verify(auditTxService).appendAudit(
                Mockito.any(),
                Mockito.isNull(),
                Mockito.isNull(),
                Mockito.eq("user_files_attached"),
                Mockito.eq(ActorType.HUMAN),
                Mockito.eq("system"),
                Mockito.argThat(payload -> payload instanceof List<?> files
                        && files.size() == 1
                        && files.getFirst() instanceof Map<?, ?> file
                        && "spec.md".equals(file.get("name"))
                        && Long.valueOf(11L).equals(file.get("size_bytes"))
                        && "abc123".equals(file.get("sha256")))
        );
        Assertions.assertTrue(((String) capturedArgs.get()[18]).contains(".hgsdlc/user_ctx/spec.md"));
    }

    @Test
    void createRunSurvivesUserFilesAuditFailure() {
        UUID projectId = UUID.randomUUID();
        arrangeSuccessfulCreateRun(projectId, List.of(
                projectRepository(projectId, "main", "https://git.example.com/main.git", "main")
        ));
        Mockito.when(runUserFileService.materializeUserFiles(Mockito.any(), Mockito.anyList()))
                .thenReturn(List.of(new RunUserFileService.StoredUserFile(
                        List.of(".hgsdlc/user_ctx/spec.md"), "spec.md", 11L, "abc123"
                )));
        Mockito.doThrow(new RuntimeException("audit down"))
                .when(auditTxService)
                .appendAudit(
                        Mockito.any(),
                        Mockito.isNull(),
                        Mockito.isNull(),
                        Mockito.eq("user_files_attached"),
                        Mockito.any(),
                        Mockito.any(),
                        Mockito.any()
                );
        CreateRunCommand command = new CreateRunCommand(
                projectId,
                null,
                "my-flow@1.0",
                "Implement feature",
                "run_console",
                "isolated_attempt_sessions",
                "local",
                null,
                null,
                Map.of(),
                List.of(),
                false,
                null,
                null,
                List.of("main"),
                Map.of(),
                Map.of()
        );

        RunEntity run = Assertions.assertDoesNotThrow(() -> service.createRun(command, null));

        Assertions.assertEquals(RunStatus.CREATED, run.getStatus());
        verifyRunRepositoriesPassedToCreateRun(saved -> !saved.isEmpty());
    }

    @Test
    void createRunAllowsSharedRunSessionForCodexWithoutPreGeneratedSessionId() {
        UUID projectId = UUID.randomUUID();
        CreateRunCommand command = new CreateRunCommand(
                projectId,
                "main",
                "codex-flow@1.0",
                "Implement feature",
                "run_console",
                "shared_run_session",
                "local",
                null,
                null,
                false
        );

        Project project = Project.builder()
                .id(projectId)
                .status(ProjectStatus.ACTIVE)
                .name("Project")
                .createdAt(Instant.now())
                .updatedAt(Instant.now())
                .build();
        FlowVersion flowVersion = FlowVersion.builder()
                .id(UUID.randomUUID())
                .flowId("codex-flow")
                .version("1.0")
                .canonicalName("codex-flow@1.0")
                .status(FlowStatus.PUBLISHED)
                .lifecycleStatus(FlowLifecycleStatus.ACTIVE)
                .codingAgent("codex")
                .title("Codex Flow")
                .startNodeId("start")
                .flowYaml("id: codex-flow\n")
                .savedBy("admin")
                .savedAt(Instant.now())
                .build();
        FlowModel flowModel = FlowModel.builder()
                .id("codex-flow")
                .startNodeId("start")
                .nodes(List.of(NodeModel.builder().id("start").nodeKind("terminal").build()))
                .build();

        Mockito.when(projectRepository.findById(projectId)).thenReturn(Optional.of(project));
        Mockito.when(flowVersionRepository.findFirstByCanonicalName("codex-flow@1.0"))
                .thenReturn(Optional.of(flowVersion));
        Mockito.when(catalogContentResolver.resolveFlowYaml(flowVersion)).thenReturn("id: codex-flow\n");
        Mockito.when(flowYamlParser.parse("id: codex-flow\n")).thenReturn(flowModel);
        Mockito.when(createRunValidator.resolveAiSessionMode("shared_run_session"))
                .thenReturn(AiSessionMode.SHARED_RUN_SESSION);
        Mockito.when(settingsService.isAllowParallelRuns()).thenReturn(true);
        Mockito.when(settingsService.getWorkspaceRoot()).thenReturn("/tmp/workspace");
        Mockito.when(createRunValidator.resolveLaunchSource("run_console")).thenReturn(RunLaunchSource.RUN_CONSOLE);
        Mockito.when(createRunValidator.normalizeBranch("main")).thenReturn("main");
        Mockito.when(createRunValidator.resolvePublishMode("local")).thenReturn(RunPublishMode.LOCAL);
        Mockito.when(createRunValidator.resolveGateMode(null)).thenReturn(RunGateMode.REQUIRE_ALL_GATES);
        Mockito.when(createRunValidator.resolveWorkBranch(Mockito.any(), Mockito.isNull(), Mockito.eq("main"), Mockito.anyBoolean()))
                .thenReturn("main");
        Mockito.when(runWorkspacePaths.resolveRunWorkspaceRoot(Mockito.eq("/tmp/workspace"), Mockito.any()))
                .thenReturn(Path.of("/tmp/workspace/runs/run-1"));
        Mockito.when(identityPort.resolveActorId(null)).thenReturn("system");
        Mockito.when(clockPort.now()).thenReturn(Instant.parse("2026-07-11T00:00:00Z"));
        Mockito.when(runCreationTxService.createRun(
                Mockito.any(),
                Mockito.any(),
                Mockito.any(),
                Mockito.any(),
                Mockito.any(),
                Mockito.any(),
                Mockito.any(),
                Mockito.any(),
                Mockito.any(),
                Mockito.any(),
                Mockito.any(),
                Mockito.any(),
                Mockito.any(),
                Mockito.any(),
                Mockito.any(),
                Mockito.any(),
                Mockito.any(),
                Mockito.any(),
                Mockito.any(),
                Mockito.any(),
                Mockito.any(),
                Mockito.any(),
                Mockito.any(),
                Mockito.anyBoolean(),
                Mockito.any(),
                Mockito.any(),
                Mockito.any(),
                Mockito.any(),
                Mockito.any(),
                Mockito.any(),
                Mockito.any(),
                Mockito.isNull(),
                Mockito.any(),
                Mockito.isNull()
        )).thenAnswer(invocation -> RunEntity.builder()
                .id(invocation.getArgument(0))
                .aiSessionMode(invocation.getArgument(7))
                .runSessionId(invocation.getArgument(8))
                .status(RunStatus.CREATED)
                .build());

        service.createRun(command, null);

        Mockito.verify(runCreationTxService).createRun(
                Mockito.any(),
                Mockito.eq(projectId),
                Mockito.eq("main"),
                Mockito.eq("codex-flow@1.0"),
                Mockito.any(),
                Mockito.isNull(),
                Mockito.eq(RunLaunchSource.RUN_CONSOLE),
                Mockito.eq(AiSessionMode.SHARED_RUN_SESSION),
                Mockito.isNull(),
                Mockito.eq(RunPublishMode.LOCAL),
                Mockito.eq("main"),
                Mockito.eq(RunPublishStatus.PENDING),
                Mockito.eq(RunPublishStatus.SKIPPED),
                Mockito.eq(RunPublishStatus.SKIPPED),
                Mockito.eq("start"),
                Mockito.eq("Implement feature"),
                Mockito.any(),
                Mockito.any(),
                Mockito.any(),
                Mockito.any(),
                Mockito.eq("system"),
                Mockito.eq(Instant.parse("2026-07-11T00:00:00Z")),
                Mockito.eq(RunGateMode.REQUIRE_ALL_GATES),
                Mockito.eq(false),
                Mockito.isNull(),
                Mockito.isNull(),
                Mockito.any(),
                Mockito.isNull(),
                Mockito.any(),
                Mockito.any(),
                Mockito.any(),
                Mockito.isNull(),
                Mockito.any(),
                Mockito.isNull()
        );
    }

    private FlowModel flowWithAiNodeModel(String aiModel) {
        return FlowModel.builder()
                .id("my-flow")
                .startNodeId("draft")
                .nodes(List.of(
                        NodeModel.builder().id("draft").nodeKind("ai").model(aiModel).instruction("Implement").build(),
                        NodeModel.builder().id("done").nodeKind("terminal").build()
                ))
                .build();
    }

    /**
     * M1 (tx audit): repo-биндинги уезжают в канонический createRun одной транзакцией с run-строкой,
     * поэтому их содержание проверяем в аргументах createRun (позиция repositories), а не в saveAll.
     */
    private void verifyRunRepositoriesPassedToCreateRun(
            org.mockito.ArgumentMatcher<List<RunRepositoryEntity>> repositoriesMatcher
    ) {
        Mockito.verify(runCreationTxService).createRun(
                Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(),
                Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(),
                Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(),
                Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(), Mockito.anyBoolean(), Mockito.any(), Mockito.any(),
                Mockito.argThat(repositoriesMatcher), Mockito.any(),
                Mockito.any(),
                Mockito.any(),
                Mockito.any(),
                Mockito.isNull(),
                Mockito.any(),
                Mockito.isNull()
        );
    }

    private java.util.concurrent.atomic.AtomicReference<Object[]> stubCreateRunCapturingArgs() {
        java.util.concurrent.atomic.AtomicReference<Object[]> captured = new java.util.concurrent.atomic.AtomicReference<>();
        Mockito.when(runCreationTxService.createRun(
                Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(),
                Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(),
                Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(),
                Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(), Mockito.anyBoolean(), Mockito.any(), Mockito.any(),
                Mockito.any(), Mockito.any(),
                Mockito.any(),
                Mockito.any(),
                Mockito.any(),
                Mockito.isNull(),
                Mockito.any(),
                Mockito.isNull()
        )).thenAnswer(invocation -> {
            captured.set(invocation.getArguments());
            return RunEntity.builder()
                    .id(invocation.getArgument(0))
                    .status(RunStatus.CREATED)
                    .mcpSnapshotJson(invocation.getArgument(27))
                    .build();
        });
        return captured;
    }

    private void arrangeSuccessfulModelResolutionLaunch(UUID projectId, User user, FlowModel flowModel) {
        Project project = Project.builder()
                .id(projectId)
                .status(ProjectStatus.ACTIVE)
                .name("Project")
                .createdAt(Instant.now())
                .updatedAt(Instant.now())
                .build();
        FlowVersion flowVersion = FlowVersion.builder()
                .id(UUID.randomUUID())
                .flowId("my-flow")
                .version("1.0")
                .canonicalName("my-flow@1.0")
                .status(FlowStatus.PUBLISHED)
                .lifecycleStatus(FlowLifecycleStatus.ACTIVE)
                .codingAgent("claude")
                .title("My Flow")
                .startNodeId("draft")
                .flowYaml("id: my-flow\n")
                .savedBy("admin")
                .savedAt(Instant.now())
                .build();
        Mockito.when(createRunValidator.resolveLaunchSource("run_console")).thenReturn(RunLaunchSource.RUN_CONSOLE);
        Mockito.when(authorizationService.requireLaunchFromRunConsole(projectId, user)).thenReturn(project);
        Mockito.when(flowVersionRepository.findFirstByCanonicalName("my-flow@1.0"))
                .thenReturn(Optional.of(flowVersion));
        Mockito.when(catalogContentResolver.resolveFlowYaml(flowVersion)).thenReturn("id: my-flow\n");
        Mockito.when(flowYamlParser.parse("id: my-flow\n")).thenReturn(flowModel);
        Mockito.when(settingsService.isAllowParallelRuns()).thenReturn(true);
        Mockito.when(settingsService.getWorkspaceRoot()).thenReturn("/tmp/workspace");
        Mockito.when(createRunValidator.resolveAiSessionMode("isolated_attempt_sessions"))
                .thenReturn(AiSessionMode.ISOLATED_ATTEMPT_SESSIONS);
        Mockito.when(createRunValidator.resolvePublishMode("local")).thenReturn(RunPublishMode.LOCAL);
        Mockito.when(createRunValidator.resolveGateMode(null)).thenReturn(RunGateMode.REQUIRE_ALL_GATES);
        Mockito.when(createRunValidator.resolveWorkBranch(Mockito.any(), Mockito.isNull(), Mockito.eq("main"), Mockito.anyBoolean()))
                .thenReturn("run/work");
        Mockito.when(runWorkspacePaths.resolveRunWorkspaceRoot(Mockito.eq("/tmp/workspace"), Mockito.any()))
                .thenReturn(Path.of("/tmp/workspace/runs/run-1"));
        Mockito.when(identityPort.resolveActorId(user)).thenReturn("dev");
        Mockito.when(clockPort.now()).thenReturn(Instant.parse("2026-07-11T00:00:00Z"));
    }

    @Test
    void debugRunCapturesSourceTreeBeforeRuntimeModelChanges() throws Exception {
        UUID projectId = UUID.randomUUID();
        arrangeSuccessfulCreateRun(projectId, List.of(
                projectRepository(projectId, "main", "https://git.example.com/main.git", "main")));
        Mockito.when(flowYamlParser.parseNormalizedTree("id: my-flow\n"))
                .thenReturn(objectMapper.readTree("{\"nodes\":[{\"id\":\"draft\",\"model\":\"original\"}]}"));
        var captured = stubCreateRunCapturingArgs();
        CreateRunCommand command = new CreateRunCommand(
                projectId, "main", "my-flow@1.0", "Implement feature",
                "run_console", "isolated_attempt_sessions", "local", null, null, true);

        service.createRun(command, null);

        String baseline = (String) captured.get()[30];
        Assertions.assertEquals("original", objectMapper.readTree(baseline).path("nodes").get(0).path("model").asText());
        Mockito.verify(flowYamlParser).parseNormalizedTree("id: my-flow\n");
    }

    @Test
    void benchmarkCanLaunchDraftWithoutEnablingDebugMode() {
        UUID projectId = UUID.randomUUID();
        arrangeSuccessfulCreateRun(projectId, List.of(
                projectRepository(projectId, "main", "https://git.example.com/main.git", "main")));
        FlowVersion flow = flowVersionRepository.findFirstByCanonicalName("my-flow@1.0").orElseThrow();
        flow.setStatus(FlowStatus.DRAFT);
        Mockito.when(createRunValidator.resolveLaunchSource("benchmark"))
                .thenReturn(RunLaunchSource.BENCHMARK);

        CreateRunCommand benchmark = new CreateRunCommand(
                projectId, "main", "my-flow@1.0", "Implement feature",
                "benchmark", "isolated_attempt_sessions", "local", null, null, false);
        RunEntity candidate = service.createRun(benchmark, null);

        Assertions.assertEquals(RunStatus.CREATED, candidate.getStatus());
        Mockito.verify(flowYamlParser).parse("id: my-flow\n");

        CreateRunCommand ordinary = new CreateRunCommand(
                projectId, "main", "my-flow@1.0", "Implement feature",
                "run_console", "isolated_attempt_sessions", "local", null, null, false);
        Assertions.assertThrows(ValidationException.class, () -> service.createRun(ordinary, null));
    }

    private void arrangeSuccessfulCreateRun(UUID projectId, List<ProjectRepositoryEntity> selectedRepositories) {
        Project project = Project.builder()
                .id(projectId)
                .status(ProjectStatus.ACTIVE)
                .name("Project")
                .createdAt(Instant.now())
                .updatedAt(Instant.now())
                .build();
        FlowVersion flowVersion = FlowVersion.builder()
                .id(UUID.randomUUID())
                .flowId("my-flow")
                .version("1.0")
                .canonicalName("my-flow@1.0")
                .status(FlowStatus.PUBLISHED)
                .lifecycleStatus(FlowLifecycleStatus.ACTIVE)
                .codingAgent("claude")
                .title("My Flow")
                .startNodeId("draft")
                .flowYaml("id: my-flow\n")
                .savedBy("admin")
                .savedAt(Instant.now())
                .build();
        FlowModel flowModel = FlowModel.builder()
                .id("my-flow")
                .startNodeId("draft")
                .multirepository(selectedRepositories.size() > 1)
                .nodes(List.of(
                        NodeModel.builder().id("draft").nodeKind("ai").instruction("Implement").build(),
                        NodeModel.builder().id("done").nodeKind("terminal").build()
                ))
                .build();
        java.util.Set<String> flowAliases = selectedRepositories.stream()
                .map(ProjectRepositoryEntity::getAlias)
                .filter(alias -> !"main".equals(alias))
                .collect(java.util.stream.Collectors.toCollection(TreeSet::new));

        Mockito.when(projectRepository.findById(projectId)).thenReturn(Optional.of(project));
        Mockito.when(flowVersionRepository.findFirstByCanonicalName("my-flow@1.0")).thenReturn(Optional.of(flowVersion));
        Mockito.when(catalogContentResolver.resolveFlowYaml(flowVersion)).thenReturn("id: my-flow\n");
        Mockito.when(flowYamlParser.parse("id: my-flow\n")).thenReturn(flowModel);
        Mockito.when(runRepositorySelectionService.resolveSelectedRepositories(Mockito.eq(projectId), Mockito.anyList()))
                .thenReturn(selectedRepositories);
        Mockito.when(multirepoFlowPathService.extractProjectPathAliases(flowModel)).thenReturn(flowAliases);
        Mockito.when(settingsService.isAllowParallelRuns()).thenReturn(true);
        Mockito.when(settingsService.getWorkspaceRoot()).thenReturn("/tmp/workspace");
        Mockito.when(createRunValidator.resolveLaunchSource("run_console")).thenReturn(RunLaunchSource.RUN_CONSOLE);
        Mockito.when(createRunValidator.normalizeBranch(Mockito.anyString())).thenAnswer(invocation -> invocation.getArgument(0));
        Mockito.when(createRunValidator.normalizeBranch(Mockito.isNull())).thenReturn(null);
        Mockito.when(createRunValidator.resolveAiSessionMode("isolated_attempt_sessions"))
                .thenReturn(AiSessionMode.ISOLATED_ATTEMPT_SESSIONS);
        Mockito.when(createRunValidator.resolvePublishMode("local")).thenReturn(RunPublishMode.LOCAL);
        Mockito.when(createRunValidator.resolveGateMode(null)).thenReturn(RunGateMode.REQUIRE_ALL_GATES);
        Mockito.when(createRunValidator.resolveWorkBranch(Mockito.any(), Mockito.isNull(), Mockito.nullable(String.class), Mockito.anyBoolean()))
                .thenReturn("run/work");
        Mockito.when(runWorkspacePaths.resolveRunWorkspaceRoot(Mockito.eq("/tmp/workspace"), Mockito.any()))
                .thenReturn(Path.of("/tmp/workspace/runs/run-1"));
        Mockito.when(identityPort.resolveActorId(null)).thenReturn("system");
        Mockito.when(clockPort.now()).thenReturn(Instant.parse("2026-07-11T00:00:00Z"));
        Mockito.when(runCreationTxService.createRun(
                Mockito.any(),
                Mockito.any(),
                Mockito.any(),
                Mockito.any(),
                Mockito.any(),
                Mockito.any(),
                Mockito.any(),
                Mockito.any(),
                Mockito.any(),
                Mockito.any(),
                Mockito.any(),
                Mockito.any(),
                Mockito.any(),
                Mockito.any(),
                Mockito.any(),
                Mockito.any(),
                Mockito.any(),
                Mockito.any(),
                Mockito.any(),
                Mockito.any(),
                Mockito.any(),
                Mockito.any(),
                Mockito.any(),
                Mockito.anyBoolean(),
                Mockito.any(),
                Mockito.any(),
                Mockito.any(),
                Mockito.any(),
                Mockito.any(),
                Mockito.any(),
                Mockito.any(),
                Mockito.isNull(),
                Mockito.any(),
                Mockito.isNull()
        )).thenAnswer((invocation) -> RunEntity.builder()
                .id(invocation.getArgument(0))
                .status(RunStatus.CREATED)
                .mcpSnapshotJson(invocation.getArgument(27))
                .build());
    }

    private ProjectRepositoryEntity projectRepository(
            UUID projectId,
            String alias,
            String repoUrl,
            String defaultBranch
    ) {
        return ProjectRepositoryEntity.builder()
                .id(UUID.randomUUID())
                .projectId(projectId)
                .alias(alias)
                .repoUrl(repoUrl)
                .defaultBranch(defaultBranch)
                .build();
    }

    @Test
    void cancelRunDelegatesToRunStateTxService() {
        UUID runId = UUID.randomUUID();
        User user = User.builder().id(UUID.randomUUID()).username("dev").build();
        RunEntity cancelled = RunEntity.builder()
                .id(runId)
                .status(RunStatus.CANCELLED)
                .build();

        Mockito.when(identityPort.resolveActorId(user)).thenReturn("dev");
        Mockito.when(runRepository.findById(runId)).thenReturn(Optional.of(cancelled));
        Mockito.when(runStateTxService.cancelRun(runId, "dev")).thenReturn(cancelled);

        RunEntity result = service.cancelRun(runId, user);

        Assertions.assertEquals(RunStatus.CANCELLED, result.getStatus());
        Mockito.verify(runStateTxService).cancelRun(runId, "dev");
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void cancelRunStopsAnActiveStartOrResume(boolean resume) throws Exception {
        UUID runId = UUID.randomUUID();
        RunEntity running = RunEntity.builder().id(runId).status(RunStatus.RUNNING).build();
        RunEntity cancelled = RunEntity.builder().id(runId).status(RunStatus.CANCELLED).build();
        CountDownLatch stepStarted = new CountDownLatch(1);
        CountDownLatch stepStopped = new CountDownLatch(1);
        Mockito.when(runRepository.findById(runId)).thenReturn(Optional.of(running));
        Mockito.when(identityPort.resolveActorId(null)).thenReturn("test");
        Mockito.when(runStateTxService.cancelRun(runId, "test")).thenReturn(cancelled);
        Mockito.doAnswer(invocation -> {
            stepStarted.countDown();
            Assertions.assertTrue(stepStopped.await(10, TimeUnit.SECONDS));
            return null;
        }).when(runStepService).processRunStep(runId);
        Mockito.doAnswer(invocation -> {
            stepStopped.countDown();
            return null;
        }).when(acpProcessLifecyclePort).stop(runId, "run cancelled");

        try (var executor = Executors.newFixedThreadPool(2)) {
            var start = executor.submit(() -> {
                if (resume) {
                    service.resumeRun(runId);
                } else {
                    service.startRun(runId);
                }
            });
            try {
                Assertions.assertTrue(stepStarted.await(5, TimeUnit.SECONDS));
                Assertions.assertFalse(workerEpochs.isQuiescent(runId));
                executor.submit(() -> service.startRun(runId)).get(2, TimeUnit.SECONDS);
                Mockito.verify(runStepService, Mockito.times(1)).processRunStep(runId);

                var cancel = executor.submit(() -> service.cancelRun(runId, null));
                Assertions.assertEquals(RunStatus.CANCELLED, cancel.get(2, TimeUnit.SECONDS).getStatus());
                start.get(5, TimeUnit.SECONDS);
                Assertions.assertTrue(workerEpochs.isQuiescent(runId));
            } finally {
                stepStopped.countDown();
            }
        }
    }

    @Test
    void retryRunNotFailedThrowsConflictException() {
        UUID runId = UUID.randomUUID();
        User user = User.builder().id(UUID.randomUUID()).username("dev").build();
        RunEntity runningRun = RunEntity.builder()
                .id(runId)
                .status(RunStatus.RUNNING)
                .build();

        Mockito.when(runRepository.findById(runId)).thenReturn(Optional.of(runningRun));

        Assertions.assertThrows(ConflictException.class, () -> service.retryRun(runId, user));
    }

    @Test
    void retryRunForAgentExecutionFailureRollsBackWorkspaceAndResetsSameAiNode() {
        UUID runId = UUID.randomUUID();
        UUID executionId = UUID.randomUUID();
        User user = User.builder().id(UUID.randomUUID()).username("dev").build();
        RunEntity run = RunEntity.builder()
                .id(runId)
                .status(RunStatus.FAILED)
                .currentNodeId("draft")
                .errorCode("AGENT_EXECUTION_FAILED")
                .flowSnapshotJson("{\"id\":\"flow\",\"nodes\":[{\"id\":\"draft\",\"node_kind\":\"ai\"}]}")
                .build();
        NodeExecutionEntity failedExecution = NodeExecutionEntity.builder()
                .id(executionId)
                .runId(runId)
                .nodeId("draft")
                .nodeKind("ai")
                .attemptNo(3)
                .status(NodeExecutionStatus.FAILED)
                .errorCode("AGENT_EXECUTION_FAILED")
                .preAttemptSha("abc123")
                .checkpointRef("refs/hgdlc/checkpoints/" + runId + "/draft/base")
                .build();

        Mockito.when(runRepository.findById(runId)).thenReturn(Optional.of(run), Optional.of(run));
        Mockito.when(nodeExecutionRepository.findByRunIdOrderByStartedAtAsc(runId)).thenReturn(List.of(failedExecution));
        Mockito.when(identityPort.resolveActorId(user)).thenReturn("user-1");
        Mockito.when(revisitWorkspaceService.rollbackFailedExecution(run, executionId))
                .thenReturn(new RevisitWorkspaceService.RevisitWorkspaceResult(
                        "abc123",
                        "refs/hgdlc/checkpoints/" + runId + "/draft/base",
                        List.of(),
                        List.of()
                ));

        service.retryRun(runId, user);

        Mockito.verify(revisitWorkspaceService).rollbackFailedExecution(run, failedExecution.getId());
        Mockito.verify(runStateTxService).resetRunForManualAiRetry(
                runId, "draft", "user-1", 3, "AGENT_EXECUTION_FAILED"
        );
    }

    @Test
    void perAttemptManualRetrySelectsActiveFailureOverNewerExcludedHistory() {
        UUID runId = UUID.randomUUID();
        User user = User.builder().id(UUID.randomUUID()).username("dev").build();
        RunEntity run = RunEntity.builder().id(runId).checkpointMode("PER_ATTEMPT")
                .status(RunStatus.FAILED).currentNodeId("draft")
                .errorCode("AGENT_EXECUTION_FAILED").build();
        NodeExecutionEntity active = NodeExecutionEntity.builder().id(UUID.randomUUID()).runId(runId)
                .nodeId("draft").nodeKind("ai").attemptNo(2).status(NodeExecutionStatus.FAILED)
                .currentLine(true).errorCode("AGENT_EXECUTION_FAILED").build();
        NodeExecutionEntity excluded = NodeExecutionEntity.builder().id(UUID.randomUUID()).runId(runId)
                .nodeId("draft").nodeKind("ai").attemptNo(3).status(NodeExecutionStatus.FAILED)
                .currentLine(false).errorCode("AGENT_EXECUTION_FAILED").build();
        Mockito.when(runRepository.findById(runId)).thenReturn(Optional.of(run), Optional.of(run));
        Mockito.when(nodeExecutionRepository.findByRunIdOrderByStartedAtAsc(runId))
                .thenReturn(List.of(active, excluded));
        Mockito.when(identityPort.resolveActorId(user)).thenReturn("tester");
        Mockito.when(revisitWorkspaceService.rollbackFailedExecution(run, active.getId()))
                .thenReturn(new RevisitWorkspaceService.RevisitWorkspaceResult(
                        "active-sha", "active-ref", List.of(), List.of()));

        service.retryRun(runId, user);

        Mockito.verify(revisitWorkspaceService).rollbackFailedExecution(run, active.getId());
        Mockito.verify(runStateTxService).resetRunForManualAiRetry(runId, "draft", "tester", 2,
                "AGENT_EXECUTION_FAILED", active.getId());
    }

    @Test
    void perAttemptManualRetrySelectsCurrentNodeWhenFailureStartTimesTie() {
        UUID runId = UUID.randomUUID();
        User user = User.builder().id(UUID.randomUUID()).username("dev").build();
        RunEntity run = RunEntity.builder().id(runId).checkpointMode("PER_ATTEMPT")
                .status(RunStatus.FAILED).currentNodeId("draft")
                .errorCode("AGENT_EXECUTION_FAILED").build();
        Instant tiedStart = Instant.now();
        NodeExecutionEntity current = NodeExecutionEntity.builder().id(UUID.randomUUID()).runId(runId)
                .nodeId("draft").nodeKind("ai").attemptNo(2).status(NodeExecutionStatus.FAILED)
                .startedAt(tiedStart).currentLine(true).errorCode("AGENT_EXECUTION_FAILED").build();
        NodeExecutionEntity earlierNode = NodeExecutionEntity.builder().id(UUID.randomUUID()).runId(runId)
                .nodeId("review").nodeKind("ai").attemptNo(1).status(NodeExecutionStatus.FAILED)
                .startedAt(tiedStart).currentLine(true).errorCode("AGENT_EXECUTION_FAILED").build();
        Mockito.when(runRepository.findById(runId)).thenReturn(Optional.of(run), Optional.of(run));
        Mockito.when(nodeExecutionRepository.findByRunIdOrderByStartedAtAsc(runId))
                .thenReturn(List.of(current, earlierNode));
        Mockito.when(identityPort.resolveActorId(user)).thenReturn("tester");
        Mockito.when(revisitWorkspaceService.rollbackFailedExecution(run, current.getId()))
                .thenReturn(new RevisitWorkspaceService.RevisitWorkspaceResult(
                        "current-sha", "current-ref", List.of(), List.of()));

        service.retryRun(runId, user);

        Mockito.verify(revisitWorkspaceService).rollbackFailedExecution(run, current.getId());
        Mockito.verify(runStateTxService).resetRunForManualAiRetry(runId, "draft", "tester", 2,
                "AGENT_EXECUTION_FAILED", current.getId());
    }

    @Test
    void retryRunForAcpRequestFailureRollsBackWorkspaceAndResetsSameAiNode() {
        UUID runId = UUID.randomUUID();
        UUID executionId = UUID.randomUUID();
        User user = User.builder().id(UUID.randomUUID()).username("dev").build();
        RunEntity run = RunEntity.builder()
                .id(runId)
                .status(RunStatus.FAILED)
                .currentNodeId("draft")
                .errorCode("ACP_REQUEST_FAILED")
                .flowSnapshotJson("{\"id\":\"flow\",\"nodes\":[{\"id\":\"draft\",\"node_kind\":\"ai\"}]}")
                .build();
        NodeExecutionEntity failedExecution = NodeExecutionEntity.builder()
                .id(executionId)
                .runId(runId)
                .nodeId("draft")
                .nodeKind("ai")
                .attemptNo(3)
                .status(NodeExecutionStatus.FAILED)
                .errorCode("ACP_REQUEST_FAILED")
                .preAttemptSha("abc123")
                .checkpointRef("refs/hgdlc/checkpoints/" + runId + "/draft/base")
                .build();

        Mockito.when(runRepository.findById(runId)).thenReturn(Optional.of(run), Optional.of(run));
        Mockito.when(nodeExecutionRepository.findByRunIdOrderByStartedAtAsc(runId)).thenReturn(List.of(failedExecution));
        Mockito.when(identityPort.resolveActorId(user)).thenReturn("user-1");
        Mockito.when(revisitWorkspaceService.rollbackFailedExecution(run, executionId))
                .thenReturn(new RevisitWorkspaceService.RevisitWorkspaceResult(
                        "abc123",
                        "refs/hgdlc/checkpoints/" + runId + "/draft/base",
                        List.of(),
                        List.of()
                ));

        service.retryRun(runId, user);

        Mockito.verify(revisitWorkspaceService).rollbackFailedExecution(run, failedExecution.getId());
        Mockito.verify(runStateTxService).resetRunForManualAiRetry(
                runId, "draft", "user-1", 3, "ACP_REQUEST_FAILED"
        );
    }

    @Test
    void retryRunForCommandExecutionFailureRollsBackWorkspaceAndResetsSameCommandNode() {
        UUID runId = UUID.randomUUID();
        UUID executionId = UUID.randomUUID();
        User user = User.builder().id(UUID.randomUUID()).username("dev").build();
        RunEntity run = RunEntity.builder()
                .id(runId)
                .status(RunStatus.FAILED)
                .currentNodeId("check")
                .errorCode("COMMAND_EXECUTION_FAILED")
                .flowSnapshotJson("{\"id\":\"flow\",\"nodes\":[{\"id\":\"check\",\"node_kind\":\"command\"}]}")
                .build();
        NodeExecutionEntity failedExecution = NodeExecutionEntity.builder()
                .id(executionId)
                .runId(runId)
                .nodeId("check")
                .nodeKind("command")
                .attemptNo(2)
                .status(NodeExecutionStatus.FAILED)
                .errorCode("COMMAND_EXECUTION_FAILED")
                .preAttemptSha("def456")
                .checkpointRef("refs/hgdlc/checkpoints/" + runId + "/check/base")
                .build();

        Mockito.when(runRepository.findById(runId)).thenReturn(Optional.of(run), Optional.of(run));
        Mockito.when(nodeExecutionRepository.findByRunIdOrderByStartedAtAsc(runId)).thenReturn(List.of(failedExecution));
        Mockito.when(identityPort.resolveActorId(user)).thenReturn("user-1");
        Mockito.when(revisitWorkspaceService.rollbackFailedExecution(run, executionId))
                .thenReturn(new RevisitWorkspaceService.RevisitWorkspaceResult(
                        "def456",
                        "refs/hgdlc/checkpoints/" + runId + "/check/base",
                        List.of(),
                        List.of()
                ));

        service.retryRun(runId, user);

        Mockito.verify(revisitWorkspaceService).rollbackFailedExecution(run, failedExecution.getId());
        Mockito.verify(runStateTxService).resetRunForManualAiRetry(
                runId, "check", "user-1", 2, "COMMAND_EXECUTION_FAILED"
        );
    }

    @Test
    void retryRunForNodeSummaryValidationFailureRollsBackWorkspaceAndResetsSameCommandNode() {
        UUID runId = UUID.randomUUID();
        UUID executionId = UUID.randomUUID();
        User user = User.builder().id(UUID.randomUUID()).username("dev").build();
        RunEntity run = RunEntity.builder()
                .id(runId)
                .status(RunStatus.FAILED)
                .currentNodeId("review")
                .errorCode("NODE_SUMMARY_VALIDATION_FAILED")
                .flowSnapshotJson("{\"id\":\"flow\",\"nodes\":[{\"id\":\"review\",\"node_kind\":\"command\"}]}")
                .build();
        NodeExecutionEntity failedExecution = NodeExecutionEntity.builder()
                .id(executionId)
                .runId(runId)
                .nodeId("review")
                .nodeKind("command")
                .attemptNo(4)
                .status(NodeExecutionStatus.FAILED)
                .errorCode("NODE_SUMMARY_VALIDATION_FAILED")
                .preAttemptSha("ghi789")
                .checkpointRef("refs/hgdlc/checkpoints/" + runId + "/review/base")
                .build();

        Mockito.when(runRepository.findById(runId)).thenReturn(Optional.of(run), Optional.of(run));
        Mockito.when(nodeExecutionRepository.findByRunIdOrderByStartedAtAsc(runId)).thenReturn(List.of(failedExecution));
        Mockito.when(identityPort.resolveActorId(user)).thenReturn("user-1");
        Mockito.when(revisitWorkspaceService.rollbackFailedExecution(run, executionId))
                .thenReturn(new RevisitWorkspaceService.RevisitWorkspaceResult(
                        "ghi789",
                        "refs/hgdlc/checkpoints/" + runId + "/review/base",
                        List.of(),
                        List.of()
                ));

        service.retryRun(runId, user);

        Mockito.verify(revisitWorkspaceService).rollbackFailedExecution(run, failedExecution.getId());
        Mockito.verify(runStateTxService).resetRunForManualAiRetry(
                runId, "review", "user-1", 4, "NODE_SUMMARY_VALIDATION_FAILED"
        );
    }

    @Test
    void retryRunForMaxLoopCountExceededRollsBackWorkspaceAndResetsSameNode() {
        UUID runId = UUID.randomUUID();
        UUID executionId = UUID.randomUUID();
        User user = User.builder().id(UUID.randomUUID()).username("dev").build();
        RunEntity run = RunEntity.builder()
                .id(runId)
                .status(RunStatus.FAILED)
                .currentNodeId("draft")
                .errorCode("MAX_LOOP_COUNT_EXCEEDED")
                .flowSnapshotJson("{\"id\":\"flow\",\"nodes\":[{\"id\":\"draft\",\"node_kind\":\"ai\"}]}")
                .build();
        NodeExecutionEntity failedExecution = NodeExecutionEntity.builder()
                .id(executionId)
                .runId(runId)
                .nodeId("draft")
                .nodeKind("ai")
                .attemptNo(5)
                .status(NodeExecutionStatus.FAILED)
                .errorCode("MAX_LOOP_COUNT_EXCEEDED")
                .preAttemptSha("jkl012")
                .checkpointRef("refs/hgdlc/checkpoints/" + runId + "/draft/base")
                .build();

        Mockito.when(runRepository.findById(runId)).thenReturn(Optional.of(run), Optional.of(run));
        Mockito.when(nodeExecutionRepository.findByRunIdOrderByStartedAtAsc(runId)).thenReturn(List.of(failedExecution));
        Mockito.when(identityPort.resolveActorId(user)).thenReturn("user-1");
        Mockito.when(revisitWorkspaceService.rollbackFailedExecution(run, executionId))
                .thenReturn(new RevisitWorkspaceService.RevisitWorkspaceResult(
                        "jkl012",
                        "refs/hgdlc/checkpoints/" + runId + "/draft/base",
                        List.of(),
                        List.of()
                ));

        service.retryRun(runId, user);

        Mockito.verify(revisitWorkspaceService).rollbackFailedExecution(run, failedExecution.getId());
        Mockito.verify(runStateTxService).resetRunForManualAiRetry(
                runId, "draft", "user-1", 5, "MAX_LOOP_COUNT_EXCEEDED"
        );
    }

    @Test
    void retryRunUsesConfiguredRetryableNodeErrorCodes() {
        runtimeRetryProperties.setRetryableNodeErrorCodes(List.of("CUSTOM_RETRYABLE_TIMEOUT"));
        UUID runId = UUID.randomUUID();
        UUID executionId = UUID.randomUUID();
        User user = User.builder().id(UUID.randomUUID()).username("dev").build();
        RunEntity run = RunEntity.builder()
                .id(runId)
                .status(RunStatus.FAILED)
                .currentNodeId("draft")
                .errorCode("CUSTOM_RETRYABLE_TIMEOUT")
                .flowSnapshotJson("{\"id\":\"flow\",\"nodes\":[{\"id\":\"draft\",\"node_kind\":\"ai\"}]}")
                .build();
        NodeExecutionEntity failedExecution = NodeExecutionEntity.builder()
                .id(executionId)
                .runId(runId)
                .nodeId("draft")
                .nodeKind("ai")
                .attemptNo(6)
                .status(NodeExecutionStatus.FAILED)
                .errorCode("CUSTOM_RETRYABLE_TIMEOUT")
                .preAttemptSha("mno345")
                .checkpointRef("refs/hgdlc/checkpoints/" + runId + "/draft/base")
                .build();

        Mockito.when(runRepository.findById(runId)).thenReturn(Optional.of(run), Optional.of(run));
        Mockito.when(nodeExecutionRepository.findByRunIdOrderByStartedAtAsc(runId)).thenReturn(List.of(failedExecution));
        Mockito.when(identityPort.resolveActorId(user)).thenReturn("user-1");
        Mockito.when(revisitWorkspaceService.rollbackFailedExecution(run, executionId))
                .thenReturn(new RevisitWorkspaceService.RevisitWorkspaceResult(
                        "mno345",
                        "refs/hgdlc/checkpoints/" + runId + "/draft/base",
                        List.of(),
                        List.of()
                ));

        service.retryRun(runId, user);

        Mockito.verify(revisitWorkspaceService).rollbackFailedExecution(run, failedExecution.getId());
        Mockito.verify(runStateTxService).resetRunForManualAiRetry(
                runId, "draft", "user-1", 6, "CUSTOM_RETRYABLE_TIMEOUT"
        );
    }

    @Test
    void retryRunRejectsNonRetryableFailedRuns() {
        UUID runId = UUID.randomUUID();
        User user = User.builder().id(UUID.randomUUID()).username("dev").build();
        RunEntity run = RunEntity.builder()
                .id(runId)
                .status(RunStatus.FAILED)
                .errorCode("CHECKOUT_FAILED")
                .build();

        Mockito.when(runRepository.findById(runId)).thenReturn(Optional.of(run));

        Assertions.assertThrows(ConflictException.class, () -> service.retryRun(runId, user));
    }

    @Test
    void resumeRunWaitingPublishDispatchesPublish() {
        UUID runId = UUID.randomUUID();
        RunEntity waitingRun = RunEntity.builder()
                .id(runId)
                .status(RunStatus.WAITING_PUBLISH)
                .build();

        Mockito.when(runRepository.findById(runId)).thenReturn(Optional.of(waitingRun));

        service.resumeRun(runId);

        Mockito.verify(runPublishService).dispatchPublish(runId);
    }

    @Test
    void recoveryPreservesQueuedRunsForSchedulerRetry() {
        RunEntity queued = RunEntity.builder().id(UUID.randomUUID()).status(RunStatus.QUEUED)
                .queuedReason("executor_capacity").queuedAt(Instant.now()).currentNodeId("next").build();
        Mockito.when(runRepository.findByStatusInOrderByCreatedAtAsc(RunStatus.restartRecoveryStatuses()))
                .thenReturn(List.of(queued));

        service.recoverActiveRuns();

        Assertions.assertEquals(RunStatus.QUEUED, queued.getStatus());
        Assertions.assertEquals("executor_capacity", queued.getQueuedReason());
        Mockito.verify(runStateTxService, Mockito.never()).markRunCrashed(Mockito.any(), Mockito.any());
        Mockito.verifyNoInteractions(runStepService);
    }

    @Test
    void recoverActiveRunsCrashesRunningRunsWithoutAutoResumingWork() {
        UUID runId = UUID.randomUUID();
        RunEntity runningRun = RunEntity.builder()
                .id(runId)
                .status(RunStatus.RUNNING)
                .build();

        Mockito.when(runRepository.findByStatusInOrderByCreatedAtAsc(
                RunStatus.restartRecoveryStatuses()
        )).thenReturn(List.of(runningRun));

        Mockito.when(nodeExecutionRepository.findByRunIdOrderByStartedAtAsc(runId))
                .thenReturn(List.of(NodeExecutionEntity.builder().id(UUID.randomUUID()).build()));
        service.recoverActiveRuns();

        Mockito.verify(runStateTxService).markRunCrashed(runId, "backend_restart_reconciliation");
        Mockito.verifyNoInteractions(runStepService);
        Mockito.verifyNoInteractions(runPublishService);
    }

    @Test
    void recoverActiveRunsPreservesUnstartedContinuationForDispatchRetry() {
        UUID runId = UUID.randomUUID();
        RunEntity runningRun = RunEntity.builder().id(runId).status(RunStatus.RUNNING)
                .debugMode(true).debugContinuationEpoch(1).build();
        DebugContinuationTxService continuationTx = Mockito.mock(DebugContinuationTxService.class);
        ReflectionTestUtils.setField(service, "continuationTx", continuationTx);
        Mockito.when(runRepository.findByStatusInOrderByCreatedAtAsc(RunStatus.restartRecoveryStatuses()))
                .thenReturn(List.of(runningRun));
        Mockito.when(continuationTx.reopenUnstartedDispatch(runId)).thenReturn(true);

        service.recoverActiveRuns();

        Mockito.verify(runStateTxService, Mockito.never())
                .markRunCrashed(runId, "backend_restart_reconciliation");
    }

    @Test
    void cancelRunRejectsPendingContinuationDispatch() {
        UUID runId = UUID.randomUUID();
        RunEntity runningRun = RunEntity.builder().id(runId).status(RunStatus.RUNNING)
                .debugMode(true).build();
        DebugContinuationTxService continuationTx = Mockito.mock(DebugContinuationTxService.class);
        ReflectionTestUtils.setField(service, "continuationTx", continuationTx);
        Mockito.when(runRepository.findById(runId)).thenReturn(Optional.of(runningRun));
        Mockito.doThrow(new ConflictException("DEBUG_CONTINUATION_PENDING"))
                .when(continuationTx).requireNoPendingIntent(runId);

        ConflictException error = Assertions.assertThrows(ConflictException.class,
                () -> service.cancelRun(runId, User.builder().username("dev").build()));

        Assertions.assertEquals("DEBUG_CONTINUATION_PENDING", error.getMessage());
        Mockito.verify(runStateTxService, Mockito.never()).cancelRun(Mockito.any(), Mockito.any());
    }

    @Test
    void recoverActiveRunsLeavesWaitingGateAndMarksWaitingPublishFailed() {
        UUID waitingGateRunId = UUID.randomUUID();
        UUID waitingPublishRunId = UUID.randomUUID();
        RunEntity waitingGateRun = RunEntity.builder()
                .id(waitingGateRunId)
                .status(RunStatus.WAITING_GATE)
                .build();
        RunEntity waitingPublishRun = RunEntity.builder()
                .id(waitingPublishRunId)
                .status(RunStatus.WAITING_PUBLISH)
                .build();

        Mockito.when(runRepository.findByStatusInOrderByCreatedAtAsc(
                RunStatus.restartRecoveryStatuses()
        )).thenReturn(List.of(waitingGateRun, waitingPublishRun));

        service.recoverActiveRuns();

        Mockito.verify(runStateTxService, Mockito.never()).markRunCrashed(waitingGateRunId, "backend_restart_reconciliation");
        Mockito.verify(runStateTxService, Mockito.never()).markRunCrashed(waitingPublishRunId, "backend_restart_reconciliation");
        Mockito.verify(runPublishService).markInterruptedPublishFailed(waitingPublishRunId);
        Mockito.verifyNoInteractions(runStepService);
    }

    @Test
    void recoverActiveRunsCleansRecordedAcpProcessAndMarksSuspended() {
        UUID runId = UUID.randomUUID();
        Instant startedAt = Instant.parse("2026-07-15T00:00:00Z");
        RunEntity waitingGateRun = RunEntity.builder()
                .id(runId)
                .status(RunStatus.WAITING_GATE)
                .acpProcessStatus(AcpProcessStatus.IDLE)
                .acpProcessPid(1234L)
                .acpProcessStartedAt(startedAt)
                .acpProcessCommand("qwen --acp")
                .build();

        Mockito.when(runRepository.findByAcpProcessStatusInAndAcpProcessPidIsNotNull(
                List.of(AcpProcessStatus.ACTIVE, AcpProcessStatus.IDLE)
        )).thenReturn(List.of(waitingGateRun));
        Mockito.when(runRepository.findByStatusInOrderByCreatedAtAsc(
                RunStatus.restartRecoveryStatuses()
        )).thenReturn(List.of(waitingGateRun));
        Mockito.when(acpProcessLifecyclePort.cleanupOrphan(runId, 1234L, startedAt, "qwen --acp",
                        AcpProcessStatus.SUSPENDED))
                .thenReturn(AcpProcessLifecyclePort.CleanupResult.CLEANED);

        service.recoverActiveRuns();

        Mockito.verify(acpProcessLifecyclePort).cleanupOrphan(runId, 1234L, startedAt, "qwen --acp",
                AcpProcessStatus.SUSPENDED);
        // The port owns the persist (fresh read inside); the caller must NOT save its own
        // stale snapshot — that save was the deterministic startup crash (audit defect H2).
        Mockito.verify(runRepository, Mockito.never()).save(Mockito.any(RunEntity.class));
        Mockito.verify(runStateTxService, Mockito.never()).markRunCrashed(runId, "backend_restart_reconciliation");
    }

    @Test
    void recoverActiveRunsMarksCrashedRunAcpProcessStoppedAfterCleanup() {
        UUID runId = UUID.randomUUID();
        Instant startedAt = Instant.parse("2026-07-15T00:00:00Z");
        RunEntity runningRun = RunEntity.builder()
                .id(runId)
                .status(RunStatus.RUNNING)
                .acpProcessStatus(AcpProcessStatus.ACTIVE)
                .acpProcessPid(1234L)
                .acpProcessStartedAt(startedAt)
                .acpProcessCommand("qwen --acp")
                .build();

        Mockito.when(runRepository.findByAcpProcessStatusInAndAcpProcessPidIsNotNull(
                List.of(AcpProcessStatus.ACTIVE, AcpProcessStatus.IDLE)
        )).thenReturn(List.of(runningRun));
        Mockito.when(runRepository.findByStatusInOrderByCreatedAtAsc(
                RunStatus.restartRecoveryStatuses()
        )).thenReturn(List.of(runningRun));
        Mockito.when(runStateTxService.markRunCrashed(runId, "backend_restart_reconciliation"))
                .thenAnswer(invocation -> {
                    runningRun.setStatus(RunStatus.CRASHED);
                    return runningRun;
                });

        Mockito.when(nodeExecutionRepository.findByRunIdOrderByStartedAtAsc(runId))
                .thenReturn(List.of(NodeExecutionEntity.builder().id(UUID.randomUUID()).build()));
        service.recoverActiveRuns();

        // markRunCrashed mutated the shared instance to CRASHED (terminal) before the
        // cleanup pass re-reads it, so the port is asked for STOPPED — and owns the persist.
        Mockito.verify(acpProcessLifecyclePort).cleanupOrphan(runId, 1234L, startedAt, "qwen --acp",
                AcpProcessStatus.STOPPED);
        Mockito.verify(runRepository, Mockito.never()).save(Mockito.any(RunEntity.class));
    }

    @Test
    void recoverCrashedRunResetsStateWithoutProcessingCurrentNodeInline() {
        UUID runId = UUID.randomUUID();
        User user = User.builder().id(UUID.randomUUID()).username("dev").build();
        RunEntity crashedRun = RunEntity.builder()
                .id(runId)
                .status(RunStatus.CRASHED)
                .currentNodeId("draft")
                .build();
        RunEntity resumedRun = RunEntity.builder()
                .id(runId)
                .status(RunStatus.RUNNING)
                .currentNodeId("draft")
                .build();

        Mockito.when(runRepository.findById(runId)).thenReturn(Optional.of(crashedRun), Optional.of(resumedRun));
        Mockito.when(identityPort.resolveActorId(user)).thenReturn("dev");
        Mockito.when(runStateTxService.resetCrashedRunForRecovery(runId, "dev")).thenReturn(resumedRun);

        RunEntity result = service.recoverCrashedRun(runId, user);

        Assertions.assertEquals(RunStatus.RUNNING, result.getStatus());
        Mockito.verify(runStateTxService).resetCrashedRunForRecovery(runId, "dev");
        Mockito.verifyNoInteractions(runStepService);
    }

    @Test
    void startRunTriggersLowDiskWorkspaceCleanup() {
        UUID runId = UUID.randomUUID();
        RunEntity runningRun = RunEntity.builder().id(runId).status(RunStatus.RUNNING).build();
        Mockito.when(runRepository.findById(runId)).thenReturn(Optional.of(runningRun));

        service.startRun(runId);

        Mockito.verify(runWorkspaceCleanupService).cleanupWorkspacesIfLowDisk("prelaunch");
    }

    @Test
    void startRunSurvivesWorkspaceCleanupFailure() {
        UUID runId = UUID.randomUUID();
        RunEntity runningRun = RunEntity.builder().id(runId).status(RunStatus.RUNNING).build();
        Mockito.when(runRepository.findById(runId)).thenReturn(Optional.of(runningRun));
        Mockito.when(runWorkspaceCleanupService.cleanupWorkspacesIfLowDisk("prelaunch"))
                .thenThrow(new IllegalStateException("disk check failed"));

        Assertions.assertDoesNotThrow(() -> service.startRun(runId));
        Mockito.verify(runStepService).processRunStep(runId);
    }

    private RunLifecycleService serviceWithMcp(McpServerSettingsRepository mcpRepository) {
        return createLifecycleService(
                new McpRunSnapshotService(new McpSettingsResolver(mcpRepository, objectMapper), objectMapper));
    }

    private RunLifecycleService createLifecycleService(McpRunSnapshotService mcpSnapshots) {
        var startupAdmission = new RuntimeStartupAdmission();
        startupAdmission.applicationReady();
        var externalGateBindings = Mockito.mock(ExternalGateBindingService.class);
        var preparationBeans = new DefaultListableBeanFactory();
        preparationBeans.registerSingleton("legacyRunPreparation", new LegacyRunPreparationAdapter(
                settingsService, catalogContentResolver,
                new LegacyRunCreationWorkspace(runWorkspacePaths, workspaceFs, runUserFileService, workspacePort)));
        preparation = new RunCreationPreparationService(
                runRepository,
                flowVersionRepository,
                runCreationTxService,
                auditTxService,
                flowYamlParser,
                clockPort,
                identityPort,
                jsonPayloads,
                new FlowSnapshotPathNormalizer(),
                createRunValidator,
                projectRepository,
                new AiInstructionEnvVarScanner(),
                authorizationService,
                externalGateBindings,
                runRepositorySelectionService,
                multirepoFlowPathService,
                Mockito.mock(ScmProviderUsageService.class),
                mcpSnapshots,
                null,
                runUserFilePreparation,
                preparationBeans.getBeanProvider(LegacyRunPreparation.class),
                startupAdmission,
                preparationBeans.getBeanProvider(OwnedRunAdmission.class)
        );
        return new RunLifecycleService(
                runRepository,
                nodeExecutionRepository,
                runStateTxService,
                auditTxService,
                runStepService,
                clockPort,
                identityPort,
                runPublishService,
                jsonPayloads,
                Mockito.mock(RunWorkspaceBootstrap.class),
                revisitWorkspaceService,
                authorizationService,
                externalGateBindings,
                acpProcessLifecyclePort,
                runtimeRetryProperties,
                runWorkspaceCleanupService,
                new RunWorkflowLockService(),
                workerEpochs,
                preparation,
                startupAdmission
        );
    }

    private static final class EmptyMcpRepository implements McpServerSettingsRepository {
        @Override
        public List<McpServerSettingEntity> findAll() {
            return List.of();
        }

        @Override
        public Optional<McpServerSettingEntity> findById(UUID id) {
            return Optional.empty();
        }

        @Override
        public Optional<McpServerSettingEntity> findByCanonicalName(String canonicalName) {
            return Optional.empty();
        }

        @Override
        public McpServerSettingEntity save(McpServerSettingEntity entity) {
            return entity;
        }

        @Override
        public void flush() {
        }

        @Override
        public void deleteById(UUID id) {
        }
    }
}
