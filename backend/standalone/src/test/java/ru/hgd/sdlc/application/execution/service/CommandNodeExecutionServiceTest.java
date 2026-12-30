package ru.hgd.sdlc.application.execution.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import ru.hgd.sdlc.application.catalog.workflow.result.HandlerConfig;
import ru.hgd.sdlc.application.catalog.workflow.result.NodeModel;
import ru.hgd.sdlc.application.execution.exception.NodeFailureException;
import ru.hgd.sdlc.application.execution.AuditTxService;
import ru.hgd.sdlc.application.execution.NodeExecutionTxService;
import ru.hgd.sdlc.application.execution.RunNodeTransitionTxService;
import ru.hgd.sdlc.application.execution.RunWork;
import ru.hgd.sdlc.application.execution.port.out.AcpProcessLifecyclePort;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.result.StepResult;
import ru.hgd.sdlc.application.execution.support.AttemptArtifactPolicy;
import ru.hgd.sdlc.application.execution.support.CheckpointService;
import ru.hgd.sdlc.application.execution.support.JsonPayloads;
import ru.hgd.sdlc.application.execution.support.PreparedCheckpoint;
import ru.hgd.sdlc.application.execution.support.RevisitWorkspaceService;
import ru.hgd.sdlc.application.execution.support.RunRepositoryWorkspaceService;
import ru.hgd.sdlc.application.execution.support.RunWorkspacePaths;
import ru.hgd.sdlc.application.execution.support.WorkspaceFs;
import ru.hgd.sdlc.application.settings.WorkerExecutionSettings;
import ru.hgd.sdlc.application.settings.port.out.SettingsRepository;
import ru.hgd.sdlc.domain.settings.SystemSetting;
import ru.hgd.sdlc.application.shared.port.out.ProcessExecutionPort;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.NodeExecutionStatus;
import ru.hgd.sdlc.domain.execution.RevisitDecision;
import ru.hgd.sdlc.domain.execution.ReworkSessionPolicy;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

class CommandNodeExecutionServiceTest {

    private ExecutionNodeExecutionRepository nodeExecutionRepository;
    private NodeExecutionSupportService nodeExecutionSupportService;
    private AuditTxService auditTxService;
    private RunWorkerQueueRepository queue;
    private ProcessExecutionPort processExecutionPort;
    private SettingsRepository settings;
    private RunWorkspacePaths runWorkspacePaths;
    private RunRepositoryWorkspaceService runRepositoryWorkspaceService;
    private WorkspaceFs workspaceFs;
    private ExecutionRunRepository runs;
    private OwnedRunWorkspacePreparation workspace;
    private AcpProcessLifecyclePort processes;
    private CheckpointService checkpoints;
    private NodeExecutionTxService transactions;
    private RunNodeTransitionTxService transitions;
    private RevisitWorkspaceService revisit;
    private OwnedCommandNodeExecutionService service;

    @BeforeEach
    void setUp() {
        nodeExecutionRepository = Mockito.mock(ExecutionNodeExecutionRepository.class);
        nodeExecutionSupportService = Mockito.mock(NodeExecutionSupportService.class);
        auditTxService = Mockito.mock(AuditTxService.class);
        queue = Mockito.mock(RunWorkerQueueRepository.class);
        processExecutionPort = Mockito.mock(ProcessExecutionPort.class);
        settings = Mockito.mock(SettingsRepository.class);
        runWorkspacePaths = Mockito.mock(RunWorkspacePaths.class);
        runRepositoryWorkspaceService = Mockito.mock(RunRepositoryWorkspaceService.class);
        workspaceFs = Mockito.mock(WorkspaceFs.class);
        runs = Mockito.mock(ExecutionRunRepository.class);
        workspace = Mockito.mock(OwnedRunWorkspacePreparation.class);
        processes = Mockito.mock(AcpProcessLifecyclePort.class);
        checkpoints = Mockito.mock(CheckpointService.class);
        transactions = Mockito.mock(NodeExecutionTxService.class);
        transitions = Mockito.mock(RunNodeTransitionTxService.class);
        revisit = Mockito.mock(RevisitWorkspaceService.class);
        var beans = new DefaultListableBeanFactory();
        beans.registerSingleton("activities", new RunActivityRegistry());
        var stepTransitions = new OwnedStepTransitions(queue, runs, nodeExecutionRepository, new ObjectMapper(),
                beans.getBeanProvider(RunActivityRegistry.class), processes, transitions, revisit);

        service = new OwnedCommandNodeExecutionService(
                new InstructionTemplateRenderer(),
                new StepContextResolver(nodeExecutionRepository, new ObjectMapper()),
                nodeExecutionSupportService,
                auditTxService,
                new JsonPayloads(new ObjectMapper()),
                nodeExecutionRepository,
                processExecutionPort,
                settings,
                runWorkspacePaths,
                runRepositoryWorkspaceService,
                workspaceFs,
                new ObjectMapper(),
                processes,
                stepTransitions,
                workspace,
                checkpoints,
                transactions,
                runs
        );
    }

