package ru.hgd.sdlc.application.execution.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.core.io.ByteArrayResource;
import ru.hgd.sdlc.application.auth.port.out.UserRepository;
import ru.hgd.sdlc.application.authz.AuthorizationService;
import ru.hgd.sdlc.application.execution.acp.AcpModelInfo;
import ru.hgd.sdlc.application.execution.acp.AcpSessionModels;
import ru.hgd.sdlc.application.execution.acp.AcpTurnListener;
import ru.hgd.sdlc.application.execution.acp.AcpTurnPolicy;
import ru.hgd.sdlc.application.execution.command.GateAskCommand;
import ru.hgd.sdlc.application.execution.exception.AcpClientErrors;
import ru.hgd.sdlc.application.execution.exception.AcpProcessLimitReachedException;
import ru.hgd.sdlc.application.execution.exception.AcpRuntimeException;
import ru.hgd.sdlc.application.execution.exception.CapacityUnavailableException;
import ru.hgd.sdlc.application.execution.port.in.ExecutionGateReviewUseCase;
import ru.hgd.sdlc.application.execution.port.out.ExecutionGateInstanceRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.port.out.GateChatStore;
import ru.hgd.sdlc.application.execution.port.out.GateConversationAcp;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.result.GateAskStreamEvent;
import ru.hgd.sdlc.application.settings.SettingsService;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.execution.GateInstanceEntity;
import ru.hgd.sdlc.domain.execution.GateKind;
import ru.hgd.sdlc.domain.execution.GateStatus;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.ForbiddenException;
import ru.hgd.sdlc.domain.shared.NotFoundException;
import ru.hgd.sdlc.domain.shared.UnprocessableEntityException;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class GateAskServiceTest {
    private final UUID gateId = UUID.randomUUID();
    private final UUID runId = UUID.randomUUID();
    private final UUID id = UUID.randomUUID();
    private final Identity worker = new Identity("gate-worker", UUID.randomUUID());
    private final User actor = User.builder().id(UUID.randomUUID()).enabled(true).username("reviewer").build();
    private final GateInstanceEntity gate = GateInstanceEntity.builder()
            .id(gateId).runId(runId).nodeId("review").gateKind(GateKind.HUMAN_APPROVAL)
            .nodeExecutionId(UUID.randomUUID()).status(GateStatus.AWAITING_ASSIGNEE_DECISION).build();
    private final NodeExecutionEntity execution = NodeExecutionEntity.builder()
            .id(gate.getNodeExecutionId()).nodeId("review").runId(runId).build();
    private final RunEntity run = RunEntity.builder().id(runId).createdBy("another-user")
            .flowSnapshotJson("""
                    {"nodes":[{"id":"review","node_kind":"human_approval","instruction":"Review it"}]}
                    """).build();
    private final UserRepository users = mock(UserRepository.class);
    private final ExecutionNodeExecutionRepository executions = mock(ExecutionNodeExecutionRepository.class);
    private final GateChatStore store = mock(GateChatStore.class);
    private final GateConversationAcp acp = mock(GateConversationAcp.class);
    private final GateAskCommand command = new GateAskCommand("Question", "+diff", "model", id, "request");
    private GateAskService service;

    @BeforeEach
    void setUp() {
        var gates = mock(ExecutionGateInstanceRepository.class);
        var runs = mock(ExecutionRunRepository.class);
        var registration = mock(WorkerRegistrationSession.class);
        var template = new ByteArrayResource("""
                {WORKSPACE_ACCESS}
                {NODE_INSTRUCTION}
                {QUESTION}
                {SELECTED_DIFF_SECTION}
                """.getBytes());
        service = new GateAskService(gates, executions, runs, store, users, acp, registration,
                mock(AuthorizationService.class), mock(ExecutionGateReviewUseCase.class),
                mock(SettingsService.class), new ObjectMapper(), template, template);
        when(gates.findById(gateId)).thenReturn(Optional.of(gate));
        when(executions.findById(gate.getNodeExecutionId())).thenReturn(Optional.of(execution));
        when(runs.findById(runId)).thenReturn(Optional.of(run));
        when(users.findById(actor.getId())).thenReturn(Optional.of(actor));
        when(registration.identity()).thenReturn(worker);
        when(registration.acceptsWork()).thenReturn(true);
        when(store.resolveOwnedConversation(eq(worker), same(run), same(gate), eq(actor.getId()), any()))
                .thenAnswer(call -> {
                    call.getArgument(4, Runnable.class).run();
                    return id;
                });
        when(acp.mask(anyString())).thenAnswer(call -> call.getArgument(0));
        when(acp.prompt(eq(id), anyString(), eq("model"), any())).thenAnswer(call -> {
            var listener = call.getArgument(3, AcpTurnListener.class);
            assertEquals(AcpTurnPolicy.ASK_AGENT, listener.turnPolicy());
            listener.onMessage("Dedicated answer");
            return "end_turn";
        });
    }

    @Test
    void syncAndStreamingUseCurrentActorWithoutReadingHistoryOrOpeningANodeSession() {
        assertEquals("Dedicated answer", service.ask(runId, gateId, command, null, actor).answer());
        String question = "new-" + "Я".repeat(40000) + "{SELECTED_DIFF_SECTION}";
        var followUp = new GateAskCommand(question, "+new", "model", id, "follow-up");
        var events = new ArrayList<GateAskStreamEvent>();
        service.streamAsk(runId, gateId, followUp, null, actor, events::add);
        assertEquals(List.of(new GateAskStreamEvent("message", "Dedicated answer"),
                new GateAskStreamEvent("done", Map.of("stop_reason", "end_turn"))), events);
        verify(store).acceptQuestion(id, actor.getId(), question, "follow-up");
        verify(store).recordAnswer(id, "Dedicated answer", "follow-up", false);
        var prompts = ArgumentCaptor.forClass(String.class);
        verify(acp, times(2)).prompt(eq(id), prompts.capture(), eq("model"), any());
        String prompt = prompts.getValue();
        assertTrue(prompt.contains(question));
        assertEquals(prompt.indexOf(question), prompt.lastIndexOf(question));
        assertTrue(prompt.contains("Review it") && prompt.contains("+new"));
        assertFalse(prompt.contains("Dedicated answer") || prompt.contains("CONVERSATION SO FAR") || prompt.contains("+diff"));
        verify(store, never()).history(any(), any());
        verify(executions, never()).findByRunIdOrderByStartedAtAsc(any());
        verify(users, never()).findByUsername(any());
    }

    @Test
    void previewIsMaskedAndMatchesPromptWithoutCreatingSession() {
        when(acp.mask(anyString())).thenAnswer(call -> call.getArgument(0, String.class).replace("+diff", "[masked]"));
        String preview = service.preview(runId, gateId, command, actor).prompt();
        assertTrue(preview.contains("[masked]"));
        verifyNoInteractions(store);
        verify(acp, never()).prompt(any(), any(), any(), any());
        service.ask(runId, gateId, command, null, actor);
        verify(acp).prompt(eq(id), eq(preview), eq("model"), any());
    }

    @Test
    void completedRequestIsReplayedWithoutPrompting() {
        when(store.acceptQuestion(id, actor.getId(), "Question", "request")).thenReturn(Optional.of("saved"));
        assertEquals("saved", service.ask(runId, gateId, command, null, actor).answer());
        verify(acp, never()).prompt(any(), any(), any(), any());
    }

    @Test
    void modelsUseOnlyTheCurrentUsersConversation() {
        when(store.findBoundConversationId(gateId, runId, worker.workerId(), actor.getId())).thenReturn(Optional.of(id));
        when(acp.models(id)).thenReturn(new AcpSessionModels(List.of(new AcpModelInfo("model", "Model", "")), "model"));
        assertEquals("model", service.getChatModelState(runId, gateId, actor).currentModelId());
        verifyNoInteractions(executions);
    }

    @Test
    void rejectsAnotherAttemptStaleChatAndRevokedAccountBeforeSending() {
        execution.setRunId(UUID.randomUUID());
        assertThrows(NotFoundException.class, () -> service.ask(runId, gateId, command, null, actor));
        execution.setRunId(runId);
        var stale = new GateAskCommand("Question", null, null, UUID.randomUUID(), null);
        assertThrows(ConflictException.class, () -> service.ask(runId, gateId, stale, null, actor));
        when(users.findById(actor.getId())).thenReturn(Optional.empty());
        assertThrows(ForbiddenException.class, () -> service.ask(runId, gateId, command, null, actor));
        verify(store, never()).acceptQuestion(any(), any(), any(), any());
        verify(acp, never()).prompt(any(), any(), any(), any());
    }

    @Test
    void closedAndClarificationGatesCannotStartAnyTurn() {
        gate.setStatus(GateStatus.APPROVED);
        assertThrows(ConflictException.class, () -> service.ask(runId, gateId, command, null, actor));
        gate.setGateKind(GateKind.AI_CLARIFICATION);
        for (var status : List.of(GateStatus.AWAITING_INPUT, GateStatus.SUBMITTED)) {
            gate.setStatus(status);
            assertThrows(UnprocessableEntityException.class, () -> service.ask(runId, gateId, command, null, actor));
            assertThrows(UnprocessableEntityException.class, () -> service.getChatModelState(runId, gateId, actor));
        }
        verifyNoInteractions(acp, store);
    }

    @Test
    void emptyReplyExplainsHowToAskForChanges() {
        doReturn("end_turn").when(acp).prompt(eq(id), anyString(), eq("model"), any());
        assertTrue(service.ask(runId, gateId, command, null, actor).answer().contains("Request Rework"));
    }

    @Test
    void brokenStreamCancelsOnlyThisConversation() {
        service.streamAsk(runId, gateId, command, null, actor, event -> {
            throw new java.io.UncheckedIOException(new IOException("Broken pipe"));
        });
        verify(acp).cancel(id);
        verify(store).recordAnswer(eq(id), contains("Dedicated answer"), eq("request"), eq(true));
    }

    @Test
    void recoveryFailuresPreserveTheirCodeAndNeverExposeTheWorkerError() {
        String code = "ACP_ASSISTANT_CHECKPOINT_FAILED";
        doThrow(new AcpRuntimeException(code, "internal worker detail"))
                .when(acp).prompt(eq(id), anyString(), eq("model"), any());
        var failure = assertThrows(AcpRuntimeException.class, () -> service.ask(runId, gateId, command, null, actor));
        assertEquals(code, failure.getErrorCode());
        String safe = AcpClientErrors.safeMessageForCode(code);
        assertEquals(safe, failure.getMessage());
        var events = new ArrayList<GateAskStreamEvent>();
        service.streamAsk(runId, gateId, command, null, actor, events::add);
        assertEquals(List.of(new GateAskStreamEvent("error", Map.of("code", code, "message", safe))), events);
        verify(store, times(2)).recordAnswer(id, safe, "request", true);
    }

    @Test
    void capacityIsReportedForBothTransports() {
        doThrow(new AcpProcessLimitReachedException("Capacity", Map.of("max_live_processes", 1)))
                .when(acp).prompt(eq(id), anyString(), eq("model"), any());
        assertThrows(CapacityUnavailableException.class, () -> service.ask(runId, gateId, command, null, actor));
        var events = new ArrayList<GateAskStreamEvent>();
        service.streamAsk(runId, gateId, command, null, actor, events::add);
        assertEquals("capacity", events.getFirst().type());
        verify(store, times(2)).acceptQuestion(id, actor.getId(), "Question", "request");
    }
}
