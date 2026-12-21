package ru.hgd.sdlc.application.execution.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import ru.hgd.sdlc.application.execution.RunWork;
import ru.hgd.sdlc.application.execution.acp.AcpPreparedTurn;
import ru.hgd.sdlc.application.execution.support.CheckpointService;
import ru.hgd.sdlc.application.execution.support.PreparedCheckpoint;
import org.mockito.Mockito;
import ru.hgd.sdlc.application.catalog.workflow.result.HandlerConfig;
import ru.hgd.sdlc.application.catalog.workflow.result.NodeModel;
import ru.hgd.sdlc.application.execution.exception.NodeFailureException;
import ru.hgd.sdlc.application.execution.AgentInvocationContext;
import ru.hgd.sdlc.application.execution.AgentPromptBuilder;
import ru.hgd.sdlc.application.execution.AuditTxService;
import ru.hgd.sdlc.application.execution.ExecutionTraceBuilder;
import ru.hgd.sdlc.application.execution.NodeExecutionTxService;
import ru.hgd.sdlc.application.execution.TokenUsageCaptureService;
import ru.hgd.sdlc.application.execution.acp.AcpSessionOperation;
import ru.hgd.sdlc.application.execution.acp.AcpTurnResult;
import ru.hgd.sdlc.application.execution.config.AiRetryContinuationProperties;
import ru.hgd.sdlc.application.execution.exception.AcpRuntimeException;
import ru.hgd.sdlc.application.execution.mcp.McpWorkspaceMaterializer;
import ru.hgd.sdlc.application.execution.mcp.RenderedMcpConfig;
import ru.hgd.sdlc.application.execution.port.out.AcpProcessLifecyclePort;
import ru.hgd.sdlc.application.execution.port.out.AcpRuntimePort;
import ru.hgd.sdlc.application.execution.port.out.CodingAgentPort;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.application.execution.result.StepResult;
import ru.hgd.sdlc.application.execution.support.AiClarificationPaths;
import ru.hgd.sdlc.application.execution.support.AttemptArtifactPolicy;
import ru.hgd.sdlc.application.execution.support.JsonPayloads;
import ru.hgd.sdlc.application.execution.support.ReworkAuditSourceResolver;
import ru.hgd.sdlc.application.execution.support.RunWorkspaceBootstrap;
import ru.hgd.sdlc.application.execution.support.RunWorkspacePaths;
import ru.hgd.sdlc.application.execution.port.out.AiNodeExecutionSettings;
import ru.hgd.sdlc.domain.execution.AiSessionMode;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.NodeExecutionStatus;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;

import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

class AiRetryContinuationTest {

    private static final String SESSION_ID = "attempt-session-1";
    private static final String SUMMARY_ON_SUCCESS = "{\"step_id\":\"draft\",\"attempt\":1,\"status\":\"done\",\"actions\":[\"done\"]}";
    private static final String SUMMARY_ON_BLOCKED = "{\"step_id\":\"draft\",\"attempt\":1,\"status\":\"done\",\"route\":\"on_blocked\",\"actions\":[\"done\"]}";

    private NodeExecutionSupportService nodeExecutionSupportService;
    private NodeExecutionTxService nodeExecutionTxService;
    private AuditTxService auditTxService;
    private AcpRuntimePort acpRuntimePort;
    private AiNodeExecutionSettings settingsService;
    private RunWorkspacePaths runWorkspacePaths;
    private ExecutionNodeExecutionRepository nodeExecutionRepository;
    private CodingAgentPort codingAgentPort;
    private AiRetryContinuationProperties continuationProperties;
    private OwnedStepTransitions transitions;
    private RunWork queued;
    private RunWork active;
    private final List<AcpPreparedTurn.Followup> corrections = new ArrayList<>();
    private Supplier<AcpTurnResult> initialResult;
    private Supplier<AcpTurnResult> correctionResult;
    private AiNodeExecutionService service;
    private AiClarificationPaths clarificationPaths;

    private RunEntity run;
    private NodeModel node;
    private NodeExecutionEntity execution;

