package ru.hgd.sdlc.application.execution.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import ru.hgd.sdlc.application.catalog.workflow.result.NodeModel;
import ru.hgd.sdlc.application.execution.AgentSessionCommandMode;
import ru.hgd.sdlc.application.execution.AuditTxService;
import ru.hgd.sdlc.application.execution.ExecutionTraceBuilder;
import ru.hgd.sdlc.application.execution.NodeExecutionTxService;
import ru.hgd.sdlc.application.execution.TokenUsageCaptureService;
import ru.hgd.sdlc.application.execution.exception.CodingAgentException;
import ru.hgd.sdlc.application.execution.port.out.CodingAgentPort;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.support.AttemptArtifactPolicy;
import ru.hgd.sdlc.application.execution.support.AgentWorkspaceQuarantineService;
import ru.hgd.sdlc.application.execution.support.JsonPayloads;
import ru.hgd.sdlc.application.execution.support.RunWorkspacePaths;
import ru.hgd.sdlc.application.execution.support.RunWorkspaceBootstrap;
import ru.hgd.sdlc.application.settings.SettingsService;
import ru.hgd.sdlc.application.shared.port.out.ProcessExecutionPort;
import ru.hgd.sdlc.domain.execution.AiSessionMode;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.NodeExecutionStatus;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

class AiNodeExecutionServiceTest {

    private InstructionTemplateRenderer instructionTemplateRenderer;
    private StepContextResolver stepContextResolver;
    private NodeExecutionSupportService nodeExecutionSupportService;
    private NodeExecutionTxService nodeExecutionTxService;
    private AuditTxService auditTxService;
    private ExecutionTraceBuilder executionTraceBuilder;
    private ProcessExecutionPort processExecutionPort;
    private SettingsService settingsService;
    private RunWorkspacePaths runWorkspacePaths;
    private ExecutionNodeExecutionRepository nodeExecutionRepository;
    private ExecutionRunRepository runRepository;
    private JsonPayloads jsonPayloads;
    private RevisitOrchestrationService revisitOrchestrationService;
    private TokenUsageCaptureService tokenUsageCaptureService;
    private CodingAgentPort codingAgentPort;
    private AgentWorkspaceQuarantineService agentWorkspaceQuarantineService;
    private RunWorkspaceBootstrap runWorkspaceBootstrap;
    private AiNodeExecutionService service;

    @BeforeEach
    void setUp() {
        instructionTemplateRenderer = Mockito.mock(InstructionTemplateRenderer.class);
        stepContextResolver = Mockito.mock(StepContextResolver.class);
        nodeExecutionSupportService = Mockito.mock(NodeExecutionSupportService.class);
        nodeExecutionTxService = Mockito.mock(NodeExecutionTxService.class);
        auditTxService = Mockito.mock(AuditTxService.class);
        executionTraceBuilder = new ExecutionTraceBuilder();
        processExecutionPort = Mockito.mock(ProcessExecutionPort.class);
        settingsService = Mockito.mock(SettingsService.class);
        runWorkspacePaths = Mockito.mock(RunWorkspacePaths.class);
        nodeExecutionRepository = Mockito.mock(ExecutionNodeExecutionRepository.class);
        runRepository = Mockito.mock(ExecutionRunRepository.class);
        jsonPayloads = new JsonPayloads(new ObjectMapper());
        revisitOrchestrationService = Mockito.mock(RevisitOrchestrationService.class);
        tokenUsageCaptureService = Mockito.mock(TokenUsageCaptureService.class);
        codingAgentPort = Mockito.mock(CodingAgentPort.class);
        agentWorkspaceQuarantineService = Mockito.mock(AgentWorkspaceQuarantineService.class);
        runWorkspaceBootstrap = Mockito.mock(RunWorkspaceBootstrap.class);
        Mockito.when(codingAgentPort.codingAgent()).thenReturn("codex");

        service = new AiNodeExecutionService(
                instructionTemplateRenderer,
                stepContextResolver,
                nodeExecutionSupportService,
                nodeExecutionTxService,
                auditTxService,
                executionTraceBuilder,
                processExecutionPort,
                settingsService,
                runWorkspacePaths,
                nodeExecutionRepository,
                runRepository,
                jsonPayloads,
                new ObjectMapper(),
                revisitOrchestrationService,
                tokenUsageCaptureService,
                agentWorkspaceQuarantineService,
                runWorkspaceBootstrap,
                List.of(codingAgentPort)
        );
    }

