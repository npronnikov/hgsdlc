package ru.hgd.sdlc.runtime.application;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import ru.hgd.sdlc.application.execution.AuditTxService;
import ru.hgd.sdlc.application.execution.NodeExecutionTxService;
import ru.hgd.sdlc.application.execution.RunStateTxService;
import ru.hgd.sdlc.application.execution.port.out.AcpProcessLifecyclePort;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.service.AiNodeExecutionService;
import ru.hgd.sdlc.application.execution.service.CommandNodeExecutionService;
import ru.hgd.sdlc.application.execution.service.NodeExecutionRouter;
import ru.hgd.sdlc.application.execution.service.RevisitOrchestrationService;
import ru.hgd.sdlc.application.execution.service.RunGateOrchestrationService;
import ru.hgd.sdlc.application.execution.service.RunStepService;
import ru.hgd.sdlc.application.execution.support.CheckpointService;
import ru.hgd.sdlc.application.execution.support.JsonPayloads;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.NodeExecutionStatus;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

class RunStepServiceTest {

    private ExecutionRunRepository runRepository;
    private ExecutionNodeExecutionRepository nodeExecutionRepository;
    private RunStateTxService runStateTxService;
    private NodeExecutionTxService nodeExecutionTxService;
    private AuditTxService auditTxService;
    private NodeExecutionRouter nodeExecutionRouter;
    private JsonPayloads jsonPayloads;
    private CheckpointService checkpointService;
    private RevisitOrchestrationService revisitOrchestrationService;
    private RunGateOrchestrationService runGateOrchestrationService;
    private AiNodeExecutionService aiNodeExecutionService;
    private CommandNodeExecutionService commandNodeExecutionService;
    private AcpProcessLifecyclePort acpProcessLifecyclePort;
    private RunStepService service;

    @BeforeEach
    void setUp() {
        runRepository = Mockito.mock(ExecutionRunRepository.class);
        nodeExecutionRepository = Mockito.mock(ExecutionNodeExecutionRepository.class);
        runStateTxService = Mockito.mock(RunStateTxService.class);
        nodeExecutionTxService = Mockito.mock(NodeExecutionTxService.class);
        auditTxService = Mockito.mock(AuditTxService.class);
        nodeExecutionRouter = Mockito.mock(NodeExecutionRouter.class);
        jsonPayloads = Mockito.mock(JsonPayloads.class);
        checkpointService = Mockito.mock(CheckpointService.class);
        revisitOrchestrationService = Mockito.mock(RevisitOrchestrationService.class);
        runGateOrchestrationService = Mockito.mock(RunGateOrchestrationService.class);
        aiNodeExecutionService = Mockito.mock(AiNodeExecutionService.class);
        commandNodeExecutionService = Mockito.mock(CommandNodeExecutionService.class);
        acpProcessLifecyclePort = Mockito.mock(AcpProcessLifecyclePort.class);
        service = new RunStepService(
                runRepository,
                nodeExecutionRepository,
                runStateTxService,
                nodeExecutionTxService,
                auditTxService,
                new ObjectMapper(),
                nodeExecutionRouter,
                jsonPayloads,
                checkpointService,
                revisitOrchestrationService,
                runGateOrchestrationService,
                aiNodeExecutionService,
                commandNodeExecutionService,
                acpProcessLifecyclePort,
                128
        );
    }

    @Test
    void processRunStepExitsEarlyWhenRunIsNotRunning() {
        UUID runId = UUID.randomUUID();
        RunEntity completedRun = RunEntity.builder()
                .id(runId)
                .status(RunStatus.COMPLETED)
                .build();
        Mockito.when(runRepository.findById(runId)).thenReturn(Optional.of(completedRun));

        service.processRunStep(runId);

        Mockito.verify(nodeExecutionRouter, Mockito.never()).execute(
                Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any()
        );
    }

    @Test
    void processRunStepExitsEarlyWhenRunIsFailedStatus() {
        UUID runId = UUID.randomUUID();
        RunEntity failedRun = RunEntity.builder()
                .id(runId)
                .status(RunStatus.FAILED)
                .build();
        Mockito.when(runRepository.findById(runId)).thenReturn(Optional.of(failedRun));

        service.processRunStep(runId);

        Mockito.verify(nodeExecutionRouter, Mockito.never()).execute(
                Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any()
        );
        Mockito.verify(runStateTxService, Mockito.never()).failRun(
                Mockito.any(), Mockito.any(), Mockito.any()
        );
    }

