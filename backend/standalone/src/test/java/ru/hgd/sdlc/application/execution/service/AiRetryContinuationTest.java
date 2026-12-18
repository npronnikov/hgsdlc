package ru.hgd.sdlc.application.execution.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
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
import ru.hgd.sdlc.application.execution.port.out.AcpRuntimePort;
import ru.hgd.sdlc.application.execution.port.out.CodingAgentPort;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.support.AiClarificationPaths;
import ru.hgd.sdlc.application.execution.support.AttemptArtifactPolicy;
import ru.hgd.sdlc.application.execution.support.JsonPayloads;
import ru.hgd.sdlc.application.execution.support.ReworkAuditSourceResolver;
import ru.hgd.sdlc.application.execution.support.RunWorkspaceBootstrap;
import ru.hgd.sdlc.application.execution.support.RunWorkspacePaths;
import ru.hgd.sdlc.application.settings.SettingsService;
import ru.hgd.sdlc.domain.execution.AiSessionMode;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.NodeExecutionStatus;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;

import java.nio.file.Path;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

class AiRetryContinuationTest {

    private static final String SESSION_ID = "attempt-session-1";
    private static final String SUMMARY_ON_SUCCESS = "{\"step_id\":\"draft\",\"attempt\":1,\"status\":\"done\",\"actions\":[\"done\"]}";
    private static final String SUMMARY_ON_BLOCKED = "{\"step_id\":\"draft\",\"attempt\":1,\"status\":\"done\",\"route\":\"on_blocked\",\"actions\":[\"done\"]}";