    @BeforeEach
    void setUp() throws Exception {
        InstructionTemplateRenderer instructionTemplateRenderer = Mockito.mock(InstructionTemplateRenderer.class);
        nodeExecutionSupportService = Mockito.mock(NodeExecutionSupportService.class);
        nodeExecutionTxService = Mockito.mock(NodeExecutionTxService.class);
        auditTxService = Mockito.mock(AuditTxService.class);
        acpRuntimePort = Mockito.mock(AcpRuntimePort.class);
        settingsService = Mockito.mock(AiNodeExecutionSettings.class);
        RunModelResolutionService runModelResolutionService = Mockito.mock(RunModelResolutionService.class);
        runWorkspacePaths = Mockito.mock(RunWorkspacePaths.class);
        nodeExecutionRepository = Mockito.mock(ExecutionNodeExecutionRepository.class);
        TokenUsageCaptureService tokenUsageCaptureService = Mockito.mock(TokenUsageCaptureService.class);
        RunWorkspaceBootstrap runWorkspaceBootstrap = Mockito.mock(RunWorkspaceBootstrap.class);
        McpWorkspaceMaterializer mcpWorkspaceMaterializer = Mockito.mock(McpWorkspaceMaterializer.class);
        codingAgentPort = Mockito.mock(CodingAgentPort.class);
        continuationProperties = new AiRetryContinuationProperties();
        transitions = Mockito.mock(OwnedStepTransitions.class);
        var checkpoints = Mockito.mock(CheckpointService.class);
        var starter = new OwnedAcpAttemptStart(acpRuntimePort, nodeExecutionTxService,
                Mockito.mock(OwnedRunWorkspacePreparation.class), checkpoints);

        Mockito.when(codingAgentPort.codingAgent()).thenReturn("codex");
        Mockito.when(mcpWorkspaceMaterializer.materialize(Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any()))
                .thenReturn(new RenderedMcpConfig(Map.of(), List.of(), Map.of()));

        service = new AiNodeExecutionService(
                instructionTemplateRenderer,
                Mockito.mock(StepContextResolver.class),
                nodeExecutionSupportService,
                nodeExecutionTxService,
                auditTxService,
                new ExecutionTraceBuilder(),
                settingsService,
                runModelResolutionService,
                runWorkspacePaths,
                nodeExecutionRepository,
                new JsonPayloads(new ObjectMapper()),
                new ObjectMapper(),
                tokenUsageCaptureService,
                runWorkspaceBootstrap,
                mcpWorkspaceMaterializer,
                List.of(codingAgentPort),
                transitions,
                Mockito.mock(AcpProcessLifecyclePort.class),
                starter,
                Mockito.mock(OwnedAcpClarification.class)
        );
        clarificationPaths = Mockito.mock(AiClarificationPaths.class);
        service.setClarificationSupport(clarificationPaths, null);
        service.setReworkSources(Mockito.mock(ReworkAuditSourceResolver.class));
        service.setRetryContinuationProperties(continuationProperties);

        UUID runId = UUID.randomUUID();
        run = RunEntity.builder()
                .id(runId)
                .flowSnapshotJson("{\"coding_agent\":\"codex\",\"nodes\":[{\"id\":\"draft\",\"node_kind\":\"ai\"}]}")
                .aiSessionMode(AiSessionMode.ISOLATED_ATTEMPT_SESSIONS)
                .status(RunStatus.RUNNING)
                .build();
        HandlerConfig onSuccess = new HandlerConfig();
        onSuccess.setTransition("review");
        node = NodeModel.builder()
                .id("draft")
                .nodeKind("ai")
                .model("model-a")
                .routingType("static")
                .handlers(Map.of("on_success", onSuccess))
                .build();
        execution = NodeExecutionEntity.builder()
                .id(UUID.randomUUID())
                .runId(runId)
                .nodeId("draft")
                .nodeKind("ai")
                .attemptNo(1)
                .status(NodeExecutionStatus.RUNNING)
                .agentSessionId(SESSION_ID)
                .startedAt(Instant.now())
                .build();

        Mockito.when(instructionTemplateRenderer.hasTemplateSyntax(Mockito.any())).thenReturn(false);
        Mockito.when(nodeExecutionSupportService.resolveAttemptArtifactPolicy(run, node, execution))
                .thenReturn(Mockito.mock(AttemptArtifactPolicy.class));
        Mockito.when(nodeExecutionSupportService.resolveExecutionContext(run, node)).thenReturn(List.of());
        Mockito.when(nodeExecutionRepository.findByRunIdAndNodeKindAndStatusAndStepSummaryJsonIsNotNullOrderByStartedAtAsc(
                runId, "ai", NodeExecutionStatus.SUCCEEDED)).thenReturn(List.of());
        Mockito.when(settingsService.getRuntimeCodingAgent()).thenReturn("codex");
        Mockito.when(settingsService.getAiTimeoutSeconds()).thenReturn(900);
        Path workingRoot = Path.of("/tmp/run-root");
        Mockito.when(runWorkspacePaths.resolveProjectRoot(run)).thenReturn(workingRoot.resolve("project"));
        Mockito.when(runWorkspacePaths.resolveAgentWorkingDirectory(run)).thenReturn(workingRoot);
        Mockito.when(runWorkspacePaths.resolveRunWorkspaceRoot(run)).thenReturn(workingRoot);
        Mockito.when(runWorkspacePaths.resolveNodeExecutionRoot(run, execution)).thenReturn(workingRoot.resolve("node"));
        Mockito.when(codingAgentPort.materializeWorkspace(Mockito.any())).thenReturn(new AgentInvocationContext(
                workingRoot,
                workingRoot.resolve("prompt.md"),
                workingRoot.resolve("skills"),
                workingRoot.resolve("stdout.log"),
                workingRoot.resolve("stderr.log"),
                new AgentPromptBuilder.AgentPromptPackage(new AgentPromptBuilder.AgentInput(
                        true, "task", List.of(), List.of(), List.of(), false, false,
                        List.of(), List.of(), List.of(), "draft", 1), "prompt", "checksum")));
        UUID incarnation = UUID.randomUUID();
        queued = new RunWork(runId, "worker-1", incarnation, 1, node.getId(), null);
        active = new RunWork(runId, "worker-1", incarnation, 2, node.getId(), execution.getId());
        Mockito.when(checkpoints.preparePreAttemptCheckpoint(run, execution)).thenReturn(new PreparedCheckpoint("test-sha", "refs/checkpoint/test", Instant.now(), "checkpoint_created", List.of()));
        Mockito.when(nodeExecutionTxService.recordStart(Mockito.eq(queued), Mockito.any(), Mockito.any())).thenReturn(true);
        Mockito.when(nodeExecutionTxService.findCommittedStart(Mockito.eq(queued), Mockito.any(), Mockito.any()))
                .thenReturn(Optional.of(active));
        Mockito.when(nodeExecutionRepository.findByIdAndRunId(execution.getId(), runId)).thenReturn(Optional.of(execution));
        Mockito.when(transitions.isCurrentOwnedRun(active)).thenReturn(true);
        Mockito.when(transitions.completeOwnedNode(Mockito.eq(active), Mockito.anyString(), Mockito.anyString())).thenReturn(StepResult.ROUTED);
        Mockito.when(transitions.finishOwnedFailure(Mockito.eq(active), Mockito.any())).thenReturn(StepResult.NO_CONFIRMED_ADVANCE);
        Mockito.when(transitions.completeOwnedRevisit(Mockito.eq(active), Mockito.eq(run), Mockito.any(), Mockito.any()))
                .thenReturn(StepResult.NO_CONFIRMED_ADVANCE);
        Mockito.when(nodeExecutionTxService.recordOwnedTurnFinished(Mockito.eq(active), Mockito.any(), Mockito.anyLong(),
                Mockito.anyString(), Mockito.any())).thenReturn(true);
        initialResult = () -> new AcpTurnResult(SESSION_ID, null, "end_turn", "done");
        correctionResult = initialResult;
        Mockito.when(acpRuntimePort.prepareNodeTurn(Mockito.any())).thenAnswer(call -> prepared(initialResult));
        Mockito.when(acpRuntimePort.prompt(Mockito.any())).thenAnswer(call -> call.<AcpPreparedTurn>getArgument(0).prompt());
        Mockito.when(nodeExecutionSupportService.extractStepSummaryFromStdout("done")).thenReturn(SUMMARY_ON_SUCCESS);
        Mockito.when(nodeExecutionSupportService.extractStepSummaryFromStdout(SUMMARY_ON_BLOCKED)).thenReturn(SUMMARY_ON_BLOCKED);

        Mockito.when(nodeExecutionSupportService.resolveStepSummaryPath(run, execution))
                .thenReturn(workingRoot.resolve("step-summary.json"));
    }