    @Test
    void selectAgentSessionReturnsCodexResumeFallbackWithoutStoredSessionId() {
        RunEntity run = RunEntity.builder()
                .id(UUID.randomUUID())
                .aiSessionMode(AiSessionMode.ISOLATED_ATTEMPT_SESSIONS)
                .build();
        NodeModel node = NodeModel.builder().id("draft").build();

        AiNodeExecutionService.AgentSessionSelection selection = service.selectAgentSession(
                run,
                node,
                "codex",
                new AiNodeExecutionService.ReworkContext("resume_previous_session")
        );

        Assertions.assertEquals(AgentSessionCommandMode.RESUME_PREVIOUS_SESSION, selection.commandMode());
        Assertions.assertNull(selection.sessionId());
        Assertions.assertEquals("last", selection.resumeStrategy());
        Assertions.assertEquals("codex_last", selection.sessionLookup());
    }

    @Test
    void selectAgentSessionRejectsNonCodexResumeWithoutStoredSessionId() {
        RunEntity run = RunEntity.builder()
                .id(UUID.randomUUID())
                .aiSessionMode(AiSessionMode.ISOLATED_ATTEMPT_SESSIONS)
                .build();
        NodeModel node = NodeModel.builder().id("draft").build();

        RunStepService.NodeFailureException ex = Assertions.assertThrows(
                RunStepService.NodeFailureException.class,
                () -> service.selectAgentSession(
                        run,
                        node,
                        "claude",
                        new AiNodeExecutionService.ReworkContext("resume_previous_session")
                )
        );

        Assertions.assertEquals("AGENT_SESSION_RESUME_FAILED", ex.getErrorCode());
    }

    @Test
    void executeSkipsPersistingNullSessionIdForCodexNewSession() throws Exception {
        UUID runId = UUID.randomUUID();
        UUID executionId = UUID.randomUUID();
        RunEntity run = RunEntity.builder()
                .id(runId)
                .flowSnapshotJson("{\"coding_agent\":\"codex\",\"nodes\":[{\"id\":\"draft\",\"node_kind\":\"ai\"}]}")
                .aiSessionMode(AiSessionMode.ISOLATED_ATTEMPT_SESSIONS)
                .status(RunStatus.RUNNING)
                .build();
        NodeModel node = NodeModel.builder()
                .id("draft")
                .nodeKind("ai")
                .handlers(java.util.Map.of())
                .build();
        NodeExecutionEntity execution = NodeExecutionEntity.builder()
                .id(executionId)
                .runId(runId)
                .nodeId("draft")
                .nodeKind("ai")
                .attemptNo(1)
                .status(NodeExecutionStatus.RUNNING)
                .startedAt(Instant.now())
                .build();

        Mockito.when(instructionTemplateRenderer.hasTemplateSyntax(Mockito.any())).thenReturn(false);
        Mockito.when(nodeExecutionSupportService.resolveAttemptArtifactPolicy(run, node, execution)).thenReturn(Mockito.mock(AttemptArtifactPolicy.class));
        Mockito.when(nodeExecutionSupportService.resolveExecutionContext(run, node)).thenReturn(List.of());
        Mockito.when(nodeExecutionRepository.findByRunIdAndNodeKindAndStatusAndStepSummaryJsonIsNotNullOrderByStartedAtAsc(
                runId, "ai", NodeExecutionStatus.SUCCEEDED)).thenReturn(List.of());
        Mockito.when(settingsService.getRuntimeCodingAgent()).thenReturn("codex");
        Mockito.when(codingAgentPort.materializeWorkspace(Mockito.any()))
                .thenThrow(new CodingAgentException("TEST_STOP", "stop after session selection"));

        RunStepService.NodeFailureException ex = Assertions.assertThrows(
                RunStepService.NodeFailureException.class,
                () -> service.execute(Mockito.mock(RunStepService.class), run, node, execution)
        );

        Assertions.assertEquals("TEST_STOP", ex.getErrorCode());
        Mockito.verify(nodeExecutionTxService, Mockito.never())
                .assignAgentSession(Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any());
    }

