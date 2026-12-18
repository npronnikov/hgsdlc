package ru.hgd.sdlc.application.execution.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import ru.hgd.sdlc.application.catalog.workflow.result.HandlerConfig;
import ru.hgd.sdlc.application.catalog.workflow.result.NodeModel;
import ru.hgd.sdlc.application.execution.RunWork;
import ru.hgd.sdlc.application.execution.AgentInvocationContext;
import ru.hgd.sdlc.application.execution.AgentPromptBuilder;
import ru.hgd.sdlc.application.execution.AuditTxService;
import ru.hgd.sdlc.application.execution.ExecutionTraceBuilder;
import ru.hgd.sdlc.application.execution.NodeExecutionTxService;
import ru.hgd.sdlc.application.execution.TokenUsageCaptureService;
import ru.hgd.sdlc.application.execution.acp.AcpPreparedTurn;
import ru.hgd.sdlc.application.execution.acp.AcpTurnResult;
import ru.hgd.sdlc.application.execution.config.AiRetryContinuationProperties;
import ru.hgd.sdlc.application.execution.exception.AcpRuntimeException;
import ru.hgd.sdlc.application.execution.exception.NodeFailureException;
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
import java.util.function.Supplier;

/**
 * Вызов агента на владельском пути — один акт с началом и концом, как на остальном пути
 * выполнения: у каждого turn-а своё начало, и начало не остаётся без пары.
 */
class OwnedAiInvocationJournalTest {

    private static final String SESSION_ID = "attempt-session-1";
    private static final String SUMMARY_ON_SUCCESS = "{\"step_id\":\"draft\",\"attempt\":1,\"status\":\"done\",\"actions\":[\"done\"]}";

    private NodeExecutionSupportService nodeExecutionSupportService;
    private NodeExecutionTxService nodeExecutionTxService;
    private AuditTxService auditTxService;
    private AcpRuntimePort acpRuntimePort;
    private RunStepService steps;
    private OwnedAcpAttemptStart starter;
    private AiNodeExecutionService service;

    private RunEntity run;
    private NodeModel node;
    private NodeExecutionEntity execution;
    private RunWork work;