    @Test
    void processRunStepStopsLoopWhenNodeReturnsFalse() {
        UUID runId = UUID.randomUUID();
        NodeExecutionEntity nodeExec = nodeExecFor(runId, "step", "command");

        Mockito.when(runRepository.findById(runId)).thenReturn(Optional.of(runningRunWithFlow(runId, "step")));
        Mockito.when(nodeExecutionRepository.findFirstByRunIdAndNodeIdOrderByAttemptNoDesc(runId, "step"))
                .thenReturn(Optional.empty());
        Mockito.when(nodeExecutionTxService.createNodeExecution(
                Mockito.eq(runId), Mockito.eq("step"), Mockito.eq("command"), Mockito.anyInt()
        )).thenReturn(nodeExec);
        Mockito.when(nodeExecutionRouter.execute(
                Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any()
        )).thenReturn(false);

        service.processRunStep(runId);

        Mockito.verify(nodeExecutionRouter, Mockito.times(1)).execute(
                Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any()
        );
        Mockito.verify(runStateTxService, Mockito.never()).failRun(
                Mockito.any(), Mockito.any(), Mockito.any()
        );
    }

    @Test
    void processRunStepCallsFailRunAfter128Iterations() {
        UUID runId = UUID.randomUUID();
        NodeExecutionEntity nodeExec = nodeExecFor(runId, "step", "command");

        Mockito.when(runRepository.findById(runId)).thenReturn(Optional.of(runningRunWithFlow(runId, "step")));
        Mockito.when(nodeExecutionRepository.findFirstByRunIdAndNodeIdOrderByAttemptNoDesc(runId, "step"))
                .thenReturn(Optional.empty());
        Mockito.when(nodeExecutionTxService.createNodeExecution(
                Mockito.eq(runId), Mockito.eq("step"), Mockito.eq("command"), Mockito.anyInt()
        )).thenReturn(nodeExec);
        Mockito.when(nodeExecutionRouter.execute(
                Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any()
        )).thenReturn(true);

        service.processRunStep(runId);

        Mockito.verify(runStateTxService).failRun(runId, "RUNTIME_TICK_OVERFLOW", "Max tick iterations exceeded");
        Mockito.verify(nodeExecutionRouter, Mockito.times(128)).execute(
                Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any()
        );
    }

    @Test
    void customMaxIterationsLimitIsRespected() {
        RunStepService smallService = new RunStepService(
                runRepository,
                nodeExecutionRepository,
                runStateTxService,
                nodeExecutionTxService,
                auditTxService,
                new ObjectMapper(),
                nodeExecutionRouter,
                jsonPayloads,
                checkpointService,
                revisitOrchestrationService,
                runGateOrchestrationService,
                aiNodeExecutionService,
                commandNodeExecutionService,
                acpProcessLifecyclePort,
                3
        );

        UUID runId = UUID.randomUUID();
        NodeExecutionEntity nodeExec = nodeExecFor(runId, "step", "command");

        Mockito.when(runRepository.findById(runId)).thenReturn(Optional.of(runningRunWithFlow(runId, "step")));
        Mockito.when(nodeExecutionRepository.findFirstByRunIdAndNodeIdOrderByAttemptNoDesc(runId, "step"))
                .thenReturn(Optional.empty());
        Mockito.when(nodeExecutionTxService.createNodeExecution(
                Mockito.eq(runId), Mockito.eq("step"), Mockito.eq("command"), Mockito.anyInt()
        )).thenReturn(nodeExec);
        Mockito.when(nodeExecutionRouter.execute(
                Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any()
        )).thenReturn(true);

        smallService.processRunStep(runId);

        Mockito.verify(runStateTxService).failRun(runId, "RUNTIME_TICK_OVERFLOW", "Max tick iterations exceeded");
        Mockito.verify(nodeExecutionRouter, Mockito.times(3)).execute(
                Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any()
        );
    }

    @Test
    void executeAiNodeDelegatesToAiNodeExecutionService() {
        UUID runId = UUID.randomUUID();
        RunEntity run = RunEntity.builder().id(runId).status(RunStatus.RUNNING).build();
        var node = ru.hgd.sdlc.application.catalog.workflow.result.NodeModel.builder()
                .id("ai-step")
                .nodeKind("ai")
                .build();
        NodeExecutionEntity execution = nodeExecFor(runId, "ai-step", "ai");

        Mockito.when(aiNodeExecutionService.execute(service, run, node, execution)).thenReturn(true);

        boolean result = service.executeAiNode(run, node, execution);

        Assertions.assertTrue(result);
        Mockito.verify(aiNodeExecutionService).execute(service, run, node, execution);
    }