    @Test
    void executeForwardsNodeModelIntoMaterializationRequest() throws Exception {
        UUID runId = UUID.randomUUID();
        UUID executionId = UUID.randomUUID();
        RunEntity run = RunEntity.builder()
                .id(runId)
                .flowSnapshotJson("{\"coding_agent\":\"codex\",\"nodes\":[{\"id\":\"draft\",\"node_kind\":\"ai\"}]}")
                .aiSessionMode(AiSessionMode.ISOLATED_ATTEMPT_SESSIONS)
                .status(RunStatus.RUNNING)
                .build();
        NodeModel node = NodeModel.builder()
                .id("draft")
                .nodeKind("ai")
                .model("o4-mini")
                .handlers(java.util.Map.of())
                .build();
        NodeExecutionEntity execution = NodeExecutionEntity.builder()
                .id(executionId)
                .runId(runId)
                .nodeId("draft")
                .nodeKind("ai")
                .attemptNo(1)
                .status(NodeExecutionStatus.RUNNING)
                .startedAt(Instant.now())
                .build();

        Mockito.when(instructionTemplateRenderer.hasTemplateSyntax(Mockito.any())).thenReturn(false);
        Mockito.when(nodeExecutionSupportService.resolveAttemptArtifactPolicy(run, node, execution)).thenReturn(Mockito.mock(AttemptArtifactPolicy.class));
        Mockito.when(nodeExecutionSupportService.resolveExecutionContext(run, node)).thenReturn(List.of());
        Mockito.when(nodeExecutionRepository.findByRunIdAndNodeKindAndStatusAndStepSummaryJsonIsNotNullOrderByStartedAtAsc(
                runId, "ai", NodeExecutionStatus.SUCCEEDED)).thenReturn(List.of());
        Mockito.when(settingsService.getRuntimeCodingAgent()).thenReturn("codex");
        Path workingRoot = Path.of("/tmp/run-root");
        Path projectRoot = workingRoot.resolve("main");
        Path nodeRoot = workingRoot.resolve(".hgsdlc/nodes/draft/attempt-1");
        Mockito.when(runWorkspacePaths.resolveProjectRoot(run)).thenReturn(projectRoot);
        Mockito.when(runWorkspacePaths.resolveAgentWorkingDirectory(run)).thenReturn(workingRoot);
        Mockito.when(runWorkspacePaths.resolveNodeExecutionRoot(run, execution)).thenReturn(nodeRoot);
        Mockito.when(codingAgentPort.materializeWorkspace(Mockito.any()))
                .thenThrow(new CodingAgentException("TEST_STOP", "stop after request capture"));

        Assertions.assertThrows(
                RunStepService.NodeFailureException.class,
                () -> service.execute(Mockito.mock(RunStepService.class), run, node, execution)
        );

        ArgumentCaptor<CodingAgentPort.MaterializationRequest> captor =
                ArgumentCaptor.forClass(CodingAgentPort.MaterializationRequest.class);
        Mockito.verify(codingAgentPort).materializeWorkspace(captor.capture());
        Assertions.assertEquals("o4-mini", captor.getValue().model());
        Assertions.assertEquals(projectRoot, captor.getValue().projectRoot());
        Assertions.assertEquals(workingRoot, captor.getValue().workingRoot());
    }

    @Test
    void selectAgentSessionRejectsSharedRunSessionForCodex() {
        RunEntity run = RunEntity.builder()
                .id(UUID.randomUUID())
                .aiSessionMode(AiSessionMode.SHARED_RUN_SESSION)
                .runSessionId("shared-1")
                .build();
        NodeModel node = NodeModel.builder().id("draft").build();

        RunStepService.NodeFailureException ex = Assertions.assertThrows(
                RunStepService.NodeFailureException.class,
                () -> service.selectAgentSession(run, node, "codex", null)
        );

        Assertions.assertEquals("AI_SESSION_MODE_NOT_SUPPORTED", ex.getErrorCode());
    }

    @Test
    void executeQuarantinesRuntimeWorkspaceAndRestoresProjectViewWhenMaterializationFails() throws Exception {
        UUID runId = UUID.randomUUID();
        UUID executionId = UUID.randomUUID();
        RunEntity run = RunEntity.builder()
                .id(runId)
                .flowSnapshotJson("{\"coding_agent\":\"codex\",\"nodes\":[{\"id\":\"draft\",\"node_kind\":\"ai\"}]}")
                .aiSessionMode(AiSessionMode.ISOLATED_ATTEMPT_SESSIONS)
                .status(RunStatus.RUNNING)
                .build();
        NodeModel node = NodeModel.builder()
                .id("draft")
                .nodeKind("ai")
                .handlers(java.util.Map.of())
                .build();
        NodeExecutionEntity execution = NodeExecutionEntity.builder()
                .id(executionId)
                .runId(runId)
                .nodeId("draft")
                .nodeKind("ai")
                .attemptNo(1)
                .status(NodeExecutionStatus.RUNNING)
                .startedAt(Instant.now())
                .build();
        Path projectRoot = Path.of("/tmp/project-root");

        Mockito.when(instructionTemplateRenderer.hasTemplateSyntax(Mockito.any())).thenReturn(false);
        Mockito.when(nodeExecutionSupportService.resolveAttemptArtifactPolicy(run, node, execution)).thenReturn(Mockito.mock(AttemptArtifactPolicy.class));
        Mockito.when(nodeExecutionSupportService.resolveExecutionContext(run, node)).thenReturn(List.of());
        Mockito.when(nodeExecutionRepository.findByRunIdAndNodeKindAndStatusAndStepSummaryJsonIsNotNullOrderByStartedAtAsc(
                runId, "ai", NodeExecutionStatus.SUCCEEDED)).thenReturn(List.of());
        Mockito.when(settingsService.getRuntimeCodingAgent()).thenReturn("codex");
        Mockito.when(runWorkspacePaths.resolveProjectRoot(run)).thenReturn(projectRoot);
        Mockito.when(runWorkspacePaths.resolveAgentWorkingDirectory(run)).thenReturn(Path.of("/tmp/run-root"));
        Mockito.when(runWorkspacePaths.resolveNodeExecutionRoot(run, execution)).thenReturn(Path.of("/tmp/node-root"));
        Mockito.when(codingAgentPort.materializeWorkspace(Mockito.any()))
                .thenThrow(new CodingAgentException("TEST_STOP", "stop after quarantine"));

        RunStepService.NodeFailureException ex = Assertions.assertThrows(
                RunStepService.NodeFailureException.class,
                () -> service.execute(Mockito.mock(RunStepService.class), run, node, execution)
        );

        Assertions.assertEquals("TEST_STOP", ex.getErrorCode());
        Mockito.verify(agentWorkspaceQuarantineService)
                .quarantineCurrentAgentWorkspace(run, projectRoot);
        Mockito.verify(runWorkspaceBootstrap).materializeAgentSettingsJson(run, Path.of("/tmp/run-root"));
        Mockito.verify(agentWorkspaceQuarantineService).restoreForPublish(run, projectRoot);
    }