    @Test
    void executeRendersRunFeatureRequestIntoShellCommandBeforeLaunchingProcess() throws Exception {
        UUID runId = UUID.randomUUID();
        RunEntity run = RunEntity.builder()
                .id(runId)
                .flowCanonicalName("flow/test@1.0")
                .featureRequest("Implement template rendering")
                .flowSnapshotJson("""
                        {"nodes":[{"id":"draft","node_kind":"command"}]}
                        """)
                .build();
        NodeModel node = NodeModel.builder()
                .id("draft")
                .nodeKind("command")
                .instruction("echo ${run.feature_request}")
                .build();
        NodeExecutionEntity execution = commandExecution(runId, "draft");

        var work = stubSharedExecutionSetup(run, node, execution);

        ArgumentCaptor<ProcessExecutionPort.ProcessExecutionRequest> requestCaptor =
                ArgumentCaptor.forClass(ProcessExecutionPort.ProcessExecutionRequest.class);
        Mockito.when(processExecutionPort.execute(requestCaptor.capture()))
                .thenThrow(new IOException("stop after capture"));

        NodeFailureException ex = Assertions.assertThrows(
                NodeFailureException.class,
                () -> service.invokeOwned(work, run, node, execution)
        );

        Assertions.assertEquals("COMMAND_EXECUTION_FAILED", ex.getErrorCode());
        Assertions.assertEquals(
                defaultShellCommand("echo Implement template rendering"),
                requestCaptor.getValue().command()
        );
        Assertions.assertEquals(Path.of("/tmp/run-workspace/main"), requestCaptor.getValue().workingDirectory());
        Assertions.assertEquals(ProcessExecutionPort.Sandbox.project(Path.of("/tmp/run-workspace")),
                requestCaptor.getValue().sandbox());
    }