    @Test
    void missingOutputsAreFixedInTheSameSessionWithoutRerunningTheNode() throws Exception {
        failValidationTimes(1,
                missing("task-key.md", "run", "Required produced artifact missing: task-key.md"),
                missing("main/_bmad-output/prd.md", "project", "Required produced artifact missing: main/_bmad-output/prd.md"));

        Assertions.assertEquals(StepResult.ROUTED, executeOwned());

        var initial = capturedTurns(2);
        Assertions.assertEquals(AcpSessionOperation.NEW_SESSION, initial.sessionOperation());
        Assertions.assertNull(initial.sessionId());
        var correction = corrections.getFirst();
        Assertions.assertEquals(2, correction.turnNo());
        String reply = correction.reply();
        Assertions.assertTrue(reply.contains("task-key.md"), reply);
        Assertions.assertTrue(reply.contains("main/_bmad-output/prd.md"), reply);
        Assertions.assertTrue(reply.contains("scope: run") && reply.contains("scope: project"), reply);
        Assertions.assertTrue(reply.contains("the required outputs listed below are missing"), reply);
        Assertions.assertTrue(reply.contains("Keep every file you have already created"), reply);
        Assertions.assertTrue(correction.deadlineNanos() > System.nanoTime());

        Mockito.verify(transitions).completeOwnedNode(active, "on_success", SUMMARY_ON_SUCCESS);
        Mockito.verify(transitions, Mockito.never()).completeOwnedRevisit(Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any());
        Mockito.verify(codingAgentPort).materializeWorkspace(Mockito.any());
        assertAudited("ai_retry_continuation_requested");
        assertAudited("ai_retry_continuation_succeeded");
    }

    @Test
    void rejectedRouteAfterCorrectionDoesNotAuditSuccessOrPromptAgain() throws Exception {
        failValidationTimes(1, missing("task-key.md", "run", "Required produced artifact missing: task-key.md"));
        Mockito.when(transitions.completeOwnedNode(active, "on_success", SUMMARY_ON_SUCCESS)).thenReturn(StepResult.NO_CONFIRMED_ADVANCE);

        Assertions.assertEquals(StepResult.NO_CONFIRMED_ADVANCE, executeOwned());

        capturedTurns(2);
        Mockito.verify(transitions).completeOwnedNode(active, "on_success", SUMMARY_ON_SUCCESS);
        Mockito.verify(transitions, Mockito.never()).finishOwnedFailure(Mockito.any(), Mockito.any());
        assertAudited("ai_retry_continuation_requested");
        assertAudited("ai_retry_continuation_succeeded", 0);
        assertAudited("ai_retry_continuation_failed", 0);
    }

    @Test
    void rejectedTurnFinishedOnCorrectionStopsBeforeCompletion() throws Exception {
        failValidationTimes(1, missing("task-key.md", "run", "Required produced artifact missing: task-key.md"));
        Mockito.when(nodeExecutionTxService.recordOwnedTurnFinished(Mockito.eq(active), Mockito.any(), Mockito.anyLong(),
                Mockito.anyString(), Mockito.any())).thenReturn(true, false);

        Assertions.assertEquals(StepResult.NO_CONFIRMED_ADVANCE, executeOwned());

        capturedTurns(2);
        Mockito.verify(nodeExecutionSupportService).validateNodeOutputsCollectingFailures(
                Mockito.eq(run), Mockito.eq(node), Mockito.eq(execution),
                Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any());
        Mockito.verify(transitions, Mockito.never()).completeOwnedNode(Mockito.any(), Mockito.any(), Mockito.any());
        Mockito.verify(transitions, Mockito.never()).finishOwnedFailure(Mockito.any(), Mockito.any());
        assertAudited("ai_retry_continuation_requested");
        assertAudited("ai_retry_continuation_succeeded", 0);
        assertAudited("ai_retry_continuation_failed", 0);
    }

