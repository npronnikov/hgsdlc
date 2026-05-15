package ru.hgd.sdlc.runtime.application;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.test.util.ReflectionTestUtils;
import ru.hgd.sdlc.application.execution.AuditTxService;
import ru.hgd.sdlc.application.execution.ExecutionTraceBuilder;
import ru.hgd.sdlc.application.execution.GateTxService;
import ru.hgd.sdlc.application.execution.NodeExecutionTxService;
import ru.hgd.sdlc.application.execution.PublishPipelineTxService;
import ru.hgd.sdlc.application.execution.RunStateTxService;
import ru.hgd.sdlc.application.execution.port.out.ExecutionArtifactVersionRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionAuditEventRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.service.NodeExecutionRouter;
import ru.hgd.sdlc.application.execution.service.InstructionTemplateRenderer;
import ru.hgd.sdlc.application.execution.service.RunPublishService;
import ru.hgd.sdlc.application.execution.service.RunStepService;
import ru.hgd.sdlc.application.execution.service.StepContextResolver;
import ru.hgd.sdlc.application.execution.support.ArtifactMaterializer;
import ru.hgd.sdlc.application.execution.support.ArtifactPathResolver;
import ru.hgd.sdlc.application.execution.support.GatePayloadBuilder;
import ru.hgd.sdlc.application.execution.support.HumanInputArtifactResolver;
import ru.hgd.sdlc.application.execution.support.JsonPayloads;
import ru.hgd.sdlc.application.execution.support.NodeCheckpointService;
import ru.hgd.sdlc.application.execution.support.RunWorkspacePaths;
import ru.hgd.sdlc.application.execution.support.StepSummaryService;
import ru.hgd.sdlc.application.execution.support.WorkspaceFs;
import ru.hgd.sdlc.application.settings.SettingsService;
import ru.hgd.sdlc.application.shared.port.out.ClockPort;
import ru.hgd.sdlc.application.shared.port.out.ProcessExecutionPort;
import ru.hgd.sdlc.application.shared.port.out.WorkspacePort;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.NodeExecutionStatus;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;

import java.time.Instant;
import java.util.Map;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

class RunStepServiceTest {

    private ExecutionRunRepository runRepository;
    private ExecutionNodeExecutionRepository nodeExecutionRepository;
    private ExecutionArtifactVersionRepository artifactVersionRepository;
    private ExecutionAuditEventRepository auditEventRepository;
    private RunStateTxService runStateTxService;
    private NodeExecutionTxService nodeExecutionTxService;
    private GateTxService gateTxService;
    private PublishPipelineTxService publishPipelineTxService;
    private AuditTxService auditTxService;
    private ExecutionTraceBuilder executionTraceBuilder;
    private SettingsService settingsService;
    private NodeExecutionRouter nodeExecutionRouter;
    private ProcessExecutionPort processExecutionPort;
    private WorkspacePort workspacePort;
    private ClockPort clockPort;
    private RunPublishService runPublishService;
    private InstructionTemplateRenderer instructionTemplateRenderer;
    private StepContextResolver stepContextResolver;
    private RunStepService service;

    @BeforeEach
    void setUp() {
        runRepository = Mockito.mock(ExecutionRunRepository.class);
        nodeExecutionRepository = Mockito.mock(ExecutionNodeExecutionRepository.class);
        artifactVersionRepository = Mockito.mock(ExecutionArtifactVersionRepository.class);
        auditEventRepository = Mockito.mock(ExecutionAuditEventRepository.class);
        runStateTxService = Mockito.mock(RunStateTxService.class);
        nodeExecutionTxService = Mockito.mock(NodeExecutionTxService.class);
        gateTxService = Mockito.mock(GateTxService.class);
        publishPipelineTxService = Mockito.mock(PublishPipelineTxService.class);
        auditTxService = Mockito.mock(AuditTxService.class);
        executionTraceBuilder = Mockito.mock(ExecutionTraceBuilder.class);
        settingsService = Mockito.mock(SettingsService.class);
        nodeExecutionRouter = Mockito.mock(NodeExecutionRouter.class);
        processExecutionPort = Mockito.mock(ProcessExecutionPort.class);
        workspacePort = Mockito.mock(WorkspacePort.class);
        clockPort = Mockito.mock(ClockPort.class);
        runPublishService = Mockito.mock(RunPublishService.class);
        instructionTemplateRenderer = Mockito.mock(InstructionTemplateRenderer.class);
        stepContextResolver = Mockito.mock(StepContextResolver.class);
        service = new RunStepService(
                runRepository,
                nodeExecutionRepository,
                artifactVersionRepository,
                auditEventRepository,
                runStateTxService,
                nodeExecutionTxService,
                gateTxService,
                publishPipelineTxService,
                auditTxService,
                executionTraceBuilder,
                new ObjectMapper(),
                settingsService,
                nodeExecutionRouter,
                processExecutionPort,
                workspacePort,
                clockPort,
                runPublishService,
                instructionTemplateRenderer,
                stepContextResolver,
                List.of(),
                128
        );
        injectCollaborators(service);
    }

