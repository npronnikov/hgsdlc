package ru.hgd.sdlc.runtime.application;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import ru.hgd.sdlc.application.execution.CatalogContentResolver;
import ru.hgd.sdlc.application.execution.RunStateTxService;
import ru.hgd.sdlc.application.execution.AuditTxService;
import ru.hgd.sdlc.application.execution.command.CreateRunCommand;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.service.RunLifecycleService;
import ru.hgd.sdlc.application.execution.service.RunPublishService;
import ru.hgd.sdlc.application.execution.service.RunStepService;
import ru.hgd.sdlc.application.execution.service.AiInstructionEnvVarScanner;
import ru.hgd.sdlc.application.execution.support.CreateRunValidator;
import ru.hgd.sdlc.application.execution.support.JsonPayloads;
import ru.hgd.sdlc.application.execution.support.RevisitWorkspaceService;
import ru.hgd.sdlc.application.execution.support.RunWorkspaceBootstrap;
import ru.hgd.sdlc.application.execution.support.RunWorkspacePaths;
import ru.hgd.sdlc.application.execution.support.WorkspaceFs;
import ru.hgd.sdlc.application.catalog.workflow.FlowYamlParser;
import ru.hgd.sdlc.application.catalog.workflow.port.out.WorkflowRepository;
import ru.hgd.sdlc.application.catalog.workflow.result.FlowModel;
import ru.hgd.sdlc.application.catalog.workflow.result.NodeModel;
import ru.hgd.sdlc.application.project.port.out.ProjectRepository;
import ru.hgd.sdlc.application.settings.SettingsService;
import ru.hgd.sdlc.application.shared.port.out.ClockPort;
import ru.hgd.sdlc.application.shared.port.out.IdentityPort;
import ru.hgd.sdlc.application.webhook.service.HookDispatchService;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.catalog.workflow.FlowLifecycleStatus;
import ru.hgd.sdlc.domain.catalog.workflow.FlowStatus;
import ru.hgd.sdlc.domain.catalog.workflow.FlowVersion;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.AiSessionMode;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.NodeExecutionStatus;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.project.Project;
import ru.hgd.sdlc.domain.project.ProjectStatus;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.NotFoundException;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

class RunLifecycleServiceTest {

    private ExecutionRunRepository runRepository;
    private ExecutionNodeExecutionRepository nodeExecutionRepository;
    private ProjectRepository projectRepository;
    private WorkflowRepository flowVersionRepository;
    private RunStateTxService runStateTxService;
    private AuditTxService auditTxService;
    private RunStepService runStepService;
    private FlowYamlParser flowYamlParser;
    private SettingsService settingsService;
    private CatalogContentResolver catalogContentResolver;
    private IdentityPort identityPort;
    private RunPublishService runPublishService;
    private CreateRunValidator createRunValidator;
    private RevisitWorkspaceService revisitWorkspaceService;
    private RunLifecycleService service;

    @BeforeEach
    void setUp() {
        runRepository = Mockito.mock(ExecutionRunRepository.class);
        nodeExecutionRepository = Mockito.mock(ExecutionNodeExecutionRepository.class);
        projectRepository = Mockito.mock(ProjectRepository.class);
        flowVersionRepository = Mockito.mock(WorkflowRepository.class);
        runStateTxService = Mockito.mock(RunStateTxService.class);
        auditTxService = Mockito.mock(AuditTxService.class);
        runStepService = Mockito.mock(RunStepService.class);
        flowYamlParser = Mockito.mock(FlowYamlParser.class);
        settingsService = Mockito.mock(SettingsService.class);
        catalogContentResolver = Mockito.mock(CatalogContentResolver.class);
        identityPort = Mockito.mock(IdentityPort.class);
        runPublishService = Mockito.mock(RunPublishService.class);
        createRunValidator = Mockito.mock(CreateRunValidator.class);
        revisitWorkspaceService = Mockito.mock(RevisitWorkspaceService.class);

        service = new RunLifecycleService(
                runRepository,
                nodeExecutionRepository,
                flowVersionRepository,
                runStateTxService,
                auditTxService,
                runStepService,
                flowYamlParser,
                settingsService,
                catalogContentResolver,
                Mockito.mock(ClockPort.class),
                identityPort,
                runPublishService,
                Mockito.mock(JsonPayloads.class),
                Mockito.mock(RunWorkspacePaths.class),
                Mockito.mock(WorkspaceFs.class),
                createRunValidator,
                Mockito.mock(RunWorkspaceBootstrap.class),
                revisitWorkspaceService,
                projectRepository,
                new AiInstructionEnvVarScanner(),
                Mockito.mock(HookDispatchService.class)
        );
    }

    @Test
    void createRunFlowNotFoundThrowsNotFoundException() {
        UUID projectId = UUID.randomUUID();
        CreateRunCommand command = new CreateRunCommand(
                projectId, "main", "missing-flow@1.0", "Implement feature",
                "isolated_attempt_sessions", "local", null, null, false
        );
        User user = User.builder().id(UUID.randomUUID()).username("dev").build();

        Project project = Project.builder()
                .id(projectId)
                .status(ProjectStatus.ACTIVE)
                .name("Project")
                .repoUrl("https://git.example.com/repo.git")
                .defaultBranch("main")
                .createdAt(Instant.now())
                .updatedAt(Instant.now())
                .build();
        Mockito.when(projectRepository.findById(projectId)).thenReturn(Optional.of(project));
        Mockito.when(flowVersionRepository.findFirstByCanonicalName("missing-flow@1.0"))
                .thenReturn(Optional.empty());

        Assertions.assertThrows(NotFoundException.class, () -> service.createRun(command, user));
    }