    @Test
    void lostFenceDuringCorrectionPreparationPreventsFollowupPrompt() throws Exception {
        failValidationTimes(1, missing("task-key.md", "run", "Required produced artifact missing: task-key.md"));
        AtomicInteger preparations = new AtomicInteger();
        Mockito.doAnswer(invocation -> {
            if (preparations.incrementAndGet() == 2) {
                Mockito.when(transitions.isCurrentOwnedRun(active)).thenReturn(false);
            }
            return null;
        }).when(clarificationPaths).prepareTurn(run, execution);

        Assertions.assertEquals(StepResult.NO_CONFIRMED_ADVANCE, executeOwned());

        Assertions.assertEquals(2, preparations.get());
        Assertions.assertEquals(1, corrections.size());
        Mockito.verify(acpRuntimePort).prepareNodeTurn(Mockito.any());
        Mockito.verify(acpRuntimePort).prompt(Mockito.any());
        Mockito.verify(nodeExecutionTxService).recordOwnedTurnFinished(Mockito.eq(active), Mockito.any(), Mockito.anyLong(),
                Mockito.anyString(), Mockito.any());
        Mockito.verify(transitions, Mockito.never()).completeOwnedNode(Mockito.any(), Mockito.any(), Mockito.any());
        Mockito.verify(transitions, Mockito.never()).finishOwnedFailure(Mockito.any(), Mockito.any());
        assertAudited("ai_retry_continuation_requested");
        assertAudited("ai_retry_continuation_succeeded", 0);
        assertAudited("ai_retry_continuation_failed", 0);
    }

    @Test
    void revisitPreparationFailureUsesTheActiveAttemptFailurePath() throws Exception {
        node.getHandler("on_success").setKeepChanges(false);
        var checkpointFailure = new NodeFailureException("CHECKPOINT_INVALID", "Could not read the Git checkpoint", false);
        Mockito.when(transitions.completeOwnedRevisit(Mockito.eq(active), Mockito.eq(run), Mockito.any(),
                Mockito.eq(SUMMARY_ON_SUCCESS))).thenThrow(checkpointFailure);

        Assertions.assertSame(checkpointFailure, executeExpectingFailure());

        capturedTurns(1);
        Mockito.verify(transitions).completeOwnedRevisit(Mockito.eq(active), Mockito.eq(run), Mockito.any(),
                Mockito.eq(SUMMARY_ON_SUCCESS));
        assertAudited("ai_retry_continuation_requested", 0);
        assertAudited("ai_retry_continuation_succeeded", 0);
    }

    @Test
    void continuationIsLimitedToMaxAttemptsAndKeepsTheOriginalFailure() throws Exception {
        continuationProperties.setMaxAttempts(2);
        failValidationTimes(Integer.MAX_VALUE,
                missing("task-key.md", "run", "Required produced artifact missing: task-key.md"));

        NodeFailureException failure = executeExpectingFailure();

        Assertions.assertEquals("NODE_VALIDATION_FAILED", failure.getErrorCode());
        Assertions.assertEquals("Required produced artifact missing: task-key.md", failure.getMessage());
        capturedTurns(3);
        Mockito.verify(transitions, Mockito.never()).completeOwnedNode(Mockito.any(), Mockito.any(), Mockito.any());
        assertAudited("ai_retry_continuation_requested", 2);
    }

    @Test
    void zeroMaxAttemptsDisablesContinuation() throws Exception {
        continuationProperties.setMaxAttempts(0);
        failValidationTimes(Integer.MAX_VALUE,
                missing("task-key.md", "run", "Required produced artifact missing: task-key.md"));

        NodeFailureException failure = executeExpectingFailure();

        Assertions.assertEquals("NODE_VALIDATION_FAILED", failure.getErrorCode());
        capturedTurns(1);
    }

    @Test
    void failedContinuationTurnSurfacesTheOriginalFailure() throws Exception {
        correctionResult = () -> { throw new AcpRuntimeException("ACP_REQUEST_FAILED", "502 Decode server error"); };
        failValidationTimes(Integer.MAX_VALUE,
                missing("task-key.md", "run", "Required produced artifact missing: task-key.md"));

        NodeFailureException failure = executeExpectingFailure();

        Assertions.assertEquals("NODE_VALIDATION_FAILED", failure.getErrorCode());
        Assertions.assertEquals("Required produced artifact missing: task-key.md", failure.getMessage());
        capturedTurns(2);
        assertAudited("ai_retry_continuation_failed");
    }

    @Test
    void malformedSummaryFileIsFixedByContinuationInTheSameSession() throws Exception {
        AtomicInteger reads = new AtomicInteger();
        Mockito.when(clarificationPaths.readSummaryIfPresent(run, execution)).thenAnswer(invocation -> {
            if (reads.incrementAndGet() == 1) {
                throw new ru.hgd.sdlc.domain.shared.ValidationException("step-summary.json is not a JSON object");
            }
            return null;
        });

        Assertions.assertEquals(StepResult.ROUTED, executeOwned());

        capturedTurns(2);
        var continuation = corrections.getFirst();
        Assertions.assertTrue(continuation.reply().contains("not a JSON object"), continuation.reply());
        Assertions.assertTrue(continuation.reply().contains("step-summary.json"), continuation.reply());
        assertAudited("ai_retry_continuation_requested");
        assertAudited("ai_retry_continuation_succeeded");
    }

    @Test
    void needsInputOnContinuationSurfacesTheOriginalFailure() throws Exception {
        failValidationTimes(1,
                missing("task-key.md", "run", "Required produced artifact missing: task-key.md"));
        String needsInput = "{\"step_id\":\"draft\",\"attempt\":1,\"status\":\"needs_input\",\"clarification\":{\"form\":{}}}";
        Mockito.when(nodeExecutionSupportService.extractStepSummaryFromStdout(needsInput)).thenReturn(needsInput);
        correctionResult = () -> new AcpTurnResult(SESSION_ID, null, "end_turn", needsInput);

        NodeFailureException failure = executeExpectingFailure();

        // исходная ошибка попытки сохраняется: по ней работают retry_policy и повтор ноды
        Assertions.assertEquals("NODE_VALIDATION_FAILED", failure.getErrorCode());
        capturedTurns(2);
        assertAudited("ai_retry_continuation_failed");
    }