    @BeforeEach
    void setUp() throws Exception {
        nodeExecutionSupportService = Mockito.mock(NodeExecutionSupportService.class);
        nodeExecutionTxService = Mockito.mock(NodeExecutionTxService.class);
        auditTxService = Mockito.mock(AuditTxService.class);
        acpRuntimePort = Mockito.mock(AcpRuntimePort.class);
        ru.hgd.sdlc.application.settings.SettingsService settingsService =
                Mockito.mock(ru.hgd.sdlc.application.settings.SettingsService.class);
        CodingAgentPort codingAgentPort = Mockito.mock(CodingAgentPort.class);
        McpWorkspaceMaterializer mcpWorkspaceMaterializer = Mockito.mock(McpWorkspaceMaterializer.class);
        RunWorkspacePaths runWorkspacePaths = Mockito.mock(RunWorkspacePaths.class);
        ExecutionNodeExecutionRepository nodeExecutionRepository = Mockito.mock(ExecutionNodeExecutionRepository.class);
        ExecutionRunRepository runRepository = Mockito.mock(ExecutionRunRepository.class);
        steps = Mockito.mock(RunStepService.class);
        starter = Mockito.mock(OwnedAcpAttemptStart.class);

        Mockito.when(codingAgentPort.codingAgent()).thenReturn("codex");
        Path agentRoot = Path.of("/tmp/run-root");
        Mockito.when(codingAgentPort.materializeWorkspace(Mockito.any())).thenReturn(new AgentInvocationContext(
                agentRoot,
                agentRoot.resolve("prompt.md"),
                agentRoot.resolve("skills"),
                agentRoot.resolve("stdout.log"),
                agentRoot.resolve("stderr.log"),
                new AgentPromptBuilder.AgentPromptPackage(new AgentPromptBuilder.AgentInput(
                        true, "task", List.of(), List.of(), List.of(), false, false,
                        List.of(), List.of(), List.of(), "draft", 1), "prompt", "checksum")));
        Mockito.when(mcpWorkspaceMaterializer.materialize(Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any()))
                .thenReturn(new RenderedMcpConfig(Map.of(), List.of(), Map.of()));
        service = new AiNodeExecutionService(
                Mockito.mock(InstructionTemplateRenderer.class),
                Mockito.mock(StepContextResolver.class),
                nodeExecutionSupportService,
                nodeExecutionTxService,
                auditTxService,
                new ExecutionTraceBuilder(),
                acpRuntimePort,
                settingsService,
                Mockito.mock(RunModelResolutionService.class),
                runWorkspacePaths,
                nodeExecutionRepository,
                runRepository,
                new JsonPayloads(new ObjectMapper()),
                new ObjectMapper(),
                Mockito.mock(TokenUsageCaptureService.class),
                Mockito.mock(RunWorkspaceBootstrap.class),
                mcpWorkspaceMaterializer,
                List.of(codingAgentPort)
        );
        service.setClarificationSupport(Mockito.mock(AiClarificationPaths.class), null);
        service.setReworkSources(Mockito.mock(ReworkAuditSourceResolver.class));
        service.setRetryContinuationProperties(new AiRetryContinuationProperties());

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
        execution.setAgentSessionId(SESSION_ID);
        work = new RunWork(runId, "worker-1", UUID.randomUUID(), 1, "draft", execution.getId());

        Path workingRoot = Path.of("/tmp/run-root");
        Mockito.when(settingsService.getRuntimeCodingAgent()).thenReturn("codex");
        Mockito.when(settingsService.getAiTimeoutSeconds()).thenReturn(900);
        Mockito.when(runWorkspacePaths.resolveProjectRoot(run)).thenReturn(workingRoot.resolve("project"));
        Mockito.when(runWorkspacePaths.resolveAgentWorkingDirectory(run)).thenReturn(workingRoot);
        Mockito.when(runWorkspacePaths.resolveRunWorkspaceRoot(run)).thenReturn(workingRoot);
        Mockito.when(runWorkspacePaths.resolveNodeExecutionRoot(run, execution)).thenReturn(workingRoot.resolve("node"));
        Mockito.when(nodeExecutionSupportService.resolveAttemptArtifactPolicy(run, node, execution))
                .thenReturn(Mockito.mock(AttemptArtifactPolicy.class));
        Mockito.when(nodeExecutionSupportService.resolveExecutionContext(run, node)).thenReturn(List.of());
        Mockito.when(nodeExecutionRepository.findByRunIdAndNodeKindAndStatusAndStepSummaryJsonIsNotNullOrderByStartedAtAsc(
                runId, "ai", NodeExecutionStatus.SUCCEEDED)).thenReturn(List.of());
        Mockito.when(nodeExecutionRepository.findByIdAndRunId(execution.getId(), runId)).thenReturn(Optional.of(execution));
        Mockito.when(nodeExecutionSupportService.extractStepSummaryFromStdout("done")).thenReturn(SUMMARY_ON_SUCCESS);
        Mockito.when(nodeExecutionSupportService.resolveStepSummaryPath(run, execution))
                .thenReturn(workingRoot.resolve("step-summary.json"));
        Mockito.when(runRepository.findById(runId)).thenReturn(Optional.empty());

        Mockito.when(steps.isCurrentOwnedRun(Mockito.any())).thenReturn(true);
        Mockito.when(nodeExecutionTxService.recordOwnedTurnFinished(Mockito.any(), Mockito.any(), Mockito.anyLong(),
                Mockito.any(), Mockito.any())).thenReturn(true);
        Mockito.when(starter.prepareAttempt(work, run, execution))
                .thenReturn(new OwnedAcpAttemptStart.PreparedAttempt(work, execution, null));
        // повтор на той же сессии отправляется через порт агента
        Mockito.when(acpRuntimePort.prompt(Mockito.any()))
                .thenAnswer(call -> ((AcpPreparedTurn) call.getArgument(0)).prompt());
    }