    @Test
    void executeRendersPreviousStepSummaryValuesIntoShellCommandBeforeLaunchingProcess() throws Exception {
        UUID runId = UUID.randomUUID();
        RunEntity run = RunEntity.builder()
                .id(runId)
                .flowCanonicalName("flow/test@1.0")
                .flowSnapshotJson("""
                        {"nodes":[
                          {"id":"prev_node","node_kind":"command"},
                          {"id":"draft","node_kind":"command"}
                        ]}
                        """)
                .build();
        NodeModel node = NodeModel.builder()
                .id("draft")
                .nodeKind("command")
                .instruction("echo ${step.prev_node.value}")
                .build();
        NodeExecutionEntity execution = commandExecution(runId, "draft");
        NodeExecutionEntity previousExecution = NodeExecutionEntity.builder()
                .id(UUID.randomUUID())
                .runId(runId)
                .nodeId("prev_node")
                .nodeKind("command")
                .attemptNo(1)
                .status(NodeExecutionStatus.SUCCEEDED)
                .startedAt(Instant.now())
                .stepSummaryJson("""
                        {"value":"rendered-from-summary"}
                        """)
                .build();

        var work = stubSharedExecutionSetup(run, node, execution);
        Mockito.when(nodeExecutionRepository.findFirstByRunIdAndNodeIdAndStatusOrderByAttemptNoDesc(
                        runId, "prev_node", NodeExecutionStatus.SUCCEEDED))
                .thenReturn(Optional.of(previousExecution));
        Mockito.when(nodeExecutionRepository.findFirstByRunIdAndNodeIdAndStatusOrderByAttemptNoDesc(
                        runId, "draft", NodeExecutionStatus.SUCCEEDED))
                .thenReturn(Optional.empty());

        ArgumentCaptor<ProcessExecutionPort.ProcessExecutionRequest> requestCaptor =
                ArgumentCaptor.forClass(ProcessExecutionPort.ProcessExecutionRequest.class);
        Mockito.when(processExecutionPort.execute(requestCaptor.capture()))
                .thenThrow(new IOException("stop after capture"));

        NodeFailureException ex = Assertions.assertThrows(
                NodeFailureException.class,
                () -> service.invokeOwned(work, run, node, execution)
        );

        Assertions.assertEquals("COMMAND_EXECUTION_FAILED", ex.getErrorCode());
        Assertions.assertEquals(
                defaultShellCommand("echo rendered-from-summary"),
                requestCaptor.getValue().command()
        );
        Assertions.assertEquals(Path.of("/tmp/run-workspace/main"), requestCaptor.getValue().workingDirectory());
        Assertions.assertEquals(ProcessExecutionPort.Sandbox.project(Path.of("/tmp/run-workspace")),
                requestCaptor.getValue().sandbox());
    }

    @Test
    void executeDoesNotCdIntoProjectRootWhenInstructionReferencesRunScope() throws Exception {
        UUID runId = UUID.randomUUID();
        RunEntity run = RunEntity.builder()
                .id(runId)
                .flowCanonicalName("flow/test@1.0")
                .flowSnapshotJson("""
                        {"nodes":[{"id":"draft","node_kind":"command"}]}
                        """)
                .build();
        NodeModel node = NodeModel.builder()
                .id("draft")
                .nodeKind("command")
                .instruction("cat .hgsdlc/nodes/draft/attempt-1/report.md")
                .build();
        NodeExecutionEntity execution = commandExecution(runId, "draft");

        var work = stubSharedExecutionSetup(run, node, execution);

        ArgumentCaptor<ProcessExecutionPort.ProcessExecutionRequest> requestCaptor =
                ArgumentCaptor.forClass(ProcessExecutionPort.ProcessExecutionRequest.class);
        Mockito.when(processExecutionPort.execute(requestCaptor.capture()))
                .thenThrow(new IOException("stop after capture"));

        NodeFailureException ex = Assertions.assertThrows(
                NodeFailureException.class,
                () -> service.invokeOwned(work, run, node, execution)
        );

        Assertions.assertEquals("COMMAND_EXECUTION_FAILED", ex.getErrorCode());
        Assertions.assertEquals(
                defaultShellCommand("cat .hgsdlc/nodes/draft/attempt-1/report.md"),
                requestCaptor.getValue().command()
        );
        Assertions.assertEquals(Path.of("/tmp/run-workspace"), requestCaptor.getValue().workingDirectory());
        Assertions.assertEquals(ProcessExecutionPort.Sandbox.project(Path.of("/tmp/run-workspace")),
                requestCaptor.getValue().sandbox());
    }