    @Test
    void capacityFailureDuringCorrectionPreservesTheCommittedAttemptFailure() throws Exception {
        failValidationTimes(1,
                missing("task-key.md", "run", "Required produced artifact missing: task-key.md"));
        correctionResult = () -> { throw new ru.hgd.sdlc.application.execution.exception.AcpProcessLimitReachedException(
                "process limit reached", Map.of()); };

        var failure = executeExpectingFailure();
        Assertions.assertEquals("NODE_VALIDATION_FAILED", failure.getErrorCode());
        Assertions.assertEquals("Required produced artifact missing: task-key.md", failure.getMessage());
        capturedTurns(2);
        assertAudited("ai_retry_continuation_failed");
    }

    @Test
    void missingMutationIsFixedInTheSameSession() throws Exception {
        failValidationTimes(1,
                missingMutation("src/module.ts", "project", "Required expected_mutation not detected: src/module.ts"));

        Assertions.assertEquals(StepResult.ROUTED, executeOwned());

        capturedTurns(2);
        var continuation = corrections.getFirst();
        String reply = continuation.reply();
        Assertions.assertTrue(reply.contains("declared changes listed below were not detected"), reply);
        Assertions.assertTrue(reply.contains("Declared changes not detected (expected_mutation)"), reply);
        Assertions.assertTrue(reply.contains("src/module.ts"), reply);
        assertAudited("ai_retry_continuation_requested");
        assertAudited("ai_retry_continuation_succeeded");
    }

    @Test
    void validationFailureWithoutMissingProducedOutputsIsNotContinued() throws Exception {
        failValidationTimes(Integer.MAX_VALUE);

        NodeFailureException failure = executeExpectingFailure();

        Assertions.assertEquals("NODE_VALIDATION_FAILED", failure.getErrorCode());
        Assertions.assertEquals("Required expected_mutation not detected: src/", failure.getMessage());
        capturedTurns(1);
    }

    @Test
    void missingOutputsReplyListsEveryMissingOutput() {
        String reply = AiRetryContinuationPrompts.unsatisfiedRequirements("draft", List.of(
                Map.of("path", "task-key.md", "scope", "run", "expected", "/ws/task-key.md",
                        "message", "Required produced artifact missing: task-key.md"),
                Map.of("path", "docs/*.md", "scope", "project", "expected", "docs/*.md",
                        "message", "Required produced artifact has no new or changed matches (glob): docs/*.md")));

        Assertions.assertTrue(reply.startsWith("HGSDLC check failed for step \"draft\""), reply);
        Assertions.assertTrue(reply.contains("1. task-key.md (scope: run)"), reply);
        Assertions.assertTrue(reply.contains("expected at: /ws/task-key.md"), reply);
        Assertions.assertTrue(reply.contains("2. docs/*.md (scope: project)"), reply);
        Assertions.assertTrue(reply.contains("check: Required produced artifact has no new or changed matches (glob): docs/*.md"), reply);
    }

    @Test
    void invalidStepSummaryIsFixedInTheSameSession() throws Exception {
        AtomicInteger summaries = new AtomicInteger();
        Mockito.doAnswer(invocation -> {
            if (summaries.incrementAndGet() == 1) {
                throw new NodeFailureException("NODE_SUMMARY_VALIDATION_FAILED",
                        "Step summary validation failed for node draft: $.actions: is missing but it is required", true);
            }
            return null;
        }).when(nodeExecutionSupportService).validateStepSummaryOrThrow(Mockito.any(), Mockito.any(), Mockito.any(), Mockito.anyInt());

        Assertions.assertEquals(StepResult.ROUTED, executeOwned());

        capturedTurns(2);
        var continuation = corrections.getFirst();
        String reply = continuation.reply();
        Assertions.assertTrue(reply.contains("$.actions: is missing but it is required"), reply);
        Assertions.assertTrue(reply.contains("/tmp/run-root/step-summary.json"), reply);
        Assertions.assertTrue(reply.contains("Do not redo the task"), reply);
        Mockito.verify(transitions).completeOwnedNode(active, "on_success", SUMMARY_ON_SUCCESS);
        assertAudited("ai_retry_continuation_requested");
        assertAudited("ai_retry_continuation_succeeded");
    }

    @Test
    void missingDynamicRouteIsFixedInTheSameSessionWithAvailableRoutes() throws Exception {
        node.setRoutingType("dynamic");
        HandlerConfig onBlocked = new HandlerConfig();
        onBlocked.setTransition("review");
        Map<String, HandlerConfig> handlers = new java.util.LinkedHashMap<>(node.getHandlers());
        handlers.put("on_blocked", onBlocked);
        node.setHandlers(handlers);
        Mockito.when(nodeExecutionSupportService.extractStepSummaryRoute(SUMMARY_ON_SUCCESS)).thenReturn(null);
        Mockito.when(nodeExecutionSupportService.extractStepSummaryRoute(SUMMARY_ON_BLOCKED)).thenReturn("on_blocked");
        correctionResult = () -> new AcpTurnResult(SESSION_ID, null, "end_turn", SUMMARY_ON_BLOCKED);

        Assertions.assertEquals(StepResult.ROUTED, executeOwned());

        capturedTurns(2);
        String reply = corrections.getFirst().reply();
        Assertions.assertTrue(reply.contains("has no route"), reply);
        Assertions.assertTrue(reply.contains("on_success, on_blocked"), reply);
        Mockito.verify(transitions).completeOwnedNode(active, "on_blocked", SUMMARY_ON_BLOCKED);
    }