    @Test
    void createRunDuplicateActiveRunThrowsConflictException() {
        UUID projectId = UUID.randomUUID();
        CreateRunCommand command = new CreateRunCommand(
                projectId, "main", "my-flow@1.0", "Implement feature",
                "isolated_attempt_sessions", "local", null, null, false
        );
        User user = User.builder().id(UUID.randomUUID()).username("dev").build();

        Project project = Project.builder()
                .id(projectId)
                .status(ProjectStatus.ACTIVE)
                .name("Project")
                .repoUrl("https://git.example.com/repo.git")
                .defaultBranch("main")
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
        Mockito.when(runRepository.existsActiveNonBenchmarkNonDebugRunByProjectBranchAndStatuses(
                Mockito.eq(projectId), Mockito.any(), Mockito.any()
        )).thenReturn(true);

        Assertions.assertThrows(ConflictException.class, () -> service.createRun(command, user));
    }

    @Test
    void createRunFailsWhenRequiredEnvMissing() {
        UUID projectId = UUID.randomUUID();
        CreateRunCommand command = new CreateRunCommand(
                projectId,
                "main",
                "my-flow@1.0",
                "Implement feature",
                "isolated_attempt_sessions",
                "local",
                null,
                null,
                null,
                Map.of("ticket", "ABC-1"),
                false
        );
        User user = User.builder().id(UUID.randomUUID()).username("dev").build();

        Project project = Project.builder()
                .id(projectId)
                .status(ProjectStatus.ACTIVE)
                .name("Project")
                .repoUrl("https://git.example.com/repo.git")
                .defaultBranch("main")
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

        ValidationException ex = Assertions.assertThrows(ValidationException.class, () -> service.createRun(command, user));
        Assertions.assertTrue(ex.getMessage().contains("Missing env variables"));
        Assertions.assertTrue(ex.getMessage().contains("team"));
    }

    @Test
    void createRunRejectsSharedRunSessionForCodex() {
        UUID projectId = UUID.randomUUID();
        CreateRunCommand command = new CreateRunCommand(
                projectId,
                "main",
                "codex-flow@1.0",
                "Implement feature",
                "shared_run_session",
                "local",
                null,
                null,
                false
        );
        User user = User.builder().id(UUID.randomUUID()).username("dev").build();

        Project project = Project.builder()
                .id(projectId)
                .status(ProjectStatus.ACTIVE)
                .name("Project")
                .repoUrl("https://git.example.com/repo.git")
                .defaultBranch("main")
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

        ValidationException ex = Assertions.assertThrows(ValidationException.class, () -> service.createRun(command, user));

        Assertions.assertEquals(
                "shared_run_session is not supported for codex; use isolated_attempt_sessions",
                ex.getMessage()
        );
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
        Mockito.when(runStateTxService.cancelRun(runId, "dev")).thenReturn(cancelled);

        RunEntity result = service.cancelRun(runId, user);

        Assertions.assertEquals(RunStatus.CANCELLED, result.getStatus());
        Mockito.verify(runStateTxService).cancelRun(runId, "dev");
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
    void recoverActiveRunsCrashesRunningRunsWithoutAutoResumingWork() {
        UUID runId = UUID.randomUUID();
        RunEntity runningRun = RunEntity.builder()
                .id(runId)
                .status(RunStatus.RUNNING)
                .build();

        Mockito.when(runRepository.findByStatusInOrderByCreatedAtAsc(
                List.of(RunStatus.RUNNING, RunStatus.WAITING_GATE, RunStatus.WAITING_PUBLISH)
        )).thenReturn(List.of(runningRun));

        service.recoverActiveRuns();

        Mockito.verify(runStateTxService).markRunCrashed(runId, "backend_restart_reconciliation");
        Mockito.verifyNoInteractions(runStepService);
        Mockito.verifyNoInteractions(runPublishService);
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
                List.of(RunStatus.RUNNING, RunStatus.WAITING_GATE, RunStatus.WAITING_PUBLISH)
        )).thenReturn(List.of(waitingGateRun, waitingPublishRun));

        service.recoverActiveRuns();

        Mockito.verify(runStateTxService, Mockito.never()).markRunCrashed(waitingGateRunId, "backend_restart_reconciliation");
        Mockito.verify(runStateTxService, Mockito.never()).markRunCrashed(waitingPublishRunId, "backend_restart_reconciliation");
        Mockito.verify(runPublishService).markInterruptedPublishFailed(waitingPublishRunId);
        Mockito.verifyNoInteractions(runStepService);
    }

    @Test
    void recoverCrashedRunResetsStateAndProcessesCurrentNode() {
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
        Mockito.verify(runStepService).processRunStep(runId);
    }
}
