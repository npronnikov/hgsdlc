package ru.hgd.sdlc.application.execution.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import ru.hgd.sdlc.application.catalog.workflow.result.AiClarificationConfig;
import ru.hgd.sdlc.application.catalog.workflow.result.NodeModel;
import ru.hgd.sdlc.application.execution.AgentInvocationContext;
import ru.hgd.sdlc.application.execution.AgentPromptBuilder;
import ru.hgd.sdlc.application.execution.acp.AcpSessionOperation;
import ru.hgd.sdlc.application.execution.AuditTxService;
import ru.hgd.sdlc.application.execution.ExecutionTraceBuilder;
import ru.hgd.sdlc.application.execution.NodeExecutionTxService;
import ru.hgd.sdlc.application.execution.TokenUsageCaptureService;
import ru.hgd.sdlc.application.execution.exception.AcpProcessLimitReachedException;
import ru.hgd.sdlc.application.execution.exception.AcpRuntimeException;
import ru.hgd.sdlc.application.execution.exception.CapacityUnavailableException;
import ru.hgd.sdlc.application.execution.exception.CodingAgentException;
import ru.hgd.sdlc.application.execution.mcp.McpWorkspaceMaterializer;
import ru.hgd.sdlc.application.execution.mcp.RenderedMcpConfig;
import ru.hgd.sdlc.application.execution.port.out.AcpRuntimePort;
import ru.hgd.sdlc.application.execution.port.out.CodingAgentPort;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.support.AiClarificationPaths;
import ru.hgd.sdlc.application.execution.support.AttemptArtifactPolicy;
import ru.hgd.sdlc.application.execution.support.JsonPayloads;
import ru.hgd.sdlc.application.execution.support.ReworkAuditSourceResolver;
import ru.hgd.sdlc.application.execution.support.RunWorkspacePaths;
import ru.hgd.sdlc.application.execution.support.RunWorkspaceBootstrap;
import ru.hgd.sdlc.application.settings.SettingsService;
import ru.hgd.sdlc.domain.execution.ActorType;
import ru.hgd.sdlc.domain.execution.AiSessionMode;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.NodeExecutionStatus;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

class AiNodeExecutionServiceTest {

    private InstructionTemplateRenderer instructionTemplateRenderer;
    private StepContextResolver stepContextResolver;
    private NodeExecutionSupportService nodeExecutionSupportService;
    private NodeExecutionTxService nodeExecutionTxService;
    private AuditTxService auditTxService;
    private ExecutionTraceBuilder executionTraceBuilder;
    private AcpRuntimePort acpRuntimePort;
    private SettingsService settingsService;
    private RunModelResolutionService runModelResolutionService;
    private RunWorkspacePaths runWorkspacePaths;
    private ExecutionNodeExecutionRepository nodeExecutionRepository;
    private ExecutionRunRepository runRepository;
    private JsonPayloads jsonPayloads;
    private RevisitOrchestrationService revisitOrchestrationService;
    private TokenUsageCaptureService tokenUsageCaptureService;
    private CodingAgentPort codingAgentPort;
    private RunWorkspaceBootstrap runWorkspaceBootstrap;
    private McpWorkspaceMaterializer mcpWorkspaceMaterializer;
    private AiNodeExecutionService service;