    @Test
    void undeclaredDynamicRouteIsAskedToBeFixedAndTheOriginalFailureIsKept() throws Exception {
        node.setRoutingType("dynamic");
        Mockito.when(nodeExecutionSupportService.extractStepSummaryRoute(Mockito.anyString())).thenReturn("user_defined_route");
        initialResult = () -> new AcpTurnResult(SESSION_ID, null, "end_turn", SUMMARY_ON_BLOCKED);
        correctionResult = initialResult;

        NodeFailureException failure = executeExpectingFailure();

        // the agent keeps answering with the same undeclared route: the attempt fails with the original code
        Assertions.assertEquals("TRANSITION_NOT_FOUND", failure.getErrorCode());
        Assertions.assertTrue(failure.getMessage().contains("user_defined_route"), failure.getMessage());
        capturedTurns(3);
        for (var turn : corrections) {
            Assertions.assertTrue(turn.reply().contains("\"user_defined_route\""));
            Assertions.assertTrue(turn.reply().contains("on_success"));
        }
    }

    @Test
    void timedOutCommittedPromptIsNotReplayedEvenWithAKnownSession() throws Exception {
        initialResult = () -> { throw new AcpRuntimeException("ACP_TIMEOUT", "ACP call timed out"); };
        var failure = executeExpectingFailure();
        Assertions.assertEquals("ACP_TIMEOUT", failure.getErrorCode());
        Assertions.assertEquals(AcpSessionOperation.NEW_SESSION, capturedTurns(1).sessionOperation());
        assertAudited("ai_retry_continuation_requested", 0);
    }

    @Test
    void unconfirmedCommittedPromptIsNotReplayedEvenWithAKnownSession() throws Exception {
        initialResult = () -> { throw new AcpRuntimeException("ACP_COMPLETION_OBSERVATION_LOST", "Cannot confirm AI attempt completion"); };
        var failure = executeExpectingFailure();
        Assertions.assertEquals("ACP_COMPLETION_OBSERVATION_LOST", failure.getErrorCode());
        capturedTurns(1);
        assertAudited("ai_retry_continuation_requested", 0);
    }

    @Test
    void validationFailureWithCodeNotConfiguredIsNotContinued() throws Exception {
        continuationProperties.setErrorCodes(List.of(AiRetryContinuationProperties.NODE_SUMMARY_VALIDATION_FAILED));
        failValidationTimes(Integer.MAX_VALUE, missing("task-key.md", "run", "Required produced artifact missing: task-key.md"));
        var failure = executeExpectingFailure();
        Assertions.assertEquals("NODE_VALIDATION_FAILED", failure.getErrorCode());
        capturedTurns(1);
    }

    @Test
    void timeoutBeforeSessionPreparationCannotCommitOrSendAnAttempt() throws Exception {
        Mockito.when(acpRuntimePort.prepareNodeTurn(Mockito.any()))
                .thenThrow(new AcpRuntimeException("ACP_TIMEOUT", "ACP call timed out"));
        var failure = Assertions.assertThrows(AcpRuntimeException.class, this::executeOwned);
        Assertions.assertEquals("ACP_TIMEOUT", failure.getErrorCode());
        Mockito.verify(acpRuntimePort, Mockito.never()).prompt(Mockito.any());
        Mockito.verify(nodeExecutionTxService, Mockito.never()).recordStart(Mockito.any(), Mockito.any(), Mockito.any());
        Mockito.verifyNoInteractions(transitions);
        assertAudited("ai_retry_continuation_requested", 0);
    }

    @Test
    void failedContinuationTurnSurfacesTheOriginalSummaryFailure() throws Exception {
        AtomicInteger summaries = new AtomicInteger();
        Mockito.doAnswer(invocation -> {
            if (summaries.incrementAndGet() == 1) {
                throw new NodeFailureException("NODE_SUMMARY_VALIDATION_FAILED", "$.actions: is missing", true);
            }
            return null;
        }).when(nodeExecutionSupportService).validateStepSummaryOrThrow(Mockito.any(), Mockito.any(), Mockito.any(), Mockito.anyInt());
        correctionResult = () -> { throw new AcpRuntimeException("ACP_REQUEST_FAILED", "502 Decode server error"); };

        NodeFailureException failure = executeExpectingFailure();

        Assertions.assertEquals("NODE_SUMMARY_VALIDATION_FAILED", failure.getErrorCode());
        capturedTurns(2);
        assertAudited("ai_retry_continuation_failed");
    }

    @Test
    void commaSeparatedErrorCodesBindFromAnEnvironmentStyleValue() {
        org.springframework.boot.context.properties.bind.Binder binder =
                new org.springframework.boot.context.properties.bind.Binder(
                        new org.springframework.boot.context.properties.source.MapConfigurationPropertySource(Map.of(
                                "runtime.ai-retry-continuation.error-codes", "node_validation_failed, acp_timeout ,,ACP_TIMEOUT",
                                "runtime.ai-retry-continuation.max-attempts", "0")));
        AiRetryContinuationProperties bound = binder.bind("runtime.ai-retry-continuation", AiRetryContinuationProperties.class).get();

        // the same placeholder value as ${HGSDLC_AI_RETRY_CONTINUATION_ERROR_CODES:...} in application.yml
        Assertions.assertEquals(List.of("node_validation_failed", "acp_timeout", "", "ACP_TIMEOUT"), bound.getErrorCodes());
        Assertions.assertEquals(0, bound.getMaxAttempts());
        Assertions.assertFalse(bound.continuesOn("ACP_TIMEOUT"));
        bound.setMaxAttempts(2);
        Assertions.assertTrue(bound.continuesOn("acp_timeout"));
        Assertions.assertFalse(bound.continuesOn("NODE_SUMMARY_VALIDATION_FAILED"));
        Assertions.assertEquals(5, new AiRetryContinuationProperties().enabledErrorCodes().size());
    }