    private void injectCollaborators(RunStepService svc) {
        ReflectionTestUtils.setField(svc, "jsonPayloads", Mockito.mock(JsonPayloads.class));
        ReflectionTestUtils.setField(svc, "runWorkspacePaths", Mockito.mock(RunWorkspacePaths.class));
        ReflectionTestUtils.setField(svc, "workspaceFs", Mockito.mock(WorkspaceFs.class));
        ReflectionTestUtils.setField(svc, "artifactPathResolver", Mockito.mock(ArtifactPathResolver.class));
        ReflectionTestUtils.setField(svc, "humanInputArtifactResolver", Mockito.mock(HumanInputArtifactResolver.class));
        ReflectionTestUtils.setField(svc, "stepSummaryService", Mockito.mock(StepSummaryService.class));
        ReflectionTestUtils.setField(svc, "nodeCheckpointService", Mockito.mock(NodeCheckpointService.class));
        ReflectionTestUtils.setField(svc, "gatePayloadBuilder", Mockito.mock(GatePayloadBuilder.class));
        ReflectionTestUtils.setField(svc, "artifactMaterializer", Mockito.mock(ArtifactMaterializer.class));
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
                runRepository, nodeExecutionRepository, artifactVersionRepository,
                auditEventRepository,
                runStateTxService,
                nodeExecutionTxService,
                gateTxService,
                publishPipelineTxService,
                auditTxService,
                executionTraceBuilder,
                new ObjectMapper(), settingsService, nodeExecutionRouter,
                processExecutionPort, workspacePort, clockPort, runPublishService,
                instructionTemplateRenderer, stepContextResolver,
                List.of(), 3
        );
        injectCollaborators(smallService);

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
    void executeAiNodeMapsTemplateRenderErrorToNodeFailureException() {
        UUID runId = UUID.randomUUID();
        RunEntity run = RunEntity.builder()
                .id(runId)
                .status(RunStatus.RUNNING)
                .flowSnapshotJson(commandFlowJson("ai-step"))
                .build();
        NodeExecutionEntity execution = nodeExecFor(runId, "ai-step", "ai");

        ru.hgd.sdlc.application.catalog.workflow.result.NodeModel node =
                ru.hgd.sdlc.application.catalog.workflow.result.NodeModel.builder()
                        .id("ai-step")
                        .type("ai")
                        .nodeKind("ai")
                        .instruction("${step.ai_review.verdict}")
                        .executionContext(List.of())
                        .checkpointBeforeRun(false)
                        .build();

        Mockito.when(instructionTemplateRenderer.hasTemplateSyntax(node.getInstruction())).thenReturn(true);
        Mockito.when(stepContextResolver.resolve(Mockito.eq(run), Mockito.any()))
                .thenReturn(Map.of("step", Map.of(), "run", Map.of()));
        Mockito.when(instructionTemplateRenderer.renderInstruction(Mockito.eq(node.getInstruction()), Mockito.anyMap()))
                .thenThrow(new InstructionTemplateRenderer.TemplateRenderException(
                        "TEMPLATE_VAR_UNRESOLVED",
                        "Instruction template variable is unresolved: step.ai_review.verdict",
                        null
                ));

        RunStepService.NodeFailureException ex = Assertions.assertThrows(
                RunStepService.NodeFailureException.class,
                () -> service.executeAiNode(run, node, execution)
        );
        Assertions.assertEquals("TEMPLATE_VAR_UNRESOLVED", ex.getErrorCode());
        Assertions.assertTrue(ex.getMessage().contains("Instruction template variable is unresolved"));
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
