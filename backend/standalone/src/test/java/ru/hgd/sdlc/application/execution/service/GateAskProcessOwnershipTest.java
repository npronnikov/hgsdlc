package ru.hgd.sdlc.application.execution.service;

import ru.hgd.sdlc.application.execution.support.AcpRuntimeSnapshots;
import ru.hgd.sdlc.application.execution.service.WorkerRunProcessStateService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import ru.hgd.sdlc.adapters.plugin.agent.acp.AcpClientSideConnection;
import ru.hgd.sdlc.adapters.plugin.agent.acp.AcpProcessLauncher;
import ru.hgd.sdlc.adapters.plugin.agent.acp.AcpProcessManager;
import ru.hgd.sdlc.adapters.plugin.agent.acp.AcpRuntimeAdapter;
import ru.hgd.sdlc.adapters.http.GlobalExceptionHandler;
import ru.hgd.sdlc.adapters.rest.runtime.GateConversationController;
import ru.hgd.sdlc.application.auth.port.out.UserRepository;
import ru.hgd.sdlc.application.authz.AuthorizationService;
import ru.hgd.sdlc.application.execution.AuditTxService;
import ru.hgd.sdlc.application.execution.RunStateTxService;
import ru.hgd.sdlc.application.execution.acp.AcpSessionOperation;
import ru.hgd.sdlc.application.execution.acp.AcpTurnListener;
import ru.hgd.sdlc.application.execution.acp.AcpTurnPolicy;
import ru.hgd.sdlc.application.execution.port.in.ExecutionGateReviewUseCase;
import ru.hgd.sdlc.application.execution.port.out.AcpRuntimePort;
import ru.hgd.sdlc.application.execution.port.out.ExecutionGateInstanceRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunScheduleRepository;
import ru.hgd.sdlc.application.execution.port.out.GateChatStore;
import ru.hgd.sdlc.application.execution.support.DebugWorkerEpochService;
import ru.hgd.sdlc.application.execution.support.RunWorkflowLockService;
import ru.hgd.sdlc.application.execution.support.RunWorkspacePaths;
import ru.hgd.sdlc.application.settings.AcpCapacityLimits;
import ru.hgd.sdlc.application.settings.SettingsService;
import ru.hgd.sdlc.application.shared.port.out.WorkspacePort;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.execution.AcpProcessStatus;
import ru.hgd.sdlc.domain.execution.GateInstanceEntity;
import ru.hgd.sdlc.domain.execution.GateKind;
import ru.hgd.sdlc.domain.execution.GateStatus;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.NodeExecutionStatus;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.application.shared.port.out.ClockPort;
import ru.hgd.sdlc.application.webhook.service.AfterCommitHookDispatcher;
import ru.hgd.sdlc.domain.execution.RunStatus;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class GateAskProcessOwnershipTest {
    private static final String OLD_SESSION = "historical-session";
    private static final String REPLY = "saved clarification answer";
    private static final String ASK_BODY = "{\"question\":\"Why?\",\"session_id\":\"" + OLD_SESSION + "\"}";
    private static final List<String> MCP_ARGS = List.of("--mcp-config", "mcp.json");

    @TempDir Path workspace;
    private final UUID clarificationGateId = UUID.randomUUID();
    private final UUID historicalGateId = UUID.randomUUID();
    private final RunEntity run = RunEntity.builder().id(UUID.randomUUID()).status(RunStatus.QUEUED)
            .currentNodeId("implement").queuedGateId(clarificationGateId).queuedAt(Instant.now())
            .queuedReason(AiClarificationGateService.QUEUE_REASON).flowSnapshotJson("{\"coding_agent\":\"claude\"}").build();
    private final NodeExecutionEntity attempt = NodeExecutionEntity.builder().id(UUID.randomUUID()).runId(run.getId())
            .nodeId("implement").nodeKind("ai").status(NodeExecutionStatus.WAITING_GATE)
            .agentSessionId("clarification-session").clarificationStateJson("{}").build();
    private final ObjectMapper mapper = new ObjectMapper();
    private final ExecutionRunRepository runs = mock(ExecutionRunRepository.class);
    private final AcpProcessLauncher launcher = mock(AcpProcessLauncher.class);
    private final List<Runnable> queuedTasks = new ArrayList<>();
    private final AcpClientSideConnection continuation = mock(AcpClientSideConnection.class);
    private final AcpClientSideConnection chat = mock(AcpClientSideConnection.class);
    private RuntimeCommandService runtime;

    private void setUp(boolean withMcp) {
        var settings = mock(SettingsService.class);
        when(settings.getAcpCapacityLimits()).thenReturn(new AcpCapacityLimits(1, 1, 1));
        when(settings.getAiTimeoutSeconds()).thenReturn(10);
        var workspacePaths = mock(RunWorkspacePaths.class);
        when(workspacePaths.resolveRunWorkspaceRoot(run)).thenReturn(workspace);
        when(workspacePaths.resolveRunRoot(run.getWorkspaceRoot(), run.getId())).thenReturn(workspace);
        when(runs.findById(run.getId())).thenReturn(Optional.of(run));
        when(runs.findByIdForUpdate(run.getId())).thenReturn(Optional.of(run));
        var gates = mock(ExecutionGateInstanceRepository.class);
        var executions = mock(ExecutionNodeExecutionRepository.class);
        var historicalGate = GateInstanceEntity.builder().id(historicalGateId).runId(run.getId())
                .nodeExecutionId(UUID.randomUUID()).gateKind(GateKind.HUMAN_APPROVAL).status(GateStatus.APPROVED).build();
        var review = NodeExecutionEntity.builder().id(historicalGate.getNodeExecutionId()).runId(run.getId())
                .nodeId("review").nodeKind("human_approval").status(NodeExecutionStatus.SUCCEEDED).build();
        var historicalSession = NodeExecutionEntity.builder().id(UUID.randomUUID()).runId(run.getId())
                .nodeId("draft").nodeKind("ai").status(NodeExecutionStatus.SUCCEEDED).agentSessionId(OLD_SESSION).build();
        when(gates.findById(historicalGateId)).thenReturn(Optional.of(historicalGate));
        when(executions.findById(review.getId())).thenReturn(Optional.of(review));
        when(executions.findByRunIdOrderByStartedAtAsc(run.getId())).thenReturn(List.of(historicalSession, review, attempt));
        when(executions.findByRunIdAndStatusInOrderByStartedAtDesc(run.getId(),
                List.of(NodeExecutionStatus.WAITING_GATE, NodeExecutionStatus.RUNNING))).thenReturn(List.of(attempt));

        var answeredGate = GateInstanceEntity.builder().id(clarificationGateId).runId(run.getId())
                .nodeExecutionId(attempt.getId()).gateKind(GateKind.AI_CLARIFICATION).status(GateStatus.SUBMITTED)
                .clarificationTurn(1).payloadJson("{\"filled_form\":{\"fields\":[{\"value\":\"" + REPLY + "\"}]}}").build();
        when(gates.findById(clarificationGateId)).thenReturn(Optional.of(answeredGate));
        when(executions.findByIdAndRunId(attempt.getId(), run.getId())).thenReturn(Optional.of(attempt));
        when(executions.findFirstByRunIdAndNodeIdOrderByAttemptNoDesc(run.getId(), attempt.getNodeId()))
                .thenReturn(Optional.of(attempt));
        var processes = new AcpProcessManager(settings, workspacePaths, new WorkerRunProcessStateService(runs), mapper, event -> {}, launcher);
        var adapter = new AcpRuntimeAdapter(processes, settings, mapper);
        var continuationProcess = stubProcess(continuation, attempt.getAgentSessionId());
        var chatProcess = stubProcess(chat, OLD_SESSION);
        when(launcher.start(eq("claude"), eq(workspace), eq(run.getId()), eq(MCP_ARGS), anyMap(), nullable(Path.class)))
                .thenReturn(continuationProcess);
        when(launcher.start(eq("claude"), eq(workspace), eq(run.getId()), eq(List.of()), anyMap(), nullable(Path.class)))
                .thenReturn(chatProcess, continuationProcess);
        var users = mock(UserRepository.class);
        var owner = mock(User.class);
        when(owner.getId()).thenReturn(UUID.randomUUID());
        when(users.findAllByOrderByCreatedAtAsc()).thenReturn(List.of(owner));
        var template = new ByteArrayResource(new byte[0]);
        var gateAsk = new GateAskService(gates, executions, runs, mock(GateChatStore.class), users,
                processes, adapter, mock(WorkspacePort.class), settings, mapper, workspacePaths, template, template);
        var steps = mock(LegacyRunStepService.class);
        doAnswer(call -> {
            var reply = new AcpRuntimePort.TurnContinuation(2, System.nanoTime() + Duration.ofSeconds(10).toNanos(),
                    call.getArgument(3), sessionId -> {});
            var result = adapter.executeNodeTurn(new AcpRuntimePort.NodeTurnRequest(AcpRuntimeSnapshots.run(run), null, AcpRuntimeSnapshots.attempt(attempt), "claude", workspace,
                    null, workspace.resolve("continuation.log"), null, null, null, AcpSessionOperation.LOAD_SESSION,
                    attempt.getAgentSessionId(), null, null, withMcp ? MCP_ARGS : List.of(), Map.of(),
                    withMcp ? "mcp-config" : "", List.of(), reply));
            assertEquals("end_turn", result.stopReason());
            run.setStatus(RunStatus.COMPLETED);
            return null;
        }).when(steps).continueClarification(eq(run.getId()), eq(attempt.getId()), eq(1), anyString());
        var state = mock(RunStateTxService.class);
        var clarificationAccess = new AiClarificationAccessPolicy(null, null, gates, executions, mapper);
        var clarifications = new AiClarificationGateService(runs, mock(ExecutionRunScheduleRepository.class), executions, gates,
                null, clarificationAccess, mock(AuditTxService.class), mock(AfterCommitHookDispatcher.class), mock(ClockPort.class), mapper, null);
        runtime = new RuntimeCommandService(null, steps, null, null, gateAsk, null, queuedTasks::add, null, null);
        runtime.setEpochCoordination(new DebugWorkerEpochService(runs), new RunWorkflowLockService());
        runtime.setQueuedRunCoordination(runs, state);
        runtime.setClarificationCoordination(clarifications, processes);
    }

    @Test
    void historicalGateEndpointsConflictWhileMcpContinuationOwnsProcess() {
        setUp(true);
        var authorization = mock(AuthorizationService.class);
        org.mockito.Mockito.doCallRealMethod().when(authorization).requireGateRespondSnapshot(eq(historicalGateId), nullable(User.class));
        when(authorization.requireGateRespond(eq(historicalGateId), nullable(User.class)))
                .thenReturn(GateInstanceEntity.builder().id(historicalGateId).runId(run.getId()).build());
        var controller = new GateConversationController(runtime, gateId -> List.of(),
                mock(ExecutionGateReviewUseCase.class), authorization, mapper);
        var mvc = MockMvcBuilders.standaloneSetup(controller).setControllerAdvice(new GlobalExceptionHandler()).build();
        String gatePath = "/api/gates/" + historicalGateId;
        when(continuation.prompt(eq(attempt.getAgentSessionId()), eq(REPLY), eq(AcpTurnPolicy.AI_NODE), any(), any()))
                .thenAnswer(call -> {
                    assertEquals(AcpProcessStatus.ACTIVE, run.getAcpProcessStatus());
                    mvc.perform(get(gatePath + "/chat/models").param("session_id", OLD_SESSION))
                            .andExpect(status().isConflict());
                    mvc.perform(post(gatePath + "/ask").contentType(MediaType.APPLICATION_JSON).content(ASK_BODY))
                            .andExpect(status().isConflict());
                    var stream = mvc.perform(post(gatePath + "/ask/stream").accept("application/x-ndjson")
                                    .contentType(MediaType.APPLICATION_JSON).content(ASK_BODY))
                            .andExpect(request().asyncStarted()).andExpect(content().string("")).andReturn();
                    mvc.perform(asyncDispatch(stream)).andExpect(status().isConflict())
                            .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                            .andExpect(jsonPath("$.error.code").value("conflict"));
                    assertEquals(AcpProcessStatus.ACTIVE, run.getAcpProcessStatus());
                    return new AcpClientSideConnection.PromptTurnResult("end_turn", "done");
                });

        dispatchQueuedContinuation();

        assertEquals(RunStatus.COMPLETED, run.getStatus());
        verify(launcher, never()).stop(any());
        verifyNoInteractions(chat);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void clarificationStaysQueuedUntilChatReleasesProcessThenSendsReplyOnce(boolean disconnect) {
        setUp(!disconnect);
        when(chat.hasFailed()).thenReturn(disconnect);
        when(chat.prompt(eq(OLD_SESSION), anyString(), eq(AcpTurnPolicy.ASK_AGENT), any(), any())).thenAnswer(call -> {
            assertContinuationRemainsQueued();
            call.<AcpTurnListener>getArgument(3).onMessage("partial reply");
            return new AcpClientSideConnection.PromptTurnResult("end_turn", "answer");
        });
        doAnswer(call -> {
            assertContinuationRemainsQueued();
            return null;
        }).when(chat).cancel(OLD_SESSION);
        when(continuation.prompt(eq(attempt.getAgentSessionId()), eq(REPLY), eq(AcpTurnPolicy.AI_NODE), any(), any()))
                .thenReturn(new AcpClientSideConnection.PromptTurnResult("end_turn", "done"));

        runtime.streamGateAsk(historicalGateId, "Why?", null, null, OLD_SESSION, event -> {
            if (disconnect) {
                throw new UncheckedIOException(new IOException("Broken pipe"));
            }
        });

        verify(chat, times(disconnect ? 1 : 0)).cancel(OLD_SESSION);
        verify(launcher, times(disconnect ? 1 : 0)).stop(any());
        dispatchQueuedContinuation();
        assertEquals(RunStatus.COMPLETED, run.getStatus());
        assertNull(run.getQueuedGateId());
        assertFalse(runtime.tryDispatchQueuedRunStep(run.getId()));
        verify(continuation).prompt(eq(attempt.getAgentSessionId()), eq(REPLY), eq(AcpTurnPolicy.AI_NODE), any(), any());
    }

    private void assertContinuationRemainsQueued() {
        dispatchQueuedContinuation();
        assertEquals(RunStatus.QUEUED, run.getStatus());
        assertEquals(clarificationGateId, run.getQueuedGateId());
        verify(runs, never()).findByIdForUpdate(run.getId());
        verifyNoInteractions(continuation);
    }

    private void dispatchQueuedContinuation() {
        assertTrue(runtime.tryDispatchQueuedRunStep(run.getId()));
        queuedTasks.removeFirst().run();
    }

    private AcpProcessLauncher.StartedAcpProcess stubProcess(AcpClientSideConnection connection, String sessionId) {
        var process = mock(Process.class);
        when(process.isAlive()).thenReturn(true);
        when(connection.loadSession(eq(workspace), eq(sessionId), any())).thenReturn(
                new AcpClientSideConnection.SessionResult(sessionId, null));
        return new AcpProcessLauncher.StartedAcpProcess("claude", process, connection);
    }
}