    @BeforeEach
    void setUp() {
        instructionTemplateRenderer = Mockito.mock(InstructionTemplateRenderer.class);
        stepContextResolver = Mockito.mock(StepContextResolver.class);
        nodeExecutionSupportService = Mockito.mock(NodeExecutionSupportService.class);
        nodeExecutionTxService = Mockito.mock(NodeExecutionTxService.class);
        auditTxService = Mockito.mock(AuditTxService.class);
        executionTraceBuilder = new ExecutionTraceBuilder();
        acpRuntimePort = Mockito.mock(AcpRuntimePort.class);
        settingsService = Mockito.mock(SettingsService.class);
        runModelResolutionService = Mockito.mock(RunModelResolutionService.class);
        runWorkspacePaths = Mockito.mock(RunWorkspacePaths.class);
        nodeExecutionRepository = Mockito.mock(ExecutionNodeExecutionRepository.class);
        runRepository = Mockito.mock(ExecutionRunRepository.class);
        jsonPayloads = new JsonPayloads(new ObjectMapper());
        revisitOrchestrationService = Mockito.mock(RevisitOrchestrationService.class);
        tokenUsageCaptureService = Mockito.mock(TokenUsageCaptureService.class);
        codingAgentPort = Mockito.mock(CodingAgentPort.class);
        runWorkspaceBootstrap = Mockito.mock(RunWorkspaceBootstrap.class);
        mcpWorkspaceMaterializer = Mockito.mock(McpWorkspaceMaterializer.class);
        Mockito.when(codingAgentPort.codingAgent()).thenReturn("codex");
        Mockito.when(mcpWorkspaceMaterializer.materialize(
                Mockito.any(),
                Mockito.any(),
                Mockito.any(),
                Mockito.any(),
                Mockito.any()
        )).thenReturn(new RenderedMcpConfig(Map.of(), List.of(), Map.of()));

        service = new AiNodeExecutionService(
                instructionTemplateRenderer,
                stepContextResolver,
                nodeExecutionSupportService,
                nodeExecutionTxService,
                auditTxService,
                executionTraceBuilder,
                acpRuntimePort,
                settingsService,
                runModelResolutionService,
                runWorkspacePaths,
                nodeExecutionRepository,
                runRepository,
                jsonPayloads,
                new ObjectMapper(),
                revisitOrchestrationService,
                tokenUsageCaptureService,
                runWorkspaceBootstrap,
                mcpWorkspaceMaterializer,
                List.of(codingAgentPort)
        );
        service.setClarificationSupport(Mockito.mock(AiClarificationPaths.class), null);
    }