    @Test
    void executeUsesPrimaryRepositoryRootByAliasInsteadOfHardcodedMainSlug() throws Exception {
        UUID runId = UUID.randomUUID();
        RunEntity run = RunEntity.builder()
                .id(runId)
                .flowCanonicalName("flow/test@1.0")
                .flowSnapshotJson("""
                        {"nodes":[{"id":"draft","node_kind":"command"}]}
                        """)
                .build();
        NodeModel node = NodeModel.builder()
                .id("draft")
                .nodeKind("command")
                .instruction("echo seed > src/work/notes.md")
                .build();
        NodeExecutionEntity execution = commandExecution(runId, "draft");

        var work = stubSharedExecutionSetup(run, node, execution);
        // Проект из URL репозитория fixture-repo.git: клон лежит в <runRoot>/fixture-repo,
        // а не в жёстком <runRoot>/main — рабочая директория обязана следовать alias.
        Mockito.when(runRepositoryWorkspaceService.primaryRepositoryRoot(run))
                .thenReturn(Path.of("/tmp/run-workspace/fixture-repo"));

        ArgumentCaptor<ProcessExecutionPort.ProcessExecutionRequest> requestCaptor =
                ArgumentCaptor.forClass(ProcessExecutionPort.ProcessExecutionRequest.class);
        Mockito.when(processExecutionPort.execute(requestCaptor.capture()))
                .thenThrow(new IOException("stop after capture"));

        NodeFailureException ex = Assertions.assertThrows(
                NodeFailureException.class,
                () -> service.invokeOwned(work, run, node, execution)
        );

        Assertions.assertEquals("COMMAND_EXECUTION_FAILED", ex.getErrorCode());
        Assertions.assertEquals(Path.of("/tmp/run-workspace/fixture-repo"), requestCaptor.getValue().workingDirectory());
        Assertions.assertEquals(ProcessExecutionPort.Sandbox.project(Path.of("/tmp/run-workspace")),
                requestCaptor.getValue().sandbox());
    }

    @Test
    void customHandlerWithoutSessionPolicyDefaultsRevisitToNewSession() throws Exception {
        UUID runId = UUID.randomUUID();
        RunEntity run = RunEntity.builder()
                .id(runId)
                .flowCanonicalName("flow/test@1.0")
                .flowSnapshotJson("""
                        {"nodes":[{"id":"route-command","node_kind":"command"}]}
                        """)
                .build();
        NodeModel node = NodeModel.builder()
                .id("route-command")
                .nodeKind("command")
                .instruction("true")
                .handlers(Map.of(
                        "on_branch", HandlerConfig.builder()
                                .transition("next")
                                .keepChanges(true)
                                .build()
                ))
                .build();
        NodeExecutionEntity execution = commandExecution(runId, "route-command");
        String stepSummaryJson = "{\"route\":\"on_branch\"}";

        var work = stubSharedExecutionSetup(run, node, execution);
        Mockito.when(processExecutionPort.execute(Mockito.any()))
                .thenReturn(new ProcessExecutionPort.ProcessExecutionResult(0, "", "", "stdout.log", "stderr.log"));
        Mockito.when(nodeExecutionSupportService.extractStepSummary(run, execution, ""))
                .thenReturn(stepSummaryJson);
        Mockito.when(nodeExecutionSupportService.extractStepSummaryRoute(stepSummaryJson))
                .thenReturn("on_branch");
        var output = service.invokeOwned(work, run, node, execution).orElseThrow();
        Assertions.assertEquals("on_branch", output.route());
        Assertions.assertEquals(stepSummaryJson, output.stepSummaryJson());
        var decision = service.resolveOwnedRevisit(run, node, execution, output).orElseThrow();
        Assertions.assertEquals(new RevisitDecision("route-command", "on_branch", "next", true,
                ReworkSessionPolicy.NEW_SESSION, null, null), decision);
    }

    @Test
    void commandFenceLostAfterCheckpointPreparationPreventsPhysicalExecution() {
        var step = queuedCommandStep();
        var work = step.queued();
        var owner = new Identity(work.workerId(), work.incarnationId());
        var newer = new RunWork(work.runId(), work.workerId(), work.incarnationId(), work.resourceVersion() + 1,
                work.nodeId(), work.attemptId());
        var checkpoint = preparedCheckpoint();
        Mockito.when(checkpoints.preparePreAttemptCheckpoint(step.run(), step.attempt())).thenAnswer(call -> {
            Mockito.when(queue.findOwnedRun(owner, work.runId())).thenReturn(
                    Optional.of(new RunWorkerQueueRepository.OwnedRun(newer, RunStatus.QUEUED)));
            return checkpoint;
        });
        Mockito.when(transactions.recordStart(Mockito.eq(work), Mockito.any(), Mockito.isNull())).thenAnswer(call -> {
            Assertions.assertEquals(newer, queue.findOwnedRun(owner, work.runId()).orElseThrow().fence());
            return false;
        });

        Assertions.assertEquals(StepResult.NO_CONFIRMED_ADVANCE, service.execute(step));

        var order = Mockito.inOrder(workspace, processes, checkpoints, transactions);
        order.verify(workspace).requireInitialReady(work);
        order.verify(processes).stop(work.runId(), "leave AI section for shell command");
        order.verify(checkpoints).preparePreAttemptCheckpoint(step.run(), step.attempt());
        order.verify(transactions).recordStart(Mockito.eq(work), Mockito.argThat(plan -> checkpoint.equals(plan.checkpoint())
                && "command".equals(plan.nodeKind()) && plan.attemptNo() == 1), Mockito.isNull());
        Mockito.verifyNoMoreInteractions(transactions);
        Mockito.verifyNoInteractions(processExecutionPort, runs, nodeExecutionRepository, nodeExecutionSupportService,
                auditTxService, transitions);
    }