    /** Первые {@code times} проверок выходов падают со списком {@code missing}, затем проходят. */
    // --- Журнал действий: вызов агента на владельском пути — один акт с началом и концом ---

    @Test
    void everyOwnedTurnIsAuditedAsAnInvocationOfItsOwn() throws Exception {
        failValidationTimes(1, missing("task-key.md", "run", "Required produced artifact missing: task-key.md"));

        Assertions.assertEquals(StepResult.ROUTED, executeOwned());

        List<Object> started = auditedPayloads("agent_invocation_started", 2);
        Map<?, ?> firstStart = (Map<?, ?>) started.get(0);
        Assertions.assertEquals(1, firstStart.get("turn_no"));
        Assertions.assertFalse(firstStart.containsKey("continuation_no"));
        Map<?, ?> continuation = (Map<?, ?>) started.get(1);
        Assertions.assertEquals(2, continuation.get("turn_no"));
        Assertions.assertEquals(1, continuation.get("continuation_no"));
        Assertions.assertEquals("draft", continuation.get("node_id"));
        Assertions.assertEquals("model-a", continuation.get("node_model"));
        Assertions.assertEquals("codex", continuation.get("coding_agent"));
        // успешный конец turn-а записывается той же транзакцией, что и результат turn-а
        auditedPayloads("agent_invocation_finished", 0);
        List<Object> finished = recordedFinishes(2);
        for (int turn = 0; turn < 2; turn++) {
            Map<?, ?> finish = (Map<?, ?>) finished.get(turn);
            Assertions.assertEquals(turn + 1, finish.get("turn_no"));
            Assertions.assertEquals("ok", finish.get("status"));
            Assertions.assertEquals("codex", finish.get("coding_agent"));
        }
        assertAudited("ai_retry_continuation_succeeded");
    }

    @Test
    void ownedTurnWithoutACommittedAttemptLeavesNoInvocationEvents() throws Exception {
        // фиксация попытки не удалась: стартёр записывает начало только после неё — нет начала, нет и конца
        Mockito.when(nodeExecutionTxService.recordStart(Mockito.eq(queued), Mockito.any(), Mockito.any())).thenReturn(false);

        Assertions.assertEquals(StepResult.NO_CONFIRMED_ADVANCE, executeOwned());

        assertAudited("agent_invocation_started", 0);
        assertAudited("agent_invocation_finished", 0);
    }

    @Test
    void ownedTurnLostAfterItsStartWasWrittenIsAuditedAsCancelled() throws Exception {
        // запуск или попытка перестали быть текущими, когда начало вызова уже записано
        Mockito.when(transitions.isCurrentOwnedRun(active)).thenReturn(false);

        Assertions.assertEquals(StepResult.NO_CONFIRMED_ADVANCE, executeOwned());

        assertAudited("agent_invocation_started", 1);
        assertCancelledFinishes(1);
    }

    @Test
    void ownedTurnWhoseSuccessfulEndWasNotRecordedIsAuditedAsCancelled() throws Exception {
        Mockito.when(nodeExecutionTxService.recordOwnedTurnFinished(Mockito.eq(active), Mockito.any(), Mockito.anyLong(),
                Mockito.anyString(), Mockito.any())).thenReturn(false);

        Assertions.assertEquals(StepResult.NO_CONFIRMED_ADVANCE, executeOwned());

        // запуск или попытка перестали быть текущими: успешного конца у вызова нет
        assertAudited("agent_invocation_started", 1);
        assertCancelledFinishes(1);
    }

    @Test
    void ownedFailedContinuationClosesItsTurnWithTheError() throws Exception {
        failValidationTimes(1, missing("task-key.md", "run", "Required produced artifact missing: task-key.md"));
        correctionResult = () -> {
            throw new AcpRuntimeException("ACP_TIMEOUT", "ACP call timed out");
        };

        Assertions.assertEquals(StepResult.NO_CONFIRMED_ADVANCE, executeOwned());

        assertAudited("agent_invocation_started", 2);
        // первый turn завершён успешно, продолжающий — с ошибкой агента
        recordedFinishes(1);
        Map<?, ?> failed = (Map<?, ?>) auditedPayloads("agent_invocation_finished", 1).get(0);
        Assertions.assertEquals(2, failed.get("turn_no"));
        Assertions.assertEquals("failed", failed.get("status"));
        Assertions.assertEquals("ACP_TIMEOUT", failed.get("error_code"));
        Assertions.assertEquals("ACP call timed out", failed.get("error_message"));
        assertAudited("ai_retry_continuation_failed");
        Mockito.verify(transitions).finishOwnedFailure(Mockito.eq(active), Mockito.argThat(failure ->
                "NODE_VALIDATION_FAILED".equals(failure.getErrorCode())));
    }