    private NodeExecutionSupportService nodeExecutionSupportService;
    private NodeExecutionTxService nodeExecutionTxService;
    private AuditTxService auditTxService;
    private AcpRuntimePort acpRuntimePort;
    private SettingsService settingsService;
    private RunWorkspacePaths runWorkspacePaths;
    private ExecutionNodeExecutionRepository nodeExecutionRepository;
    private ExecutionRunRepository runRepository;
    private CodingAgentPort codingAgentPort;
    private AiRetryContinuationProperties continuationProperties;
    private LegacyRunStepService stepService;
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
        settingsService = Mockito.mock(SettingsService.class);
        RunModelResolutionService runModelResolutionService = Mockito.mock(RunModelResolutionService.class);
        runWorkspacePaths = Mockito.mock(RunWorkspacePaths.class);
        nodeExecutionRepository = Mockito.mock(ExecutionNodeExecutionRepository.class);
        runRepository = Mockito.mock(ExecutionRunRepository.class);
        TokenUsageCaptureService tokenUsageCaptureService = Mockito.mock(TokenUsageCaptureService.class);
        RunWorkspaceBootstrap runWorkspaceBootstrap = Mockito.mock(RunWorkspaceBootstrap.class);
        McpWorkspaceMaterializer mcpWorkspaceMaterializer = Mockito.mock(McpWorkspaceMaterializer.class);
        codingAgentPort = Mockito.mock(CodingAgentPort.class);
        continuationProperties = new AiRetryContinuationProperties();
        stepService = Mockito.mock(LegacyRunStepService.class);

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
                acpRuntimePort,
                settingsService,
                runModelResolutionService,
                runWorkspacePaths,
                nodeExecutionRepository,
                runRepository,
                new JsonPayloads(new ObjectMapper()),
                new ObjectMapper(),
                tokenUsageCaptureService,
                runWorkspaceBootstrap,
                mcpWorkspaceMaterializer,
                List.of(codingAgentPort)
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
        Mockito.when(acpRuntimePort.executeNodeTurn(Mockito.any()))
                .thenReturn(new AcpTurnResult(SESSION_ID, null, "end_turn", "done"));
        Mockito.when(nodeExecutionSupportService.extractStepSummaryFromStdout("done")).thenReturn(SUMMARY_ON_SUCCESS);
        Mockito.when(nodeExecutionSupportService.extractStepSummaryFromStdout(SUMMARY_ON_BLOCKED)).thenReturn(SUMMARY_ON_BLOCKED);
        Mockito.when(runRepository.findById(runId)).thenReturn(Optional.empty());
        Mockito.when(nodeExecutionSupportService.resolveStepSummaryPath(run, execution))
                .thenReturn(workingRoot.resolve("step-summary.json"));
    }

    @Test
    void missingOutputsAreFixedInTheSameSessionWithoutRerunningTheNode() throws Exception {
        failValidationTimes(1,
                missing("task-key.md", "run", "Required produced artifact missing: task-key.md"),
                missing("main/_bmad-output/prd.md", "project", "Required produced artifact missing: main/_bmad-output/prd.md"));

        Assertions.assertTrue(service.execute(stepService, run, node, execution));

        List<AcpRuntimePort.NodeTurnRequest> turns = capturedTurns(2);
        Assertions.assertEquals(AcpSessionOperation.NEW_SESSION, turns.get(0).sessionOperation());
        // продолжение передаётся с первого turn-а: оно запоминает сессию попытки
        Assertions.assertNotNull(turns.get(0).clarificationTurn());
        Assertions.assertNull(turns.get(0).clarificationTurn().reply());
        Assertions.assertEquals(1, turns.get(0).clarificationTurn().turnNo());
        Assertions.assertNull(turns.get(0).sessionId());

        AcpRuntimePort.NodeTurnRequest regeneration = turns.get(1);
        Assertions.assertEquals(AcpSessionOperation.LOAD_SESSION, regeneration.sessionOperation());
        Assertions.assertEquals(SESSION_ID, regeneration.sessionId());
        Assertions.assertEquals(AiRetryContinuationPrompts.SESSION_LOOKUP, regeneration.sessionLookup());
        Assertions.assertEquals(2, regeneration.clarificationTurn().turnNo());
        String reply = regeneration.clarificationTurn().reply();
        Assertions.assertTrue(reply.contains("task-key.md"), reply);
        Assertions.assertTrue(reply.contains("main/_bmad-output/prd.md"), reply);
        Assertions.assertTrue(reply.contains("scope: run") && reply.contains("scope: project"), reply);
        Assertions.assertTrue(reply.contains("the required outputs listed below are missing"), reply);
        Assertions.assertTrue(reply.contains("Keep every file you have already created"), reply);
        Assertions.assertTrue(regeneration.clarificationTurn().deadlineNanos() > System.nanoTime());

        Mockito.verify(nodeExecutionTxService).markNodeExecutionSucceeded(run.getId(), execution.getId(), "draft", SUMMARY_ON_SUCCESS);
        Mockito.verify(stepService).applyTransition(Mockito.eq(run), Mockito.eq(execution), Mockito.any(), Mockito.eq("review"), Mockito.eq("on_success"));
        Mockito.verify(stepService, Mockito.never()).revisit(Mockito.any(), Mockito.any(), Mockito.any());
        assertAudited("ai_retry_continuation_requested");
        assertAudited("ai_retry_continuation_succeeded");
    }

    @Test
    void everyTurnIsAuditedAsAnInvocationOfItsOwn() throws Exception {
        failValidationTimes(1,
                missing("task-key.md", "run", "Required produced artifact missing: task-key.md"));

        Assertions.assertTrue(service.execute(stepService, run, node, execution));

        List<Object> started = auditedPayloads("agent_invocation_started", 2);
        List<Object> finished = auditedPayloads("agent_invocation_finished", 2);
        for (int turn = 0; turn < 2; turn++) {
            Map<?, ?> start = (Map<?, ?>) started.get(turn);
            Map<?, ?> finish = (Map<?, ?>) finished.get(turn);
            Assertions.assertEquals(turn + 1, start.get("turn_no"));
            Assertions.assertEquals(turn + 1, finish.get("turn_no"));
            Assertions.assertEquals("codex", start.get("coding_agent"));
            Assertions.assertEquals("codex", finish.get("coding_agent"));
        }
        Assertions.assertEquals("model-a", ((Map<?, ?>) started.get(1)).get("node_model"));
    }

    @Test
    void failedTurnIsAuditedAsAFinishedInvocationWithItsError() throws Exception {
        Mockito.when(acpRuntimePort.executeNodeTurn(Mockito.any()))
                .thenThrow(new AcpRuntimeException("ACP_TIMEOUT", "ACP call timed out"));

        Assertions.assertThrows(NodeFailureException.class,
                () -> service.execute(stepService, run, node, execution));

        Assertions.assertEquals(1, auditedPayloads("agent_invocation_started", 1).size());
        Map<?, ?> finish = (Map<?, ?>) auditedPayloads("agent_invocation_finished", 1).get(0);
        Assertions.assertEquals("failed", finish.get("status"));
        Assertions.assertEquals("ACP_TIMEOUT", finish.get("error_code"));
        Assertions.assertEquals("ACP call timed out", finish.get("error_message"));
        Assertions.assertEquals(1, finish.get("turn_no"));
    }

    @Test
    void turnCutByCancellationIsAuditedAsACancelledInvocation() throws Exception {
        RunEntity cancelled = RunEntity.builder().id(run.getId()).status(RunStatus.CANCELLED).build();
        Mockito.when(runRepository.findById(run.getId())).thenReturn(Optional.of(cancelled));

        Assertions.assertFalse(service.execute(stepService, run, node, execution));

        Assertions.assertEquals(1, auditedPayloads("agent_invocation_started", 1).size());
        Map<?, ?> finish = (Map<?, ?>) auditedPayloads("agent_invocation_finished", 1).get(0);
        Assertions.assertEquals("cancelled", finish.get("status"));
        Assertions.assertNull(finish.get("error_code"));
    }

    @Test
    void capacityShortageClosesTheTurnAsCancelledNotAsAFailure() throws Exception {
        Mockito.when(acpRuntimePort.executeNodeTurn(Mockito.any()))
                .thenThrow(new ru.hgd.sdlc.application.execution.exception.AcpProcessLimitReachedException(
                        "process limit reached", Map.of()));

        Assertions.assertThrows(ru.hgd.sdlc.application.execution.exception.CapacityUnavailableException.class,
                () -> service.execute(stepService, run, node, execution));

        Map<?, ?> finish = (Map<?, ?>) auditedPayloads("agent_invocation_finished", 1).get(0);
        Assertions.assertEquals("cancelled", finish.get("status"));
        Assertions.assertNull(finish.get("error_code"));
    }

    @Test
    void continuationIsLimitedToMaxAttemptsAndKeepsTheOriginalFailure() throws Exception {
        continuationProperties.setMaxAttempts(2);
        failValidationTimes(Integer.MAX_VALUE,
                missing("task-key.md", "run", "Required produced artifact missing: task-key.md"));

        NodeFailureException failure = Assertions.assertThrows(
                NodeFailureException.class,
                () -> service.execute(stepService, run, node, execution));

        Assertions.assertEquals("NODE_VALIDATION_FAILED", failure.getErrorCode());
        Assertions.assertEquals("Required produced artifact missing: task-key.md", failure.getMessage());
        Assertions.assertEquals(1 + 2, capturedTurns(3).size());
        Mockito.verify(nodeExecutionTxService, Mockito.never())
                .markNodeExecutionSucceeded(Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any());
        assertAudited("ai_retry_continuation_requested", 2);
    }

    @Test
    void zeroMaxAttemptsDisablesContinuation() throws Exception {
        continuationProperties.setMaxAttempts(0);
        failValidationTimes(Integer.MAX_VALUE,
                missing("task-key.md", "run", "Required produced artifact missing: task-key.md"));

        NodeFailureException failure = Assertions.assertThrows(
                NodeFailureException.class,
                () -> service.execute(stepService, run, node, execution));

        Assertions.assertEquals("NODE_VALIDATION_FAILED", failure.getErrorCode());
        Assertions.assertEquals(1, capturedTurns(1).size());
    }

    @Test
    void failedContinuationTurnSurfacesTheOriginalFailure() throws Exception {
        AtomicInteger calls = new AtomicInteger();
        Mockito.when(acpRuntimePort.executeNodeTurn(Mockito.any())).thenAnswer(invocation -> {
            if (calls.incrementAndGet() == 1) {
                return new AcpTurnResult(SESSION_ID, null, "end_turn", "done");
            }
            throw new AcpRuntimeException("ACP_REQUEST_FAILED", "502 Decode server error");
        });
        failValidationTimes(Integer.MAX_VALUE,
                missing("task-key.md", "run", "Required produced artifact missing: task-key.md"));

        NodeFailureException failure = Assertions.assertThrows(
                NodeFailureException.class,
                () -> service.execute(stepService, run, node, execution));

        Assertions.assertEquals("NODE_VALIDATION_FAILED", failure.getErrorCode());
        Assertions.assertEquals("Required produced artifact missing: task-key.md", failure.getMessage());
        Assertions.assertEquals(2, capturedTurns(2).size());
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

        Assertions.assertTrue(service.execute(stepService, run, node, execution));

        List<AcpRuntimePort.NodeTurnRequest> turns = capturedTurns(2);
        AcpRuntimePort.NodeTurnRequest continuation = turns.get(1);
        Assertions.assertEquals(AcpSessionOperation.LOAD_SESSION, continuation.sessionOperation());
        Assertions.assertEquals(SESSION_ID, continuation.sessionId());
        Assertions.assertTrue(continuation.clarificationTurn().reply().contains("not a JSON object"), continuation.clarificationTurn().reply());
        Assertions.assertTrue(continuation.clarificationTurn().reply().contains("step-summary.json"), continuation.clarificationTurn().reply());
        assertAudited("ai_retry_continuation_requested");
        assertAudited("ai_retry_continuation_succeeded");
    }

    @Test
    void needsInputOnContinuationSurfacesTheOriginalFailure() throws Exception {
        failValidationTimes(1,
                missing("task-key.md", "run", "Required produced artifact missing: task-key.md"));
        String needsInput = "{\"step_id\":\"draft\",\"attempt\":1,\"status\":\"needs_input\",\"clarification\":{\"form\":{}}}";
        Mockito.when(nodeExecutionSupportService.extractStepSummaryFromStdout(needsInput)).thenReturn(needsInput);
        Mockito.when(acpRuntimePort.executeNodeTurn(Mockito.any())).thenAnswer(invocation -> {
            AcpRuntimePort.NodeTurnRequest request = invocation.getArgument(0);
            return new AcpTurnResult(SESSION_ID, null, "end_turn",
                    AiRetryContinuationPrompts.SESSION_LOOKUP.equals(request.sessionLookup()) ? needsInput : "done");
        });

        NodeFailureException failure = Assertions.assertThrows(
                NodeFailureException.class,
                () -> service.execute(stepService, run, node, execution));

        // исходная ошибка попытки сохраняется: по ней работают retry_policy и повтор ноды
        Assertions.assertEquals("NODE_VALIDATION_FAILED", failure.getErrorCode());
        Assertions.assertEquals(2, capturedTurns(2).size());
        assertAudited("ai_retry_continuation_failed");
    }

    @Test
    void capacityShortageOnContinuationRequeuesInsteadOfFailingTheAttempt() throws Exception {
        failValidationTimes(1,
                missing("task-key.md", "run", "Required produced artifact missing: task-key.md"));
        AtomicInteger calls = new AtomicInteger();
        Mockito.when(acpRuntimePort.executeNodeTurn(Mockito.any())).thenAnswer(invocation -> {
            if (calls.incrementAndGet() == 1) {
                return new AcpTurnResult(SESSION_ID, null, "end_turn", "done");
            }
            throw new ru.hgd.sdlc.application.execution.exception.AcpProcessLimitReachedException(
                    "process limit reached", Map.of());
        });

        Assertions.assertThrows(
                ru.hgd.sdlc.application.execution.exception.CapacityUnavailableException.class,
                () -> service.execute(stepService, run, node, execution));

        Assertions.assertEquals(2, capturedTurns(2).size());
    }

    @Test
    void missingMutationIsFixedInTheSameSession() throws Exception {
        failValidationTimes(1,
                missingMutation("src/module.ts", "project", "Required expected_mutation not detected: src/module.ts"));

        Assertions.assertTrue(service.execute(stepService, run, node, execution));

        List<AcpRuntimePort.NodeTurnRequest> turns = capturedTurns(2);
        AcpRuntimePort.NodeTurnRequest continuation = turns.get(1);
        Assertions.assertEquals(AcpSessionOperation.LOAD_SESSION, continuation.sessionOperation());
        String reply = continuation.clarificationTurn().reply();
        Assertions.assertTrue(reply.contains("declared changes listed below were not detected"), reply);
        Assertions.assertTrue(reply.contains("Declared changes not detected (expected_mutation)"), reply);
        Assertions.assertTrue(reply.contains("src/module.ts"), reply);
        assertAudited("ai_retry_continuation_requested");
        assertAudited("ai_retry_continuation_succeeded");
    }

    @Test
    void validationFailureWithoutMissingProducedOutputsIsNotContinued() throws Exception {
        failValidationTimes(Integer.MAX_VALUE);

        NodeFailureException failure = Assertions.assertThrows(
                NodeFailureException.class,
                () -> service.execute(stepService, run, node, execution));

        Assertions.assertEquals("NODE_VALIDATION_FAILED", failure.getErrorCode());
        Assertions.assertEquals("Required expected_mutation not detected: src/", failure.getMessage());
        Assertions.assertEquals(1, capturedTurns(1).size());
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

        Assertions.assertTrue(service.execute(stepService, run, node, execution));

        List<AcpRuntimePort.NodeTurnRequest> turns = capturedTurns(2);
        AcpRuntimePort.NodeTurnRequest continuation = turns.get(1);
        Assertions.assertEquals(AcpSessionOperation.LOAD_SESSION, continuation.sessionOperation());
        Assertions.assertEquals(SESSION_ID, continuation.sessionId());
        String reply = continuation.clarificationTurn().reply();
        Assertions.assertTrue(reply.contains("$.actions: is missing but it is required"), reply);
        Assertions.assertTrue(reply.contains("/tmp/run-root/step-summary.json"), reply);
        Assertions.assertTrue(reply.contains("Do not redo the task"), reply);
        Mockito.verify(nodeExecutionTxService).markNodeExecutionSucceeded(run.getId(), execution.getId(), "draft", SUMMARY_ON_SUCCESS);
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
        Mockito.when(acpRuntimePort.executeNodeTurn(Mockito.any())).thenAnswer(invocation -> {
            AcpRuntimePort.NodeTurnRequest request = invocation.getArgument(0);
            return new AcpTurnResult(SESSION_ID, null, "end_turn",
                    AiRetryContinuationPrompts.SESSION_LOOKUP.equals(request.sessionLookup()) ? SUMMARY_ON_BLOCKED : "done");
        });

        Assertions.assertTrue(service.execute(stepService, run, node, execution));

        List<AcpRuntimePort.NodeTurnRequest> turns = capturedTurns(2);
        String reply = turns.get(1).clarificationTurn().reply();
        Assertions.assertTrue(reply.contains("has no route"), reply);
        Assertions.assertTrue(reply.contains("on_success, on_blocked"), reply);
        Mockito.verify(stepService).applyTransition(Mockito.eq(run), Mockito.eq(execution), Mockito.any(),
                Mockito.eq("review"), Mockito.eq("on_blocked"));
    }

    @Test
    void undeclaredDynamicRouteIsAskedToBeFixedAndTheOriginalFailureIsKept() throws Exception {
        node.setRoutingType("dynamic");
        Mockito.when(nodeExecutionSupportService.extractStepSummaryRoute(Mockito.anyString())).thenReturn("user_defined_route");
        Mockito.when(acpRuntimePort.executeNodeTurn(Mockito.any()))
                .thenReturn(new AcpTurnResult(SESSION_ID, null, "end_turn", SUMMARY_ON_BLOCKED));

        NodeFailureException failure = Assertions.assertThrows(
                NodeFailureException.class,
                () -> service.execute(stepService, run, node, execution));

        // the agent keeps answering with the same undeclared route: the attempt fails with the original code
        Assertions.assertEquals("TRANSITION_NOT_FOUND", failure.getErrorCode());
        Assertions.assertTrue(failure.getMessage().contains("user_defined_route"), failure.getMessage());
        List<AcpRuntimePort.NodeTurnRequest> turns = capturedTurns(3);
        for (AcpRuntimePort.NodeTurnRequest turn : turns.subList(1, 3)) {
            Assertions.assertTrue(turn.clarificationTurn().reply().contains("\"user_defined_route\""));
            Assertions.assertTrue(turn.clarificationTurn().reply().contains("on_success"));
        }
    }

    @Test
    void timedOutTurnIsContinuedInTheSessionItAlreadyCreated() throws Exception {
        AtomicInteger calls = new AtomicInteger();
        Mockito.when(acpRuntimePort.executeNodeTurn(Mockito.any())).thenAnswer(invocation -> {
            AcpRuntimePort.NodeTurnRequest request = invocation.getArgument(0);
            request.clarificationTurn().onSessionReady().accept(SESSION_ID);
            if (calls.incrementAndGet() == 1) {
                throw new AcpRuntimeException("ACP_TIMEOUT", "ACP call timed out");
            }
            return new AcpTurnResult(SESSION_ID, null, "end_turn", SUMMARY_ON_BLOCKED);
        });

        Assertions.assertTrue(service.execute(stepService, run, node, execution));

        List<AcpRuntimePort.NodeTurnRequest> turns = capturedTurns(2);
        Assertions.assertEquals(AcpSessionOperation.NEW_SESSION, turns.get(0).sessionOperation());
        AcpRuntimePort.NodeTurnRequest continuation = turns.get(1);
        Assertions.assertEquals(AcpSessionOperation.LOAD_SESSION, continuation.sessionOperation());
        Assertions.assertEquals(SESSION_ID, continuation.sessionId());
        Assertions.assertEquals(2, continuation.clarificationTurn().turnNo());
        Assertions.assertTrue(continuation.clarificationTurn().reply().contains("interrupted (timeout)"));
    }

    @Test
    void unconfirmedCompletionIsContinuedInTheSessionItAlreadyCreated() throws Exception {
        AtomicInteger calls = new AtomicInteger();
        Mockito.when(acpRuntimePort.executeNodeTurn(Mockito.any())).thenAnswer(invocation -> {
            AcpRuntimePort.NodeTurnRequest request = invocation.getArgument(0);
            request.clarificationTurn().onSessionReady().accept(SESSION_ID);
            if (calls.incrementAndGet() == 1) {
                throw new AcpRuntimeException("ACP_COMPLETION_OBSERVATION_LOST", "Cannot confirm AI attempt completion");
            }
            return new AcpTurnResult(SESSION_ID, null, "end_turn", SUMMARY_ON_BLOCKED);
        });

        Assertions.assertTrue(service.execute(stepService, run, node, execution));

        AcpRuntimePort.NodeTurnRequest continuation = capturedTurns(2).get(1);
        Assertions.assertEquals(AcpSessionOperation.LOAD_SESSION, continuation.sessionOperation());
        Assertions.assertTrue(continuation.clarificationTurn().reply()
                .contains("completion could not be confirmed: ACP_COMPLETION_OBSERVATION_LOST"));
    }

    @Test
    void turnFailureWithCodeNotConfiguredIsNotContinued() throws Exception {
        continuationProperties.setErrorCodes(List.of(AiRetryContinuationProperties.NODE_VALIDATION_FAILED));
        Mockito.when(acpRuntimePort.executeNodeTurn(Mockito.any())).thenAnswer(invocation -> {
            AcpRuntimePort.NodeTurnRequest request = invocation.getArgument(0);
            request.clarificationTurn().onSessionReady().accept(SESSION_ID);
            throw new AcpRuntimeException("ACP_TIMEOUT", "ACP call timed out");
        });

        NodeFailureException failure = Assertions.assertThrows(
                NodeFailureException.class,
                () -> service.execute(stepService, run, node, execution));

        Assertions.assertEquals("ACP_TIMEOUT", failure.getErrorCode());
        Assertions.assertEquals(1, capturedTurns(1).size());
    }

    @Test
    void turnFailureWithoutALiveSessionIsNotContinued() throws Exception {
        // the agent never reported its session: there is nothing to continue
        Mockito.when(acpRuntimePort.executeNodeTurn(Mockito.any()))
                .thenThrow(new AcpRuntimeException("ACP_TIMEOUT", "ACP call timed out"));

        NodeFailureException failure = Assertions.assertThrows(
                NodeFailureException.class,
                () -> service.execute(stepService, run, node, execution));

        Assertions.assertEquals("ACP_TIMEOUT", failure.getErrorCode());
        Assertions.assertEquals(1, capturedTurns(1).size());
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
        AtomicInteger turns = new AtomicInteger();
        Mockito.when(acpRuntimePort.executeNodeTurn(Mockito.any())).thenAnswer(invocation -> {
            if (turns.incrementAndGet() == 1) {
                return new AcpTurnResult(SESSION_ID, null, "end_turn", "done");
            }
            throw new AcpRuntimeException("ACP_REQUEST_FAILED", "502 Decode server error");
        });

        NodeFailureException failure = Assertions.assertThrows(
                NodeFailureException.class,
                () -> service.execute(stepService, run, node, execution));

        Assertions.assertEquals("NODE_SUMMARY_VALIDATION_FAILED", failure.getErrorCode());
        Assertions.assertEquals(2, capturedTurns(2).size());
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

    private List<AcpRuntimePort.NodeTurnRequest> capturedTurns(int expectedCount) {
        ArgumentCaptor<AcpRuntimePort.NodeTurnRequest> captor = ArgumentCaptor.forClass(AcpRuntimePort.NodeTurnRequest.class);
        Mockito.verify(acpRuntimePort, Mockito.times(expectedCount)).executeNodeTurn(captor.capture());
        return captor.getAllValues();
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