    @Test
    void commandFailureUsesTheExistingFailureTransitionEvenWithAConfiguredRetryPolicy() throws Exception {
        var step = queuedCommandStep();
        var committed = commitStep(step);
        var failure = new NodeFailureException("COMMAND_EXECUTION_FAILED", "command failed", false);
        Mockito.when(processExecutionPort.execute(Mockito.any())).thenThrow(new IOException(failure.getMessage()));
        Mockito.when(transitions.recordOwnedNodeFailure(committed.fence(), failure.getErrorCode(), failure.getMessage(),
                failure.getAuditEventType(), failure.getDetails())).thenReturn(true);

        Assertions.assertEquals(StepResult.FAILURE_RECORDED, service.execute(step));

        Mockito.verify(processExecutionPort).execute(Mockito.any());
        Mockito.verify(transitions).recordOwnedNodeFailure(committed.fence(), failure.getErrorCode(), failure.getMessage(),
                failure.getAuditEventType(), failure.getDetails());
        Mockito.verifyNoMoreInteractions(transitions);
        Mockito.verifyNoInteractions(revisit);
        Mockito.verify(nodeExecutionRepository, Mockito.never()).findByRunIdAndNodeIdOrderByAttemptNoDesc(
                Mockito.any(), Mockito.any());
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void committedCommandUsesTheReloadedAttemptAndPublishesOnlyAConfirmedRoute(boolean routed) throws Exception {
        var step = queuedCommandStep();
        var work = step.queued();
        var committed = commitStep(step);
        Mockito.when(processExecutionPort.execute(Mockito.any()))
                .thenReturn(new ProcessExecutionPort.ProcessExecutionResult(0, "", "", "stdout.log", "stderr.log"));
        Mockito.when(transitions.completeOwnedNode(committed.fence(), "on_success", null)).thenReturn(routed);

        Assertions.assertEquals(routed ? StepResult.ROUTED : StepResult.NO_CONFIRMED_ADVANCE, service.execute(step));

        var order = Mockito.inOrder(workspace, processes, checkpoints, transactions, runs, nodeExecutionRepository,
                nodeExecutionSupportService, processExecutionPort, transitions);
        order.verify(workspace).requireInitialReady(work);
        order.verify(processes).stop(work.runId(), "leave AI section for shell command");
        order.verify(checkpoints).preparePreAttemptCheckpoint(step.run(), step.attempt());
        order.verify(transactions).recordStart(Mockito.eq(work), Mockito.argThat(plan ->
                plan.attemptId().equals(step.attempt().getId()) && plan.checkpoint().equals(committed.checkpoint())), Mockito.isNull());
        order.verify(transactions).findCommittedStart(Mockito.eq(work), Mockito.any(), Mockito.isNull());
        order.verify(runs).findById(work.runId());
        order.verify(nodeExecutionRepository).findByIdAndRunId(step.attempt().getId(), work.runId());
        order.verify(processes).stop(work.runId(), "leave AI section for shell command");
        order.verify(nodeExecutionSupportService).resolveAttemptArtifactPolicy(committed.run(), step.node(), committed.execution());
        order.verify(processExecutionPort).execute(Mockito.any());
        order.verify(transitions).completeOwnedNode(committed.fence(), "on_success", null);
        Mockito.verifyNoMoreInteractions(transitions);
        Mockito.verifyNoInteractions(revisit);
    }

    @Test
    void lostFenceAfterSecondAcpStopDoesNotExecuteTheCommittedCommand() {
        var step = queuedCommandStep();
        var work = step.queued();
        var committed = commitStep(step);
        var active = committed.fence();
        var owner = new Identity(work.workerId(), work.incarnationId());
        var stopping = new RunWork(active.runId(), active.workerId(), active.incarnationId(), active.resourceVersion() + 1,
                active.nodeId(), active.attemptId());
        Mockito.doNothing().doAnswer(call -> {
            Mockito.when(queue.findOwnedRun(owner, work.runId())).thenReturn(
                    Optional.of(new RunWorkerQueueRepository.OwnedRun(stopping, RunStatus.STOPPING)));
            return null;
        }).when(processes).stop(work.runId(), "leave AI section for shell command");

        Assertions.assertEquals(StepResult.NO_CONFIRMED_ADVANCE, service.execute(step));

        Mockito.verify(transactions).recordStart(Mockito.eq(work), Mockito.any(), Mockito.isNull());
        Mockito.verify(transactions).findCommittedStart(Mockito.eq(work), Mockito.any(), Mockito.isNull());
        Mockito.verify(processes, Mockito.times(2)).stop(work.runId(), "leave AI section for shell command");
        Mockito.verifyNoInteractions(processExecutionPort, nodeExecutionSupportService, auditTxService, transitions);
    }

    private OwnedNodeStep queuedCommandStep() {
        UUID runId = UUID.randomUUID();
        var run = RunEntity.builder().id(runId).currentNodeId("step").status(RunStatus.QUEUED).resourceVersion(5)
                .flowSnapshotJson("""
                        {"id":"flow","version":"1.0","canonical_name":"flow@1.0","start_node_id":"step","failure_node_id":"done",
                         "nodes":[{"id":"step","node_kind":"command","retry_policy":{"attempts":2,"on_errors":["COMMAND_EXECUTION_FAILED"]},
                         "on_success":{"transition":"done"}},{"id":"done","node_kind":"terminal"}]}
                        """)
                .build();
        var node = NodeModel.builder().id("step").nodeKind("command").instruction("true").build();
        var attempt = NodeExecutionEntity.builder().id(UUID.randomUUID()).runId(runId).nodeId(node.getId())
                .nodeKind("command").attemptNo(1).build();
        var owner = new Identity("worker-1", UUID.randomUUID());
        var queued = new RunWork(runId, owner.workerId(), owner.incarnationId(), run.getResourceVersion(), node.getId(), null);
        Mockito.when(queue.findOwnedRun(owner, runId)).thenReturn(Optional.of(
                new RunWorkerQueueRepository.OwnedRun(queued, RunStatus.QUEUED)));
        return new OwnedNodeStep(queued, run, node, attempt);
    }

    private CommittedCommand commitStep(OwnedNodeStep step) {
        var work = step.queued();
        var owner = new Identity(work.workerId(), work.incarnationId());
        var checkpoint = preparedCheckpoint();
        var plan = new NodeExecutionTxService.AttemptPlan(step.attempt().getId(), "command", 1, checkpoint);
        var active = new RunWork(work.runId(), work.workerId(), work.incarnationId(), work.resourceVersion() + 1,
                work.nodeId(), plan.attemptId());
        var run = RunEntity.builder().id(work.runId()).currentNodeId(work.nodeId()).status(RunStatus.RUNNING)
                .resourceVersion(active.resourceVersion()).flowSnapshotJson(step.run().getFlowSnapshotJson()).build();
        var execution = NodeExecutionEntity.builder().id(plan.attemptId()).runId(work.runId()).nodeId(work.nodeId())
                .nodeKind("command").attemptNo(1).status(NodeExecutionStatus.RUNNING).startedAt(Instant.now()).build();
        Mockito.when(checkpoints.preparePreAttemptCheckpoint(step.run(), step.attempt())).thenReturn(checkpoint);
        Mockito.when(transactions.recordStart(work, plan, null)).thenReturn(true);
        Mockito.when(transactions.findCommittedStart(work, plan, null)).thenAnswer(call -> {
            Mockito.when(queue.findOwnedRun(owner, work.runId())).thenReturn(Optional.of(
                    new RunWorkerQueueRepository.OwnedRun(active, RunStatus.RUNNING)));
            return Optional.of(active);
        });
        Mockito.when(runs.findById(work.runId())).thenReturn(Optional.of(run));
        Mockito.when(nodeExecutionRepository.findByIdAndRunId(execution.getId(), run.getId())).thenReturn(Optional.of(execution));
        stubExecutionSupport(run, step.node(), execution);
        return new CommittedCommand(active, run, execution, checkpoint);
    }

    private PreparedCheckpoint preparedCheckpoint() {
        return new PreparedCheckpoint("a".repeat(40), "refs/checkpoints/step/1", Instant.now(), "checkpoint_prepared", List.of());
    }

    private record CommittedCommand(RunWork fence, RunEntity run, NodeExecutionEntity execution, PreparedCheckpoint checkpoint) {}

    private RunWork stubSharedExecutionSetup(RunEntity run, NodeModel node, NodeExecutionEntity execution) {
        run.setStatus(RunStatus.RUNNING);
        run.setCurrentNodeId(node.getId());
        run.setResourceVersion(7L);
        var owner = new Identity("worker-1", UUID.randomUUID());
        var work = new RunWork(run.getId(), owner.workerId(), owner.incarnationId(), run.getResourceVersion(),
                node.getId(), execution.getId());
        Mockito.when(queue.findOwnedRun(owner, run.getId())).thenReturn(Optional.of(
                new RunWorkerQueueRepository.OwnedRun(work, RunStatus.RUNNING)));
        stubExecutionSupport(run, node, execution);
        return work;
    }

    private void stubExecutionSupport(RunEntity run, NodeModel node, NodeExecutionEntity execution) {
        Mockito.when(nodeExecutionSupportService.resolveAttemptArtifactPolicy(run, node, execution))
                .thenReturn(Mockito.mock(AttemptArtifactPolicy.class));
        Mockito.when(nodeExecutionSupportService.resolveExecutionContext(run, node)).thenReturn(List.of());
        Mockito.when(nodeExecutionSupportService.snapshotMutations(run, node.getExpectedMutations())).thenReturn(Map.of());
        Mockito.when(nodeExecutionSupportService.snapshotGlobProducedArtifacts(run, execution, node.getProducedArtifacts()))
                .thenReturn(Map.of());
        Mockito.when(nodeExecutionSupportService.snapshotExplicitProducedArtifacts(run, execution, node.getProducedArtifacts()))
                .thenReturn(Map.of());
        Mockito.when(settings.findById(WorkerExecutionSettings.AI_TIMEOUT_SECONDS_KEY))
                .thenReturn(java.util.Optional.of(SystemSetting.builder().settingValue("30").build()));
        Mockito.when(runWorkspacePaths.resolveNodeExecutionRoot(run, execution)).thenReturn(Path.of("/tmp/node-execution"));
        Mockito.when(runWorkspacePaths.resolveRunWorkspaceRoot(run)).thenReturn(Path.of("/tmp/run-workspace"));
        Mockito.when(runWorkspacePaths.resolveAgentWorkingDirectory(run)).thenReturn(Path.of("/tmp/run-workspace"));
        Mockito.when(runRepositoryWorkspaceService.primaryRepositoryRoot(run)).thenReturn(Path.of("/tmp/run-workspace/main"));
    }

    private NodeExecutionEntity commandExecution(UUID runId, String nodeId) {
        return NodeExecutionEntity.builder()
                .id(UUID.randomUUID())
                .runId(runId)
                .nodeId(nodeId)
                .nodeKind("command")
                .attemptNo(1)
                .status(NodeExecutionStatus.RUNNING)
                .startedAt(Instant.now())
                .build();
    }

    private List<String> defaultShellCommand(String instruction) {
        return List.of("bash", "-lc", instruction);
    }
}