    @Test
    void ownedContinuationThatCouldNotBeSentClosesItsTurnAsFailed() throws Exception {
        failValidationTimes(1, missing("task-key.md", "run", "Required produced artifact missing: task-key.md"));
        // сессия не приняла повтор: подготовка продолжения окончилась без него
        Mockito.when(acpRuntimePort.prepareNodeTurn(Mockito.any())).thenAnswer(call -> new AcpPreparedTurn(SESSION_ID, null,
                initialResult, () -> {}, () -> {}, next -> null));

        Assertions.assertEquals(StepResult.NO_CONFIRMED_ADVANCE, executeOwned());

        assertAudited("agent_invocation_started", 2);
        recordedFinishes(1);
        Map<?, ?> failed = (Map<?, ?>) auditedPayloads("agent_invocation_finished", 1).get(0);
        Assertions.assertEquals(2, failed.get("turn_no"));
        Assertions.assertEquals("failed", failed.get("status"));
        Assertions.assertEquals("NullPointerException", failed.get("error_code"));
        assertAudited("ai_retry_continuation_failed");
    }

    /** Успешные концы turn-ов: полезные нагрузки, переданные записи результата той же транзакцией. */
    private List<Object> recordedFinishes(int expectedCount) {
        ArgumentCaptor<Object> captor = ArgumentCaptor.forClass(Object.class);
        Mockito.verify(nodeExecutionTxService, Mockito.times(expectedCount)).recordOwnedTurnFinished(
                Mockito.any(), Mockito.any(), Mockito.anyLong(), Mockito.any(), captor.capture());
        return captor.getAllValues();
    }

    private void assertCancelledFinishes(int expectedCount) {
        for (Object payload : auditedPayloads("agent_invocation_finished", expectedCount)) {
            Map<?, ?> finish = (Map<?, ?>) payload;
            Assertions.assertEquals("cancelled", finish.get("status"));
            Assertions.assertNull(finish.get("error_code"));
            Assertions.assertEquals("codex", finish.get("coding_agent"));
        }
    }

    private void failValidationTimes(int times, Map<String, Object>... missing) {
        AtomicInteger calls = new AtomicInteger();
        Mockito.doAnswer(invocation -> {
            if (calls.incrementAndGet() > times) {
                return null;
            }
            @SuppressWarnings("unchecked")
            List<Map<String, Object>> sink = invocation.getArgument(7);
            sink.addAll(List.of(missing));
            throw new NodeFailureException(
                    "NODE_VALIDATION_FAILED",
                    missing.length == 0
                            ? "Required expected_mutation not detected: src/"
                            : String.valueOf(missing[0].get("message")),
                    true);
        }).when(nodeExecutionSupportService).validateNodeOutputsCollectingFailures(
                Mockito.eq(run), Mockito.eq(node), Mockito.eq(execution),
                Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any());
    }

    private static Map<String, Object> missing(String path, String scope, String message) {
        return new HashMap<>(Map.of("path", path, "scope", scope, "message", message, "expected", "/ws/" + path));
    }

    private static Map<String, Object> missingMutation(String path, String scope, String message) {
        Map<String, Object> failure = new HashMap<>(missing(path, scope, message));
        failure.put("kind", "mutation");
        failure.put("expected", path);
        return failure;
    }

    private StepResult executeOwned() {
        return service.execute(new OwnedNodeStep(queued, run, node, execution));
    }

    private NodeFailureException executeExpectingFailure() {
        Assertions.assertEquals(StepResult.NO_CONFIRMED_ADVANCE, executeOwned());
        var captor = ArgumentCaptor.forClass(NodeFailureException.class);
        Mockito.verify(transitions).finishOwnedFailure(Mockito.eq(active), captor.capture());
        Mockito.verify(transitions, Mockito.never()).completeOwnedNode(Mockito.any(), Mockito.any(), Mockito.any());
        return captor.getValue();
    }

    private AcpPreparedTurn prepared(Supplier<AcpTurnResult> result) {
        return new AcpPreparedTurn(SESSION_ID, null, result, () -> {}, () -> {}, next -> {
            corrections.add(next);
            return prepared(correctionResult);
        });
    }

    private AcpRuntimePort.NodeTurnRequest capturedTurns(int expectedCount) {
        ArgumentCaptor<AcpRuntimePort.NodeTurnRequest> captor = ArgumentCaptor.forClass(AcpRuntimePort.NodeTurnRequest.class);
        Mockito.verify(acpRuntimePort).prepareNodeTurn(captor.capture());
        Mockito.verify(acpRuntimePort, Mockito.times(expectedCount)).prompt(Mockito.any());
        Mockito.verify(nodeExecutionTxService).recordStart(Mockito.eq(queued), Mockito.any(),
                // журнал действий: выбор сессии называет и агента, которому она выделена
                Mockito.eq(new NodeExecutionTxService.SessionRef(SESSION_ID, node.getModel(), null, null, "codex")));
        Assertions.assertEquals(expectedCount - 1, corrections.size());
        return captor.getValue();
    }

    /** Полезные нагрузки событий вызова агента за попытку, в порядке записи. */
    private List<Object> auditedPayloads(String eventType, int expectedCount) {
        ArgumentCaptor<Object> captor = ArgumentCaptor.forClass(Object.class);
        Mockito.verify(auditTxService, Mockito.times(expectedCount)).appendAudit(
                Mockito.eq(run.getId()), Mockito.eq(execution.getId()), Mockito.isNull(),
                Mockito.eq(eventType), Mockito.any(), Mockito.any(), captor.capture());
        return captor.getAllValues();
    }

    private void assertAudited(String eventType) {
        assertAudited(eventType, 1);
    }

    private void assertAudited(String eventType, int times) {
        Mockito.verify(auditTxService, Mockito.times(times)).appendAudit(
                Mockito.eq(run.getId()), Mockito.eq(execution.getId()), Mockito.any(),
                Mockito.eq(eventType), Mockito.any(), Mockito.any(), Mockito.any());
    }
}