    @Test
    void everyOwnedTurnIsAuditedAsAnInvocationOfItsOwn() throws Exception {
        failValidationTimes(1, missing("task-key.md", "run", "Required produced artifact missing: task-key.md"));
        starterCommits(turn(null));
        Mockito.when(steps.completeOwnedNode(Mockito.any(), Mockito.any(), Mockito.any())).thenReturn(true);

        Assertions.assertTrue(service.executeOwned(steps, starter, work, run, node, execution));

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
        Mockito.when(starter.execute(Mockito.any(OwnedAcpAttemptStart.PreparedAttempt.class),
                Mockito.any(OwnedAcpAttemptStart.PreparedInvocation.class))).thenReturn(Optional.empty());

        Assertions.assertFalse(service.executeOwned(steps, starter, work, run, node, execution));

        // начала нет — нет и конца: стартёр записывает начало только после фиксации попытки
        assertAudited("agent_invocation_started", 0);
        assertAudited("agent_invocation_finished", 0);
    }

    @Test
    void ownedTurnLostBeforeTheAgentWasAskedIsAuditedAsCancelled() throws Exception {
        Mockito.when(starter.execute(Mockito.any(OwnedAcpAttemptStart.PreparedAttempt.class),
                Mockito.any(OwnedAcpAttemptStart.PreparedInvocation.class))).thenAnswer(call -> {
            OwnedAcpAttemptStart.PreparedInvocation invocation = call.getArgument(1);
            invocation.traceStart().run();
            return Optional.empty();
        });

        Assertions.assertFalse(service.executeOwned(steps, starter, work, run, node, execution));

        assertAudited("agent_invocation_started", 1);
        assertCancelled(1);
    }

    @Test
    void ownedTurnCutByLosingTheRunIsAuditedAsCancelled() throws Exception {
        starterCommits(turn(null));
        Mockito.when(steps.isCurrentOwnedRun(Mockito.any())).thenReturn(false);

        Assertions.assertFalse(service.executeOwned(steps, starter, work, run, node, execution));

        assertAudited("agent_invocation_started", 1);
        assertCancelled(1);
    }

    @Test
    void ownedTurnWhoseSuccessfulEndWasNotRecordedIsAuditedAsCancelled() throws Exception {
        starterCommits(turn(null));
        Mockito.when(nodeExecutionTxService.recordOwnedTurnFinished(Mockito.any(), Mockito.any(), Mockito.anyLong(),
                Mockito.any(), Mockito.any())).thenReturn(false);

        Assertions.assertFalse(service.executeOwned(steps, starter, work, run, node, execution));

        // запуск или попытка перестали быть текущими: успешного конца у вызова нет
        assertAudited("agent_invocation_started", 1);
        assertCancelled(1);
    }

    @Test
    void ownedFailedContinuationClosesItsTurnWithTheError() throws Exception {
        failValidationTimes(1, missing("task-key.md", "run", "Required produced artifact missing: task-key.md"));
        starterCommits(turn(() -> {
            throw new AcpRuntimeException("ACP_TIMEOUT", "ACP call timed out");
        }));

        Assertions.assertFalse(service.executeOwned(steps, starter, work, run, node, execution));

        assertAudited("agent_invocation_started", 2);
        // первый turn завершён успешно, продолжающий — с ошибкой агента
        recordedFinishes(1);
        Map<?, ?> failed = (Map<?, ?>) auditedPayloads("agent_invocation_finished", 1).get(0);
        Assertions.assertEquals(2, failed.get("turn_no"));
        Assertions.assertEquals("failed", failed.get("status"));
        Assertions.assertEquals("ACP_TIMEOUT", failed.get("error_code"));
        Assertions.assertEquals("ACP call timed out", failed.get("error_message"));
        assertAudited("ai_retry_continuation_failed");
        Mockito.verify(steps).finishOwnedFailure(Mockito.eq(work), Mockito.argThat(failure ->
                "NODE_VALIDATION_FAILED".equals(failure.getErrorCode())));
    }