    @Test
    void selectAgentSessionRejectsResumeWithoutStoredSessionId() {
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
                        "codex",
                        new AiNodeExecutionService.ReworkContext("resume_previous_session")
                )
        );

        Assertions.assertEquals("AGENT_SESSION_RESUME_FAILED", ex.getErrorCode());
    }

    @Test
    void selectAgentSessionCreatesNewSessionForIsolatedNormalExecution() {
        UUID runId = UUID.randomUUID();
        RunEntity run = RunEntity.builder()
                .id(runId)
                .aiSessionMode(AiSessionMode.ISOLATED_ATTEMPT_SESSIONS)
                .build();
        NodeModel node = NodeModel.builder().id("draft").build();

        AiNodeExecutionService.AgentSessionSelection selection = service.selectAgentSession(
                run,
                node,
                "codex",
                null
        );

        Assertions.assertEquals(AcpSessionOperation.NEW_SESSION, selection.operation());
        Assertions.assertNull(selection.sessionId());
    }

    @Test
    void workflowProgressExcludesHistoricalAttemptsOnlyForPerAttemptRuns() {
        UUID runId = UUID.randomUUID();
        NodeExecutionEntity excluded = NodeExecutionEntity.builder().id(UUID.randomUUID())
                .runId(runId).nodeId("draft").nodeKind("ai").status(NodeExecutionStatus.SUCCEEDED)
                .currentLine(false).stepSummaryJson("{\"actions\":[\"old line\"]}").build();
        NodeExecutionEntity active = NodeExecutionEntity.builder().id(UUID.randomUUID())
                .runId(runId).nodeId("review").nodeKind("ai").status(NodeExecutionStatus.SUCCEEDED)
                .currentLine(true).stepSummaryJson("{\"actions\":[\"current line\"]}").build();
        Mockito.when(nodeExecutionRepository
                .findByRunIdAndNodeKindAndStatusAndStepSummaryJsonIsNotNullOrderByStartedAtAsc(
                        runId, "ai", NodeExecutionStatus.SUCCEEDED))
                .thenReturn(List.of(excluded, active));

        RunEntity newRun = RunEntity.builder().id(runId).checkpointMode("PER_ATTEMPT").build();
        @SuppressWarnings("unchecked") List<AgentPromptBuilder.WorkflowProgressEntry> current =
                org.springframework.test.util.ReflectionTestUtils.invokeMethod(service,
                        "loadWorkflowProgress", newRun);
        Assertions.assertEquals(List.of(new AgentPromptBuilder.WorkflowProgressEntry(1, "review", "current line")),
                current);

        RunEntity legacy = RunEntity.builder().id(runId).build();
        @SuppressWarnings("unchecked") List<AgentPromptBuilder.WorkflowProgressEntry> historical =
                org.springframework.test.util.ReflectionTestUtils.invokeMethod(service,
                        "loadWorkflowProgress", legacy);
        Assertions.assertEquals(List.of(
                new AgentPromptBuilder.WorkflowProgressEntry(1, "draft", "old line"),
                new AgentPromptBuilder.WorkflowProgressEntry(2, "review", "current line")), historical);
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
        Mockito.verify(mcpWorkspaceMaterializer).materialize(
                Mockito.eq(run),
                Mockito.any(),
                Mockito.eq(node),
                Mockito.eq(projectRoot),
                Mockito.eq(workingRoot)
        );
        Assertions.assertEquals("o4-mini", captor.getValue().model());
        Assertions.assertEquals(projectRoot, captor.getValue().projectRoot());
        Assertions.assertEquals(workingRoot, captor.getValue().workingRoot());
    }

    @Test
    void executeReportsMcpMaterializationFailureWithoutLaunchingAgent() throws Exception {
        UUID runId = UUID.randomUUID();
        RunEntity run = RunEntity.builder()
                .id(runId)
                .flowSnapshotJson("{\"coding_agent\":\"codex\",\"nodes\":[{\"id\":\"draft\",\"node_kind\":\"ai\"}]}")
                .aiSessionMode(AiSessionMode.ISOLATED_ATTEMPT_SESSIONS)
                .status(RunStatus.RUNNING)
                .build();
        NodeModel node = NodeModel.builder()
                .id("draft")
                .nodeKind("ai")
                .handlers(Map.of())
                .build();
        NodeExecutionEntity execution = NodeExecutionEntity.builder()
                .id(UUID.randomUUID())
                .runId(runId)
                .nodeId("draft")
                .nodeKind("ai")
                .attemptNo(1)
                .status(NodeExecutionStatus.RUNNING)
                .startedAt(Instant.now())
                .build();
        Path workingRoot = Path.of("/tmp/run-root");
        Path projectRoot = workingRoot.resolve("main");

        Mockito.when(instructionTemplateRenderer.hasTemplateSyntax(Mockito.any())).thenReturn(false);
        Mockito.when(nodeExecutionSupportService.resolveAttemptArtifactPolicy(run, node, execution))
                .thenReturn(Mockito.mock(AttemptArtifactPolicy.class));
        Mockito.when(nodeExecutionSupportService.resolveExecutionContext(run, node)).thenReturn(List.of());
        Mockito.when(nodeExecutionRepository.findByRunIdAndNodeKindAndStatusAndStepSummaryJsonIsNotNullOrderByStartedAtAsc(
                runId, "ai", NodeExecutionStatus.SUCCEEDED)).thenReturn(List.of());
        Mockito.when(settingsService.getRuntimeCodingAgent()).thenReturn("codex");
        Mockito.when(runWorkspacePaths.resolveProjectRoot(run)).thenReturn(projectRoot);
        Mockito.when(runWorkspacePaths.resolveAgentWorkingDirectory(run)).thenReturn(workingRoot);
        Mockito.when(mcpWorkspaceMaterializer.materialize(
                Mockito.eq(run),
                Mockito.any(),
                Mockito.eq(node),
                Mockito.eq(projectRoot),
                Mockito.eq(workingRoot)
        ))
                .thenThrow(new ValidationException(
                        "MCP secret is unavailable for server 'github', binding 'auth:bearer'"
                ));

        RunStepService.NodeFailureException ex = Assertions.assertThrows(
                RunStepService.NodeFailureException.class,
                () -> service.execute(Mockito.mock(RunStepService.class), run, node, execution)
        );

        Assertions.assertEquals("MCP_CONFIG_MATERIALIZATION_FAILED", ex.getErrorCode());
        Assertions.assertTrue(ex.getMessage().contains("github"));
        Mockito.verify(codingAgentPort, Mockito.never()).materializeWorkspace(Mockito.any());
    }

    @Test
    void executeResolvesOpenCodeStrategyWhenRuntimeAndFlowMatch() throws Exception {
        CodingAgentPort openCodePort = Mockito.mock(CodingAgentPort.class);
        Mockito.when(openCodePort.codingAgent()).thenReturn("opencode");
        AiNodeExecutionService openCodeService = new AiNodeExecutionService(
                instructionTemplateRenderer,
                stepContextResolver,
                nodeExecutionSupportService,
                nodeExecutionTxService,
                auditTxService,
                executionTraceBuilder,
                acpRuntimePort,
                settingsService,
                runModelResolutionService,
                runWorkspacePaths,
                nodeExecutionRepository,
                runRepository,
                jsonPayloads,
                new ObjectMapper(),
                revisitOrchestrationService,
                tokenUsageCaptureService,
                runWorkspaceBootstrap,
                List.of(codingAgentPort, openCodePort)
        );
        openCodeService.setClarificationSupport(Mockito.mock(AiClarificationPaths.class), null);
        UUID runId = UUID.randomUUID();
        UUID executionId = UUID.randomUUID();
        RunEntity run = RunEntity.builder()
                .id(runId)
                .flowSnapshotJson("{\"coding_agent\":\"opencode\",\"nodes\":[{\"id\":\"draft\",\"node_kind\":\"ai\"}]}")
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
        Mockito.when(settingsService.getRuntimeCodingAgent()).thenReturn("opencode");
        Mockito.when(runWorkspacePaths.resolveProjectRoot(run)).thenReturn(Path.of("/tmp/project-root"));
        Mockito.when(runWorkspacePaths.resolveAgentWorkingDirectory(run)).thenReturn(Path.of("/tmp/run-root"));
        Mockito.when(runWorkspacePaths.resolveRunWorkspaceRoot(run)).thenReturn(Path.of("/tmp/run-root"));
        Mockito.when(runWorkspacePaths.resolveNodeExecutionRoot(run, execution)).thenReturn(Path.of("/tmp/node-root"));
        Mockito.when(openCodePort.materializeWorkspace(Mockito.any()))
                .thenThrow(new CodingAgentException("TEST_STOP", "stop after strategy selection"));

        RunStepService.NodeFailureException ex = Assertions.assertThrows(
                RunStepService.NodeFailureException.class,
                () -> openCodeService.execute(Mockito.mock(RunStepService.class), run, node, execution)
        );

        Assertions.assertEquals("TEST_STOP", ex.getErrorCode());
        Mockito.verify(openCodePort).materializeWorkspace(Mockito.any());
        Mockito.verify(codingAgentPort, Mockito.never()).materializeWorkspace(Mockito.any());
    }

    @Test
    void selectAgentSessionCreatesSharedSessionWhenRunSessionIsMissing() {
        RunEntity run = RunEntity.builder()
                .id(UUID.randomUUID())
                .aiSessionMode(AiSessionMode.SHARED_RUN_SESSION)
                .build();
        NodeModel node = NodeModel.builder().id("draft").build();

        AiNodeExecutionService.AgentSessionSelection selection = service.selectAgentSession(run, node, "codex", null);

        Assertions.assertEquals(AcpSessionOperation.NEW_SESSION, selection.operation());
        Assertions.assertNull(selection.sessionId());
        Assertions.assertEquals("run_session", selection.sessionLookup());
    }

    @Test
    void selectAgentSessionLoadsSharedSessionWhenRunSessionExists() {
        RunEntity run = RunEntity.builder()
                .id(UUID.randomUUID())
                .aiSessionMode(AiSessionMode.SHARED_RUN_SESSION)
                .runSessionId("run-session-1")
                .build();
        NodeModel node = NodeModel.builder().id("draft").build();

        AiNodeExecutionService.AgentSessionSelection selection = service.selectAgentSession(run, node, "codex", null);

        Assertions.assertEquals(AcpSessionOperation.LOAD_SESSION, selection.operation());
        Assertions.assertEquals("run-session-1", selection.sessionId());
        Assertions.assertEquals("run_session", selection.sessionLookup());
    }

    @Test
    void executeMaterializesRuntimeWorkspaceSettingsBeforeAgentWorkspace() throws Exception {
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
        Mockito.verify(runWorkspaceBootstrap).materializeAgentSettingsJson(run, Path.of("/tmp/run-root"));
    }

    @Test
    void executeConvertsAcpProcessLimitToCapacityUnavailableWithoutTokenCapture() throws Exception {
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
        Path runRoot = Path.of("/tmp/run-root");
        AgentInvocationContext context = new AgentInvocationContext(
                runRoot,
                runRoot.resolve("prompt.md"),
                runRoot.resolve("skills"),
                runRoot.resolve("stdout.log"),
                runRoot.resolve("stderr.log"),
                new AgentPromptBuilder.AgentPromptPackage(new AgentPromptBuilder.AgentInput(
                        true,
                        "task",
                        List.of(),
                        List.of(),
                        List.of(),
                        false,
                        false,
                        List.of(),
                        List.of(),
                        List.of(),
                        "draft",
                        1
                ), "prompt", "checksum")
        );

        Mockito.when(instructionTemplateRenderer.hasTemplateSyntax(Mockito.any())).thenReturn(false);
        Mockito.when(nodeExecutionSupportService.resolveAttemptArtifactPolicy(run, node, execution))
                .thenReturn(Mockito.mock(AttemptArtifactPolicy.class));
        Mockito.when(nodeExecutionSupportService.resolveExecutionContext(run, node)).thenReturn(List.of());
        Mockito.when(nodeExecutionRepository.findByRunIdAndNodeKindAndStatusAndStepSummaryJsonIsNotNullOrderByStartedAtAsc(
                runId, "ai", NodeExecutionStatus.SUCCEEDED)).thenReturn(List.of());
        Mockito.when(settingsService.getRuntimeCodingAgent()).thenReturn("codex");
        Mockito.when(runWorkspacePaths.resolveProjectRoot(run)).thenReturn(runRoot.resolve("project"));
        Mockito.when(runWorkspacePaths.resolveAgentWorkingDirectory(run)).thenReturn(runRoot);
        Mockito.when(runWorkspacePaths.resolveRunWorkspaceRoot(run)).thenReturn(runRoot);
        Mockito.when(runWorkspacePaths.resolveNodeExecutionRoot(run, execution)).thenReturn(runRoot.resolve("node"));
        Mockito.when(codingAgentPort.materializeWorkspace(Mockito.any())).thenReturn(context);
        Mockito.when(acpRuntimePort.executeNodeTurn(Mockito.any())).thenThrow(new AcpProcessLimitReachedException(
                "ACP process limit reached",
                java.util.Map.of("max_live_processes", 1)
        ));

        CapacityUnavailableException ex = Assertions.assertThrows(
                CapacityUnavailableException.class,
                () -> service.execute(Mockito.mock(RunStepService.class), run, node, execution)
        );

        Assertions.assertEquals("ACP_CAPACITY_UNAVAILABLE", ex.getErrorCode());
        Mockito.verify(tokenUsageCaptureService, Mockito.never()).captureAfterAiInvocation(
                Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any()
        );
    }

    @ParameterizedTest
    @CsvSource({
            "shared, RUN_MODEL_UNAVAILABLE, RUN_MODEL_UNAVAILABLE",
            "shared, ACP_COMPLETION_OBSERVATION_LOST, ACP_COMPLETION_OBSERVATION_LOST",
            "shared, ACP_COMPLETION_STOP_UNCONFIRMED, ACP_COMPLETION_STOP_UNCONFIRMED",
            "shared, ACP_TIMEOUT, AGENT_SESSION_RESUME_FAILED",
            "rework, ACP_TIMEOUT, AGENT_SESSION_RESUME_FAILED",
            "new, ACP_TIMEOUT, ACP_TIMEOUT"
    })
    void executeClassifiesAcpErrorsForOrdinaryTurns(String sessionSource, String errorCode, String expectedCode)
            throws CodingAgentException {
        UUID runId = UUID.randomUUID();
        UUID executionId = UUID.randomUUID();
        RunEntity run = RunEntity.builder()
                .id(runId)
                .flowSnapshotJson("{\"coding_agent\":\"codex\",\"nodes\":[{\"id\":\"draft\",\"node_kind\":\"ai\"}]}")
                .modelResolutionJson("{\"version\":1,\"selected_model\":\"model-a\"}")
                .aiSessionMode("shared".equals(sessionSource)
                        ? AiSessionMode.SHARED_RUN_SESSION : AiSessionMode.ISOLATED_ATTEMPT_SESSIONS)
                .runSessionId("shared".equals(sessionSource) ? "run-session-1" : null)
                .checkpointMode("rework".equals(sessionSource) ? "PER_ATTEMPT" : null)
                .status(RunStatus.RUNNING)
                .build();
        NodeModel node = NodeModel.builder()
                .id("draft")
                .nodeKind("ai")
                .model("model-a")
                .handlers(Map.of())
                .build();
        NodeExecutionEntity execution = NodeExecutionEntity.builder()
                .id(executionId)
                .runId(runId)
                .nodeId("draft")
                .nodeKind("ai")
                .attemptNo(2)
                .status(NodeExecutionStatus.RUNNING)
                .startedAt(Instant.now())
                .build();
        if ("rework".equals(sessionSource)) {
            UUID previousExecutionId = UUID.randomUUID();
            ReworkAuditSourceResolver sources = Mockito.mock(ReworkAuditSourceResolver.class);
            service.setReworkSources(sources);
            Mockito.when(sources.forAttempt(runId, node.getId(), executionId)).thenReturn(Optional.of(
                    new ReworkAuditSourceResolver.Source(previousExecutionId, true, "resume_previous_session")));
            Mockito.when(nodeExecutionRepository.findById(previousExecutionId)).thenReturn(Optional.of(
                    NodeExecutionEntity.builder().id(previousExecutionId).runId(runId).nodeId(node.getId())
                            .status(NodeExecutionStatus.SUCCEEDED).agentSessionId("previous-session").build()));
        }
        Path runRoot = Path.of("/tmp/run-root");
        AgentInvocationContext context = new AgentInvocationContext(
                runRoot,
                runRoot.resolve("prompt.md"),
                runRoot.resolve("skills"),
                runRoot.resolve("stdout.log"),
                runRoot.resolve("stderr.log"),
                new AgentPromptBuilder.AgentPromptPackage(new AgentPromptBuilder.AgentInput(
                        true,
                        "task",
                        List.of(),
                        List.of(),
                        List.of(),
                        false,
                        false,
                        List.of(),
                        List.of(),
                        List.of(),
                        "draft",
                        2
                ), "prompt", "checksum")
        );

        Mockito.when(instructionTemplateRenderer.hasTemplateSyntax(Mockito.any())).thenReturn(false);
        Mockito.when(nodeExecutionSupportService.resolveAttemptArtifactPolicy(run, node, execution))
                .thenReturn(Mockito.mock(AttemptArtifactPolicy.class));
        Mockito.when(nodeExecutionSupportService.resolveExecutionContext(run, node)).thenReturn(List.of());
        Mockito.when(nodeExecutionRepository.findByRunIdAndNodeKindAndStatusAndStepSummaryJsonIsNotNullOrderByStartedAtAsc(
                runId, "ai", NodeExecutionStatus.SUCCEEDED)).thenReturn(List.of());
        Mockito.when(settingsService.getRuntimeCodingAgent()).thenReturn("codex");
        Mockito.when(runWorkspacePaths.resolveProjectRoot(run)).thenReturn(runRoot.resolve("project"));
        Mockito.when(runWorkspacePaths.resolveAgentWorkingDirectory(run)).thenReturn(runRoot);
        Mockito.when(runWorkspacePaths.resolveRunWorkspaceRoot(run)).thenReturn(runRoot);
        Mockito.when(runWorkspacePaths.resolveNodeExecutionRoot(run, execution)).thenReturn(runRoot.resolve("node"));
        Mockito.when(codingAgentPort.materializeWorkspace(Mockito.any())).thenReturn(context);
        Mockito.when(acpRuntimePort.executeNodeTurn(Mockito.any())).thenThrow(new AcpRuntimeException(
                errorCode,
                "Cannot continue the AI attempt"
        ));

        RunStepService.NodeFailureException exception = Assertions.assertThrows(
                RunStepService.NodeFailureException.class,
                () -> service.execute(Mockito.mock(RunStepService.class), run, node, execution)
        );

        Assertions.assertEquals(expectedCode, exception.getErrorCode());
        if ("RUN_MODEL_UNAVAILABLE".equals(errorCode)) Mockito.verify(runModelResolutionService).invalidateModels("codex");
        var turn = ArgumentCaptor.forClass(AcpRuntimePort.NodeTurnRequest.class);
        Mockito.verify(acpRuntimePort).executeNodeTurn(turn.capture());
        Assertions.assertEquals("new".equals(sessionSource) ? AcpSessionOperation.NEW_SESSION : AcpSessionOperation.LOAD_SESSION,
                turn.getValue().sessionOperation());
        Assertions.assertEquals(switch (sessionSource) {
            case "shared" -> "run-session-1";
            case "rework" -> "previous-session";
            default -> null;
        }, turn.getValue().sessionId());
        verifySessionLoadAudit(runId, executionId, expectedCode);
    }

    @ParameterizedTest
    @CsvSource({
            "ACP_TIMEOUT, ACP_TIMEOUT",
            "ACP_REQUEST_FAILED, AGENT_SESSION_RESUME_FAILED"
    })
    void continueClarificationPreservesOnlyTimeoutFromLoadSession(String errorCode, String expectedCode) {
        var run = RunEntity.builder().id(UUID.randomUUID()).status(RunStatus.RUNNING)
                .flowSnapshotJson("{\"coding_agent\":\"codex\"}").build();
        var node = NodeModel.builder().id("draft").nodeKind("ai")
                .clarification(new AiClarificationConfig(true, null)).build();
        var attempt = NodeExecutionEntity.builder().id(UUID.randomUUID()).runId(run.getId()).nodeId(node.getId())
                .status(NodeExecutionStatus.RUNNING).agentSessionId("attempt-session")
                .clarificationStateJson("""
                        {"mutations":{},"globProduced":{},"explicitProduced":{},"activeNanos":0}
                        """).build();
        var root = Path.of("/tmp/run-root");
        Mockito.when(settingsService.getRuntimeCodingAgent()).thenReturn("codex");
        Mockito.when(settingsService.getAiTimeoutSeconds()).thenReturn(60);
        Mockito.when(runWorkspacePaths.resolveRunWorkspaceRoot(run)).thenReturn(root);
        Mockito.when(runWorkspacePaths.resolveProjectRoot(run)).thenReturn(root.resolve("project"));
        Mockito.when(runWorkspacePaths.resolveAgentWorkingDirectory(run)).thenReturn(root);
        Mockito.when(runWorkspacePaths.nodeExecutionRoot(run, attempt)).thenReturn(root.resolve("attempt"));
        Mockito.when(acpRuntimePort.executeNodeTurn(Mockito.any())).thenThrow(new AcpRuntimeException(errorCode, "test"));

        var failure = Assertions.assertThrows(RunStepService.NodeFailureException.class,
                () -> service.continueClarification(Mockito.mock(RunStepService.class), run, node, attempt, 1, "Keep"));

        Assertions.assertEquals(expectedCode, failure.getErrorCode());
        Mockito.verify(acpRuntimePort).executeNodeTurn(Mockito.argThat(turn ->
                turn.sessionOperation() == AcpSessionOperation.LOAD_SESSION && "Keep".equals(turn.clarificationTurn().reply())));
        verifySessionLoadAudit(run.getId(), attempt.getId(), expectedCode);
    }

    private void verifySessionLoadAudit(UUID runId, UUID executionId, String errorCode) {
        Mockito.verify(auditTxService, "AGENT_SESSION_RESUME_FAILED".equals(errorCode) ? Mockito.times(1) : Mockito.never())
                .appendAudit(Mockito.eq(runId), Mockito.eq(executionId), Mockito.isNull(), Mockito.eq("agent_session_load_failed"),
                        Mockito.eq(ActorType.SYSTEM), Mockito.eq("runtime"), Mockito.any());
    }
}
