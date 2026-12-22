package ru.hgd.sdlc.application.execution.service;

import ru.hgd.sdlc.application.execution.support.AcpRuntimeSnapshots;
import ru.hgd.sdlc.application.execution.RunWork;
import ru.hgd.sdlc.application.execution.acp.AcpNodeContext;
import ru.hgd.sdlc.application.execution.command.GateAskCommand;
import ru.hgd.sdlc.application.execution.port.in.GateConversationActions;
import ru.hgd.sdlc.application.execution.port.out.OwnedRunStepAction.Outcome;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository.DispatchableRun;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository.DispatchableRun.Stage;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository.DueRun;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository.OwnedRun;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.adapters.plugin.shared.WorkerRunProcesses;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.beans.BeanUtils;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.method.annotation.AuthenticationPrincipalArgumentResolver;
import java.util.ArrayDeque;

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
import ru.hgd.sdlc.application.execution.acp.AcpSessionOperation;
import ru.hgd.sdlc.application.execution.acp.AcpTurnListener;
import ru.hgd.sdlc.application.execution.acp.AcpTurnPolicy;
import ru.hgd.sdlc.application.execution.port.in.ExecutionGateReviewUseCase;
import ru.hgd.sdlc.application.execution.mcp.AcpMcpServer;
import ru.hgd.sdlc.application.execution.port.in.RunWakeUseCase;
import ru.hgd.sdlc.application.execution.port.out.AcpRuntimePort;
import ru.hgd.sdlc.application.execution.port.out.ExecutionGateInstanceRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunScheduleRepository;
import ru.hgd.sdlc.application.execution.port.out.GateChatStore;
import ru.hgd.sdlc.application.execution.support.RunWorkspacePaths;
import ru.hgd.sdlc.application.settings.AcpCapacityLimits;
import ru.hgd.sdlc.application.execution.port.out.AcpProcessSettings;
import ru.hgd.sdlc.application.settings.port.out.GateAskSettings;
import ru.hgd.sdlc.application.shared.port.out.WorkspacePort;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.execution.AcpProcessStatus;
import ru.hgd.sdlc.domain.execution.GateInstanceEntity;
import ru.hgd.sdlc.domain.execution.GateKind;
import ru.hgd.sdlc.domain.execution.GateStatus;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.NodeExecutionStatus;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.application.webhook.service.AfterCommitHookDispatcher;
import ru.hgd.sdlc.domain.execution.RunStatus;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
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
    private static final List<AcpMcpServer> SERVERS = List.of(
            new AcpMcpServer.Http("demo", "https://demo.invalid/mcp", List.of()));

    @TempDir Path workspace;
    private final UUID clarificationGateId = UUID.randomUUID();
    private final UUID historicalGateId = UUID.randomUUID();
    private final RunEntity run = RunEntity.builder().id(UUID.randomUUID()).status(RunStatus.QUEUED)
            .currentNodeId("implement").queuedGateId(clarificationGateId).queuedAt(Instant.now())
            .queuedReason(AiClarificationGateService.QUEUE_REASON).createdBy("gate-owner").flowSnapshotJson("{\"coding_agent\":\"claude\"}").build();
    private final NodeExecutionEntity attempt = NodeExecutionEntity.builder().id(UUID.randomUUID()).runId(run.getId())
            .nodeId("implement").nodeKind("ai").attemptNo(1).status(NodeExecutionStatus.WAITING_GATE)
            .agentSessionId("clarification-session").clarificationStateJson("{}").build();
    private final ObjectMapper mapper = new ObjectMapper();
    private final ExecutionRunRepository runs = mock(ExecutionRunRepository.class);
    private final Identity worker = new Identity("gate-owner-worker", UUID.randomUUID());
    private final User actor = User.builder().id(UUID.randomUUID()).username("gate-owner").enabled(true).build();
    private final RunActivityRegistry activities = new RunActivityRegistry();
    private final RunWorkerQueueRepository queue = mock(RunWorkerQueueRepository.class);
    private final ArrayDeque<Runnable> scanner = new ArrayDeque<>();
    private final ArrayDeque<Runnable> queuedTasks = new ArrayDeque<>();
    private AcpProcessLauncher launcher;
    private final AcpClientSideConnection continuation = mock(AcpClientSideConnection.class);
    private final AcpClientSideConnection chat = mock(AcpClientSideConnection.class);
    private GateAskService gateAsk;
    private OwnedRunDispatcher dispatcher;
    private ExecutionGateInstanceRepository gates;

    private void setUp(boolean withMcp) {
        var settings = mock(AcpProcessSettings.class);
        when(settings.getAcpCapacityLimits()).thenReturn(new AcpCapacityLimits(1, 1, 1));
        when(settings.getAiTimeoutSeconds()).thenReturn(10);
        var workspacePaths = mock(RunWorkspacePaths.class);
        when(workspacePaths.resolveRunWorkspaceRoot(run)).thenReturn(workspace);
        when(workspacePaths.resolveRunRoot(run.getWorkspaceRoot(), run.getId())).thenReturn(workspace);
        when(runs.findById(run.getId())).thenReturn(Optional.of(run));
        when(runs.findByIdForUpdate(run.getId())).thenReturn(Optional.of(run));
        when(runs.save(run)).thenAnswer(call -> {
            if (run.getStatus() == RunStatus.RUNNING && run.getResourceVersion() == 0) {
                run.setResourceVersion(1);
            }
            return run;
        });
        when(queue.findOwnedRun(worker, run.getId())).thenAnswer(call -> Optional.of(new OwnedRun(fence(), run.getStatus())));
        when(queue.findDispatchable(worker, run.getId())).thenAnswer(call -> run.getStatus() == RunStatus.QUEUED
                ? Optional.of(new DispatchableRun(fence(), Stage.QUEUED)) : Optional.empty());
        when(queue.findDueOwned(eq(worker.workerId()), any(), eq(100))).thenAnswer(call -> run.getStatus() == RunStatus.QUEUED
                ? List.of(new DueRun(run.getId(), Instant.EPOCH, 1)) : List.of());
        when(queue.lockForTransition(any(RunWork.class), any(RunStatus.class))).thenAnswer(call ->
                fence().equals(call.getArgument(0)) && run.getStatus() == call.getArgument(1));
        when(runs.recordAcpProcess(eq(run.getId()), any(), nullable(Long.class), any(), any(), nullable(String.class)))
                .thenAnswer(call -> { run.setAcpProcessStatus(call.getArgument(1)); return 1; });
        when(runs.clearAcpProcess(eq(run.getId()), any(), any()))
                .thenAnswer(call -> { run.setAcpProcessStatus(call.getArgument(1)); return 1; });
        gates = mock(ExecutionGateInstanceRepository.class);
        var executions = mock(ExecutionNodeExecutionRepository.class);
        var historicalGate = GateInstanceEntity.builder().id(historicalGateId).runId(run.getId())
                .nodeExecutionId(UUID.randomUUID()).nodeId("review").gateKind(GateKind.HUMAN_APPROVAL).status(GateStatus.APPROVED).build();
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
        when(gates.findByIdForUpdate(clarificationGateId)).thenReturn(Optional.of(answeredGate));
        when(executions.findByIdAndRunId(attempt.getId(), run.getId())).thenReturn(Optional.of(attempt));
        when(executions.findFirstByRunIdAndNodeIdOrderByAttemptNoDesc(run.getId(), attempt.getNodeId()))
                .thenReturn(Optional.of(attempt));
        var nativeProcesses = mock(WorkerRunProcesses.class);
        when(nativeProcesses.identity()).thenReturn(worker);
        when(nativeProcesses.activities()).thenReturn(activities);
        when(nativeProcesses.manages(any())).thenReturn(true);
        launcher = spy(new AcpProcessLauncher(settings, mapper, nativeProcesses));
        var processes = new AcpProcessManager(settings, workspacePaths, new WorkerRunProcessStateService(runs), mapper, event -> {}, launcher);
        ReflectionTestUtils.invokeMethod(processes, "setOwnedProcessState", new OwnedAcpProcessState(queue, runs));
        var adapter = new AcpRuntimeAdapter(processes, settings, mapper);
        var continuationProcess = stubProcess(continuation, attempt.getAgentSessionId());
        var chatProcess = stubProcess(chat, OLD_SESSION);
        doReturn(chatProcess, continuationProcess).when(launcher).startRun(eq("claude"), eq(workspace), eq(run.getId()),
                nullable(Path.class));
        var users = mock(UserRepository.class);
        when(users.findByUsername(actor.getUsername())).thenReturn(Optional.of(actor));
        when(users.findById(actor.getId())).thenReturn(Optional.of(actor));
        var template = new ByteArrayResource(new byte[0]);
        var store = mock(GateChatStore.class);
        when(store.resolveOwnedConversation(eq(worker), same(run), eq(historicalGate), eq(actor.getId()), any()))
                .thenAnswer(call -> { call.getArgument(4, Runnable.class).run(); return historicalGateId; });
        gateAsk = new GateAskService(gates, executions, runs, store, users,
                processes, adapter, mock(WorkspacePort.class), mock(GateAskSettings.class), mapper,
                workspacePaths, template, template);
        var registration = mock(WorkerRegistrationSession.class);
        when(registration.identity()).thenReturn(worker);
        when(registration.acceptsWork()).thenReturn(true);
        var authorization = mock(AuthorizationService.class);
        var reviews = mock(ExecutionGateReviewUseCase.class);
        var clarificationAccess = new AiClarificationAccessPolicy(null, null, gates, executions, mapper);
        var clarifications = new AiClarificationGateService(runs, mock(ExecutionRunScheduleRepository.class), executions, gates,
                null, clarificationAccess, mock(AuditTxService.class), mock(AfterCommitHookDispatcher.class), Instant::now, mapper, queue,
                mock(RunWakeUseCase.class));
        var resume = new OwnedAcpClarification(clarifications, queue, processes, adapter);
        dispatcher = new OwnedRunDispatcher(worker, queue, () -> true, queuedTasks::add, pending -> {
            var started = resume.resume(pending.fence(), clarificationGateId, saved -> {
                var reply = new AcpRuntimePort.TurnContinuation(saved.answer().answeredTurnNo() + 1,
                        System.nanoTime() + Duration.ofSeconds(10).toNanos(), saved.answer().reply(), sessionId -> {});
                return new AcpRuntimePort.NodeTurnRequest(AcpRuntimeSnapshots.run(run), new AcpNodeContext(attempt.getNodeId(), null),
                        AcpRuntimeSnapshots.attempt(attempt), "claude", workspace, null, workspace.resolve("continuation.log"),
                        null, null, null, AcpSessionOperation.LOAD_SESSION, saved.sessionId(), "explicit", "ai_clarification",
                        withMcp ? SERVERS : List.of(), List.of(), reply);
            }).orElseThrow();
            assertEquals("end_turn", started.result().stopReason());
            assertEquals(RunStatus.RUNNING, run.getStatus());
            run.setStatus(RunStatus.COMPLETED);
            return Outcome.ADVANCED;
        }, fence -> fail("unexpected stop"), activities, null, () -> null, scanner::add, () -> 1);
        var beans = new StaticListableBeanFactory(Map.of("registration", registration, "activities", activities,
                "dispatcher", dispatcher));
        gateAsk.configureGateBinding(registration, authorization, reviews);
        gateAsk.configureRunWorkspaceAdmission(activities,
                beans.getBeanProvider(OwnedRunDispatcher.class));
    }

    private RunWork fence() {
        return new RunWork(run.getId(), worker.workerId(), worker.incarnationId(), run.getResourceVersion(),
                attempt.getNodeId(), attempt.getId());
    }

    private GateConversationActions currentLocalConversation() throws Exception {
        var configuration = BeanUtils.instantiateClass(Class.forName("ru.hgd.sdlc.bootstrap.StandaloneRunConfiguration"));
        return ReflectionTestUtils.invokeMethod(configuration, "localGateConversation", gateAsk);
    }

    @Test
    void historicalGateEndpointsConflictWhileMcpContinuationOwnsProcess() throws Exception {
        setUp(true);
        doReturn(stubProcess(continuation, attempt.getAgentSessionId())).when(launcher)
                .startRun(eq("claude"), eq(workspace), eq(run.getId()), nullable(Path.class));
        var authorization = mock(AuthorizationService.class);
        org.mockito.Mockito.doCallRealMethod().when(authorization).requireGateRespondSnapshot(eq(historicalGateId), nullable(User.class));
        when(authorization.requireGateRespond(eq(historicalGateId), nullable(User.class)))
                .thenReturn(GateInstanceEntity.builder().id(historicalGateId).runId(run.getId()).build());
        var controller = new GateConversationController(currentLocalConversation(), gateId -> List.of(),
                mock(ExecutionGateReviewUseCase.class), authorization, mapper);
        var mvc = MockMvcBuilders.standaloneSetup(controller).setControllerAdvice(new GlobalExceptionHandler())
                .setCustomArgumentResolvers(new AuthenticationPrincipalArgumentResolver()).build();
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

        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(actor, null, List.of()));
        try {
            dispatchQueuedContinuation();
        } finally {
            SecurityContextHolder.clearContext();
        }
        assertEquals(RunStatus.COMPLETED, run.getStatus());
        verify(launcher, never()).stop(any());
        verify(continuation).loadSession(eq(workspace), eq(attempt.getAgentSessionId()), eq(SERVERS), any());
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

        gateAsk.streamAsk(run.getId(), historicalGateId, new GateAskCommand("Why?", null, null, OLD_SESSION), null, actor, event -> {
            if (disconnect) {
                throw new UncheckedIOException(new IOException("Broken pipe"));
            }
        });

        verify(chat, times(disconnect ? 1 : 0)).cancel(OLD_SESSION);
        verify(launcher, times(disconnect ? 1 : 0)).stop(any());
        dispatchQueuedContinuation();
        assertEquals(RunStatus.COMPLETED, run.getStatus());
        assertNull(run.getQueuedGateId());
        assertTrue(queue.findDispatchable(worker, run.getId()).isEmpty());
        dispatcher.wake(run.getId());
        drainDispatch();
        verify(launcher).stop(any());
        verify(continuation).prompt(eq(attempt.getAgentSessionId()), eq(REPLY), eq(AcpTurnPolicy.AI_NODE), any(), any());
    }

    private void assertContinuationRemainsQueued() {
        dispatchQueuedContinuation();
        assertEquals(RunStatus.QUEUED, run.getStatus());
        assertEquals(clarificationGateId, run.getQueuedGateId());
        verify(gates, never()).findByIdForUpdate(clarificationGateId);
        assertEquals(NodeExecutionStatus.WAITING_GATE, attempt.getStatus());
        verifyNoInteractions(continuation);
    }

    private void dispatchQueuedContinuation() {
        dispatcher.wake(run.getId());
        drainDispatch();
    }

    private void drainDispatch() {
        while (!scanner.isEmpty() || !queuedTasks.isEmpty()) {
            while (!scanner.isEmpty()) {
                scanner.removeFirst().run();
            }
            if (!queuedTasks.isEmpty()) {
                queuedTasks.removeFirst().run();
            }
        }
    }

    private AcpProcessLauncher.StartedAcpProcess stubProcess(AcpClientSideConnection connection, String sessionId) {
        var process = mock(Process.class);
        when(process.isAlive()).thenReturn(true);
        when(connection.loadSession(eq(workspace), eq(sessionId), org.mockito.ArgumentMatchers.anyList(), any()))
                .thenReturn(new AcpClientSideConnection.SessionResult(sessionId, null));
        when(connection.loadSession(eq(workspace), eq(sessionId), any())).thenReturn(
                new AcpClientSideConnection.SessionResult(sessionId, null));
        return new AcpProcessLauncher.StartedAcpProcess("claude", process, connection);
    }
}