    @Test
    void ownedContinuationThatCouldNotBeSentClosesItsTurnAsFailed() throws Exception {
        failValidationTimes(1, missing("task-key.md", "run", "Required produced artifact missing: task-key.md"));
        // сессия не приняла повтор: подготовка продолжения окончилась сбоем
        starterCommits(new AcpPreparedTurn(SESSION_ID, null, () -> new AcpTurnResult(SESSION_ID, null, "end_turn", "done"),
                () -> {}, () -> {}, followup -> null));

        Assertions.assertFalse(service.executeOwned(steps, starter, work, run, node, execution));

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

    /** Сессия с одним возможным повтором; {@code followup} — что ответит повтор, или сбой его подготовки. */
    private static AcpPreparedTurn turn(Supplier<AcpTurnResult> followup) {
        return new AcpPreparedTurn(SESSION_ID, null, () -> new AcpTurnResult(SESSION_ID, null, "end_turn", "done"),
                () -> {}, () -> {}, ignored -> new AcpPreparedTurn(SESSION_ID, null,
                followup == null ? () -> new AcpTurnResult(SESSION_ID, null, "end_turn", "done") : followup,
                () -> {}, () -> {}));
    }

    /** Стартёр зафиксировал начало попытки, записал его и получил ответ агента. */
    private void starterCommits(AcpPreparedTurn prepared) {
        Mockito.when(starter.execute(Mockito.any(OwnedAcpAttemptStart.PreparedAttempt.class),
                Mockito.any(OwnedAcpAttemptStart.PreparedInvocation.class))).thenAnswer(call -> {
            OwnedAcpAttemptStart.PreparedInvocation invocation = call.getArgument(1);
            invocation.traceStart().run();
            AcpTurnResult result = prepared.prompt();
            prepared.close();
            return Optional.of(new OwnedAcpAttemptStart.StartedTurn(work, result, 1_000_000L, prepared, acpRuntimePort));
        });
    }

    private void assertCancelled(int expectedCount) {
        List<Object> finished = auditedPayloads("agent_invocation_finished", expectedCount);
        for (Object payload : finished) {
            Map<?, ?> finish = (Map<?, ?>) payload;
            Assertions.assertEquals("cancelled", finish.get("status"));
            Assertions.assertNull(finish.get("error_code"));
            Assertions.assertEquals("codex", finish.get("coding_agent"));
        }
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
            throw new NodeFailureException("NODE_VALIDATION_FAILED", String.valueOf(missing[0].get("message")), true);
        }).when(nodeExecutionSupportService).validateNodeOutputsCollectingFailures(
                Mockito.eq(run), Mockito.eq(node), Mockito.eq(execution),
                Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any());
    }

    private static Map<String, Object> missing(String path, String scope, String message) {
        return new HashMap<>(Map.of("path", path, "scope", scope, "message", message, "expected", "/ws/" + path));
    }

    /** Полезные нагрузки событий вызова агента за попытку, в порядке записи. */
    private List<Object> auditedPayloads(String eventType, int expectedCount) {
        ArgumentCaptor<Object> captor = ArgumentCaptor.forClass(Object.class);
        Mockito.verify(auditTxService, Mockito.times(expectedCount)).appendAudit(
                Mockito.eq(run.getId()), Mockito.eq(execution.getId()), Mockito.isNull(),
                Mockito.eq(eventType), Mockito.any(), Mockito.any(), captor.capture());
        return captor.getAllValues();
    }

    private void assertAudited(String eventType, int times) {
        Mockito.verify(auditTxService, Mockito.times(times)).appendAudit(
                Mockito.eq(run.getId()), Mockito.eq(execution.getId()), Mockito.any(),
                Mockito.eq(eventType), Mockito.any(), Mockito.any(), Mockito.any());
    }

    private void assertAudited(String eventType) {
        assertAudited(eventType, 1);
    }
}