    @Test
    void executeCommandNodeDelegatesToCommandNodeExecutionService() {
        UUID runId = UUID.randomUUID();
        RunEntity run = RunEntity.builder().id(runId).status(RunStatus.RUNNING).build();
        var node = ru.hgd.sdlc.application.catalog.workflow.result.NodeModel.builder()
                .id("cmd-step")
                .nodeKind("command")
                .build();
        NodeExecutionEntity execution = nodeExecFor(runId, "cmd-step", "command");

        Mockito.when(commandNodeExecutionService.execute(service, run, node, execution)).thenReturn(false);

        boolean result = service.executeCommandNode(run, node, execution);

        Assertions.assertFalse(result);
        Mockito.verify(commandNodeExecutionService).execute(service, run, node, execution);
    }

    @Test
    void processRunStepFailsRunWhenCheckpointThrowsValidationException() {
        UUID runId = UUID.randomUUID();
        NodeExecutionEntity nodeExec = nodeExecFor(runId, "step", "ai");

        Mockito.when(runRepository.findById(runId)).thenReturn(Optional.of(runningRunWithAiFlow(runId, "step")));
        Mockito.when(nodeExecutionRepository.findFirstByRunIdAndNodeIdOrderByAttemptNoDesc(runId, "step"))
                .thenReturn(Optional.empty());
        Mockito.when(nodeExecutionTxService.createNodeExecution(
                Mockito.eq(runId), Mockito.eq("step"), Mockito.eq("ai"), Mockito.anyInt()
        )).thenReturn(nodeExec);
        Mockito.doThrow(new ValidationException("quarantine dirty"))
                .when(checkpointService)
                .takePreAttemptCheckpoint(Mockito.any(), Mockito.any());

        service.processRunStep(runId);

        Mockito.verify(nodeExecutionTxService).markNodeExecutionFailed(
                Mockito.eq(runId),
                Mockito.eq(nodeExec.getId()),
                Mockito.eq("CHECKPOINT_CREATION_FAILED"),
                Mockito.eq("quarantine dirty"),
                Mockito.eq("checkpoint_creation_failed"),
                Mockito.anyMap()
        );
        Mockito.verify(runStateTxService).failRun(runId, "CHECKPOINT_CREATION_FAILED", "quarantine dirty");
        Mockito.verify(nodeExecutionRouter, Mockito.never()).execute(
                Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any()
        );
    }

    private RunEntity runningRunWithFlow(UUID runId, String currentNodeId) {
        return RunEntity.builder()
                .id(runId)
                .status(RunStatus.RUNNING)
                .currentNodeId(currentNodeId)
                .flowSnapshotJson(commandFlowJson(currentNodeId))
                .workBranch("main")
                .build();
    }

    private RunEntity runningRunWithAiFlow(UUID runId, String currentNodeId) {
        return RunEntity.builder()
                .id(runId)
                .status(RunStatus.RUNNING)
                .currentNodeId(currentNodeId)
                .flowSnapshotJson(aiFlowJson(currentNodeId))
                .workBranch("main")
                .build();
    }

    private NodeExecutionEntity nodeExecFor(UUID runId, String nodeId, String nodeKind) {
        return NodeExecutionEntity.builder()
                .id(UUID.randomUUID())
                .runId(runId)
                .nodeId(nodeId)
                .nodeKind(nodeKind)
                .attemptNo(1)
                .status(NodeExecutionStatus.RUNNING)
                .startedAt(Instant.now())
                .build();
    }

    private String commandFlowJson(String nodeId) {
        return """
                {
                  "id": "test-flow",
                  "version": "1.0",
                  "canonical_name": "test@1.0",
                  "title": "Test",
                  "start_node_id": "%s",
                  "nodes": [
                    {
                      "id": "%s",
                      "title": "Step",
                      "node_kind": "command",
                      "execution_context": [],
                      "produced_artifacts": [],
                      "expected_mutations": []
                    }
                  ]
                }
                """.formatted(nodeId, nodeId);
    }

    private String aiFlowJson(String nodeId) {
        return """
                {
                  "id": "test-flow",
                  "version": "1.0",
                  "canonical_name": "test@1.0",
                  "title": "Test",
                  "start_node_id": "%s",
                  "nodes": [
                    {
                      "id": "%s",
                      "title": "Step",
                      "node_kind": "ai",
                      "execution_context": [],
                      "produced_artifacts": [],
                      "expected_mutations": []
                    }
                  ]
                }
                """.formatted(nodeId, nodeId);
    }
}
