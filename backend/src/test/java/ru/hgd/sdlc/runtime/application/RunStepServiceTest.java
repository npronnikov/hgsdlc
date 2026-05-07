package ru.hgd.sdlc.runtime.application;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import ru.hgd.sdlc.application.execution.ExecutionTraceBuilder;
import ru.hgd.sdlc.application.execution.RuntimeStepTxService;
import ru.hgd.sdlc.application.execution.port.out.ExecutionArtifactVersionRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionAuditEventRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.service.NodeExecutionRouter;
import ru.hgd.sdlc.application.execution.service.RunPublishService;
import ru.hgd.sdlc.application.execution.service.RunStepService;
import ru.hgd.sdlc.application.settings.SettingsService;
import ru.hgd.sdlc.application.shared.port.out.ClockPort;
import ru.hgd.sdlc.application.shared.port.out.ProcessExecutionPort;
import ru.hgd.sdlc.application.shared.port.out.WorkspacePort;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.NodeExecutionStatus;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

class RunStepServiceTest {

    private ExecutionRunRepository runRepository;
    private ExecutionNodeExecutionRepository nodeExecutionRepository;
    private ExecutionArtifactVersionRepository artifactVersionRepository;
    private ExecutionAuditEventRepository auditEventRepository;
    private RuntimeStepTxService runtimeStepTxService;
    private ExecutionTraceBuilder executionTraceBuilder;
    private SettingsService settingsService;
    private NodeExecutionRouter nodeExecutionRouter;
    private ProcessExecutionPort processExecutionPort;
    private WorkspacePort workspacePort;
    private ClockPort clockPort;
    private RunPublishService runPublishService;
    private RunStepService service;

    @BeforeEach
    void setUp() {
        runRepository = Mockito.mock(ExecutionRunRepository.class);
        nodeExecutionRepository = Mockito.mock(ExecutionNodeExecutionRepository.class);
        artifactVersionRepository = Mockito.mock(ExecutionArtifactVersionRepository.class);
        auditEventRepository = Mockito.mock(ExecutionAuditEventRepository.class);
        runtimeStepTxService = Mockito.mock(RuntimeStepTxService.class);
        executionTraceBuilder = Mockito.mock(ExecutionTraceBuilder.class);
        settingsService = Mockito.mock(SettingsService.class);
        nodeExecutionRouter = Mockito.mock(NodeExecutionRouter.class);
        processExecutionPort = Mockito.mock(ProcessExecutionPort.class);
        workspacePort = Mockito.mock(WorkspacePort.class);
        clockPort = Mockito.mock(ClockPort.class);
        runPublishService = Mockito.mock(RunPublishService.class);

        service = new RunStepService(
                runRepository,
                nodeExecutionRepository,
                artifactVersionRepository,
                auditEventRepository,
                runtimeStepTxService,
                executionTraceBuilder,
                new ObjectMapper(),
                settingsService,
                nodeExecutionRouter,
                processExecutionPort,
                workspacePort,
                clockPort,
                runPublishService,
                List.of(),
                128,
                16384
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
        Mockito.verify(runtimeStepTxService, Mockito.never()).failRun(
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
        Mockito.when(runtimeStepTxService.createNodeExecution(
                Mockito.eq(runId), Mockito.eq("step"), Mockito.eq("command"), Mockito.anyInt()
        )).thenReturn(nodeExec);
        Mockito.when(nodeExecutionRouter.execute(
                Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any()
        )).thenReturn(false);

        service.processRunStep(runId);

        Mockito.verify(nodeExecutionRouter, Mockito.times(1)).execute(
                Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any()
        );
        Mockito.verify(runtimeStepTxService, Mockito.never()).failRun(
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
        Mockito.when(runtimeStepTxService.createNodeExecution(
                Mockito.eq(runId), Mockito.eq("step"), Mockito.eq("command"), Mockito.anyInt()
        )).thenReturn(nodeExec);
        Mockito.when(nodeExecutionRouter.execute(
                Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any()
        )).thenReturn(true);

        service.processRunStep(runId);

        Mockito.verify(runtimeStepTxService).failRun(runId, "RUNTIME_TICK_OVERFLOW", "Max tick iterations exceeded");
        Mockito.verify(nodeExecutionRouter, Mockito.times(128)).execute(
                Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any()
        );
    }

    @Test
    void customMaxIterationsLimitIsRespected() {
        RunStepService smallService = new RunStepService(
                runRepository, nodeExecutionRepository, artifactVersionRepository,
                auditEventRepository, runtimeStepTxService, executionTraceBuilder,
                new ObjectMapper(), settingsService, nodeExecutionRouter,
                processExecutionPort, workspacePort, clockPort, runPublishService,
                List.of(), 3, 16384
        );

        UUID runId = UUID.randomUUID();
        NodeExecutionEntity nodeExec = nodeExecFor(runId, "step", "command");

        Mockito.when(runRepository.findById(runId)).thenReturn(Optional.of(runningRunWithFlow(runId, "step")));
        Mockito.when(nodeExecutionRepository.findFirstByRunIdAndNodeIdOrderByAttemptNoDesc(runId, "step"))
                .thenReturn(Optional.empty());
        Mockito.when(runtimeStepTxService.createNodeExecution(
                Mockito.eq(runId), Mockito.eq("step"), Mockito.eq("command"), Mockito.anyInt()
        )).thenReturn(nodeExec);
        Mockito.when(nodeExecutionRouter.execute(
                Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any()
        )).thenReturn(true);

        smallService.processRunStep(runId);

        Mockito.verify(runtimeStepTxService).failRun(runId, "RUNTIME_TICK_OVERFLOW", "Max tick iterations exceeded");
        Mockito.verify(nodeExecutionRouter, Mockito.times(3)).execute(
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
                      "checkpoint_before_run": false,
                      "execution_context": [],
                      "produced_artifacts": [],
                      "expected_mutations": []
                    }
                  ]
                }
                """.formatted(nodeId, nodeId);
    }
}