    @Test
    void executePreservesOriginalErrorWhenProjectViewRecoveryFails() throws Exception {
        UUID runId = UUID.randomUUID();
        UUID executionId = UUID.randomUUID();
        RunEntity run = RunEntity.builder()
                .id(runId)
                .flowSnapshotJson("{\"coding_agent\":\"codex\",\"nodes\":[{\"id\":\"draft\",\"node_kind\":\"ai\"}]}")
                .aiSessionMode(AiSessionMode.ISOLATED_ATTEMPT_SESSIONS)
                .status(RunStatus.RUNNING)
                .build();
        NodeModel node = NodeModel.builder()
                .id("draft")
                .nodeKind("ai")
                .handlers(java.util.Map.of())
                .build();
        NodeExecutionEntity execution = NodeExecutionEntity.builder()
                .id(executionId)
                .runId(runId)
                .nodeId("draft")
                .nodeKind("ai")
                .attemptNo(1)
                .status(NodeExecutionStatus.RUNNING)
                .startedAt(Instant.now())
                .build();
        Path projectRoot = Path.of("/tmp/project-root");

        Mockito.when(instructionTemplateRenderer.hasTemplateSyntax(Mockito.any())).thenReturn(false);
        Mockito.when(nodeExecutionSupportService.resolveAttemptArtifactPolicy(run, node, execution)).thenReturn(Mockito.mock(AttemptArtifactPolicy.class));
        Mockito.when(nodeExecutionSupportService.resolveExecutionContext(run, node)).thenReturn(List.of());
        Mockito.when(nodeExecutionRepository.findByRunIdAndNodeKindAndStatusAndStepSummaryJsonIsNotNullOrderByStartedAtAsc(
                runId, "ai", NodeExecutionStatus.SUCCEEDED)).thenReturn(List.of());
        Mockito.when(settingsService.getRuntimeCodingAgent()).thenReturn("codex");
        Mockito.when(runWorkspacePaths.resolveProjectRoot(run)).thenReturn(projectRoot);
        Mockito.when(runWorkspacePaths.resolveAgentWorkingDirectory(run)).thenReturn(Path.of("/tmp/run-root"));
        Mockito.when(runWorkspacePaths.resolveNodeExecutionRoot(run, execution)).thenReturn(Path.of("/tmp/node-root"));
        Mockito.when(codingAgentPort.materializeWorkspace(Mockito.any()))
                .thenThrow(new CodingAgentException("TEST_STOP", "stop after quarantine"));
        Mockito.doThrow(new ValidationException("restore failed"))
                .when(agentWorkspaceQuarantineService)
                .restoreForPublish(run, projectRoot);

        RunStepService.NodeFailureException ex = Assertions.assertThrows(
                RunStepService.NodeFailureException.class,
                () -> service.execute(Mockito.mock(RunStepService.class), run, node, execution)
        );

        // Restore failure is logged but not propagated — original agent error must survive
        Assertions.assertEquals("TEST_STOP", ex.getErrorCode());
        Mockito.verify(agentWorkspaceQuarantineService).restoreForPublish(run, projectRoot);
    }
}
