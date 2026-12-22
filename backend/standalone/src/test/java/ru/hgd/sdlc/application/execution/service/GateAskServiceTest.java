package ru.hgd.sdlc.application.execution.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.core.io.ByteArrayResource;
import ru.hgd.sdlc.application.auth.port.out.UserRepository;
import ru.hgd.sdlc.application.authz.AuthorizationService;
import ru.hgd.sdlc.application.execution.command.GateAskCommand;
import ru.hgd.sdlc.application.execution.port.in.ExecutionGateReviewUseCase;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.acp.AcpModelInfo;
import ru.hgd.sdlc.application.execution.acp.AcpModelSelection;
import ru.hgd.sdlc.application.execution.acp.AcpSessionModels;
import ru.hgd.sdlc.application.execution.acp.AcpTurnResult;
import ru.hgd.sdlc.application.execution.exception.AcpProcessLimitReachedException;
import ru.hgd.sdlc.application.execution.port.out.AcpProcessLifecyclePort;
import ru.hgd.sdlc.application.execution.port.out.AcpRuntimePort;
import ru.hgd.sdlc.application.execution.port.out.ExecutionGateInstanceRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.port.out.GateChatStore;
import ru.hgd.sdlc.application.execution.port.out.GateConversationAcp;
import ru.hgd.sdlc.application.execution.result.GateAskResult;
import ru.hgd.sdlc.application.execution.result.GateAskStreamEvent;
import ru.hgd.sdlc.application.execution.result.GateChatMessageView;
import ru.hgd.sdlc.application.execution.result.GateChatModelStateResult;
import ru.hgd.sdlc.application.execution.exception.CapacityUnavailableException;
import ru.hgd.sdlc.application.execution.support.RunWorkspacePaths;
import ru.hgd.sdlc.application.settings.SettingsService;
import ru.hgd.sdlc.application.shared.port.out.WorkspacePort;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.execution.GateInstanceEntity;
import ru.hgd.sdlc.domain.execution.GateKind;
import ru.hgd.sdlc.domain.execution.GateStatus;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.NodeExecutionStatus;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.shared.ForbiddenException;
import ru.hgd.sdlc.domain.shared.UnprocessableEntityException;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

class GateAskServiceTest {

    @Test
    void askUsesSelectedUpstreamAiSessionAndPersistsMessages() {
        UUID gateId = UUID.randomUUID();
        UUID runId = UUID.randomUUID();
        UUID gateExecutionId = UUID.randomUUID();
        TestFixture fixture = fixture(gateId, runId, gateExecutionId);

        Mockito.when(fixture.acpRuntimePort.executeAskTurn(Mockito.any(), Mockito.any())).thenAnswer(invocation -> {
            ru.hgd.sdlc.application.execution.acp.AcpTurnListener listener = invocation.getArgument(1);
            listener.onMessage("answer");
            return new AcpTurnResult(
                    "session-1",
                    new AcpModelSelection("o4-mini", "o4-mini", "requested"),
                    "end_turn",
                    "answer"
            );
        });

        GateAskResult result = fixture.ask("What changed?", null, "o4-mini", "session-1");

        Assertions.assertEquals("answer", result.answer());
        ArgumentCaptor<AcpRuntimePort.AskTurnRequest> requestCaptor =
                ArgumentCaptor.forClass(AcpRuntimePort.AskTurnRequest.class);
        Mockito.verify(fixture.acpRuntimePort).executeAskTurn(requestCaptor.capture(), Mockito.any());
        Assertions.assertEquals("session-1", requestCaptor.getValue().sessionId());
        Assertions.assertEquals("o4-mini", requestCaptor.getValue().requestedModel());
        Assertions.assertEquals("codex", requestCaptor.getValue().codingAgent());
        Assertions.assertTrue(requestCaptor.getValue().stdoutPath().toString().endsWith(".stdout.log"));
        Assertions.assertTrue(requestCaptor.getValue().stderrPath().toString().endsWith(".stderr.log"));
        ArgumentCaptor<String> roleCaptor = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> contentCaptor = ArgumentCaptor.forClass(String.class);
        Mockito.verify(fixture.gateChatStore, Mockito.times(2))
                .writeMessage(Mockito.any(), roleCaptor.capture(), contentCaptor.capture());
        Assertions.assertEquals("user", roleCaptor.getAllValues().get(0));
        Assertions.assertEquals("What changed?", contentCaptor.getAllValues().get(0));
        Assertions.assertEquals("agent", roleCaptor.getAllValues().get(1));
        Assertions.assertEquals("answer", contentCaptor.getAllValues().get(1));
        Mockito.verify(fixture.gateChatStore).resolveOwnedConversation(
                Mockito.eq(fixture.identity()), Mockito.same(fixture.run()), Mockito.same(fixture.gate()),
                Mockito.eq(fixture.actor().getId()), Mockito.any());
    }

    @Test
    void explicitAskHoldsTheWorkspaceWriterUntilPromptAndCleanupReturn() throws Exception {
        UUID gateId = UUID.randomUUID();
        UUID runId = UUID.randomUUID();
        TestFixture fixture = fixture(gateId, runId, UUID.randomUUID());
        var activities = new RunActivityRegistry();
        var dispatcher = Mockito.mock(OwnedRunDispatcher.class);
        var beans = new StaticListableBeanFactory(Map.of("activities", activities, "dispatcher", dispatcher));
        fixture.service().configureRunWorkspaceAdmission(activities,
                beans.getBeanProvider(OwnedRunDispatcher.class));

        Mockito.doAnswer(invocation -> {
            Assertions.assertThrows(RunActivityRegistry.RunStoppingException.class,
                    () -> activities.enterWhenIdle(runId));
            return null;
        }).when(fixture.workspacePort()).writeString(Mockito.any(), Mockito.anyString(), Mockito.any());
        Mockito.when(fixture.acpRuntimePort().executeAskTurn(Mockito.any(), Mockito.any())).thenAnswer(invocation -> {
            Assertions.assertThrows(RunActivityRegistry.RunStoppingException.class,
                    () -> activities.enterWhenIdle(runId));
            return new AcpTurnResult("session-1", null, "end_turn", "answer");
        });
        Mockito.doAnswer(invocation -> {
            try (var nextTick = activities.enterWhenIdle(runId)) {
                return null;
            }
        }).when(dispatcher).wake(runId);

        Assertions.assertEquals("answer", fixture.ask("Why?", null, null, "session-1").answer());
        Mockito.verify(dispatcher).wake(runId);
        try (var previousTick = activities.enterWhenIdle(runId)) {
            Assertions.assertThrows(ru.hgd.sdlc.domain.shared.ConflictException.class,
                    () -> fixture.ask("Why?", null, null, "session-1"));
        }
        Mockito.verify(fixture.acpRuntimePort()).executeAskTurn(Mockito.any(), Mockito.any());
    }

    @Test
    void explicitAskWaitsForPriorWorkspaceWriterThenStartsWithoutOverlap() throws Exception {
        UUID gateId = UUID.randomUUID();
        UUID runId = UUID.randomUUID();
        TestFixture fixture = fixture(gateId, runId, UUID.randomUUID());
        var activities = new RunActivityRegistry();
        var dispatcher = Mockito.mock(OwnedRunDispatcher.class);
        var beans = new StaticListableBeanFactory(Map.of("activities", activities, "dispatcher", dispatcher));
        fixture.service().configureRunWorkspaceAdmission(activities,
                beans.getBeanProvider(OwnedRunDispatcher.class));
        Mockito.when(fixture.acpRuntimePort().executeAskTurn(Mockito.any(), Mockito.any())).thenAnswer(invocation -> {
            Assertions.assertThrows(RunActivityRegistry.RunStoppingException.class,
                    () -> activities.enterWhenIdle(runId));
            return new AcpTurnResult("session-1", null, "end_turn", "answer");
        });

        try (var executor = java.util.concurrent.Executors.newSingleThreadExecutor()) {
            java.util.concurrent.Future<GateAskResult> ask;
            try (var ownerRead = activities.enterWriter(runId)) {
                var started = new java.util.concurrent.CountDownLatch(1);
                ask = executor.submit(() -> {
                    started.countDown();
                    return fixture.ask("Why?", null, null, "session-1");
                });
                Assertions.assertTrue(started.await(2, java.util.concurrent.TimeUnit.SECONDS));
                Assertions.assertThrows(java.util.concurrent.TimeoutException.class,
                        () -> ask.get(150, java.util.concurrent.TimeUnit.MILLISECONDS));
                Mockito.verifyNoInteractions(fixture.acpRuntimePort());
            }
            Assertions.assertEquals("answer", ask.get(3, java.util.concurrent.TimeUnit.SECONDS).answer());
        }
        Mockito.verify(dispatcher).wake(runId);
    }

    @Test
    void ownedAskRechecksTheCurrentActorBeforeStartingAcp() {
        UUID gateId = UUID.randomUUID();
        UUID runId = UUID.randomUUID();
        TestFixture fixture = fixture(gateId, runId, UUID.randomUUID());
        var local = Mockito.mock(WorkerRegistrationSession.class);
        var identity = new Identity("actual-gate-worker", UUID.randomUUID());
        Mockito.when(local.identity()).thenReturn(identity);
        Mockito.when(local.acceptsWork()).thenReturn(true);
        var authorization = Mockito.mock(AuthorizationService.class);
        var reviews = Mockito.mock(ExecutionGateReviewUseCase.class);
        fixture.service().configureGateBinding(local,
                authorization, reviews);

        var actor = Mockito.mock(User.class);
        var current = Mockito.mock(User.class);
        UUID actorId = UUID.randomUUID();
        Mockito.when(actor.getId()).thenReturn(actorId);
        Mockito.when(fixture.userRepository().findById(actorId)).thenReturn(Optional.of(current));
        Mockito.doThrow(new ForbiddenException("The assignee changed"))
                .when(reviews).requireAssistantMutationAccess(gateId, current);
        Mockito.when(fixture.gateChatStore().resolveOwnedConversation(Mockito.eq(identity), Mockito.same(fixture.run()),
                Mockito.same(fixture.gate()), Mockito.any(), Mockito.any())).thenAnswer(invocation -> {
                    invocation.getArgument(4, Runnable.class).run();
                    return UUID.randomUUID();
                });

        Assertions.assertThrows(ForbiddenException.class, () -> fixture.service().ask(
                runId, gateId, new GateAskCommand("Question", null, null, null), null, actor));
        Mockito.verify(authorization).requireGateRespond(gateId, current);
        Mockito.verifyNoInteractions(fixture.acpRuntimePort());
    }

    @Test
    void ownedDefaultAskUsesTheBoundConversationWithoutTakingTheRunAcpSlot() {
        UUID gateId = UUID.randomUUID();
        UUID runId = UUID.randomUUID();
        UUID conversationId = UUID.randomUUID();
        TestFixture fixture = fixture(gateId, runId, UUID.randomUUID());
        var local = Mockito.mock(WorkerRegistrationSession.class);
        var identity = new Identity("owned-worker", UUID.randomUUID());
        Mockito.when(local.identity()).thenReturn(identity);
        Mockito.when(local.acceptsWork()).thenReturn(true);
        var dedicated = Mockito.mock(GateConversationAcp.class);
        fixture.service().configureGateBinding(local,
                Mockito.mock(AuthorizationService.class), Mockito.mock(ExecutionGateReviewUseCase.class));
        fixture.service().setGateConversationAcp(dedicated);
        var actor = Mockito.mock(User.class);
        Mockito.when(fixture.acpProcesses().tryAcquireGateAskProcess(runId)).thenReturn(false);
        Mockito.when(fixture.gateChatStore().resolveOwnedConversation(Mockito.eq(identity), Mockito.same(fixture.run()),
                Mockito.same(fixture.gate()), Mockito.any(), Mockito.any())).thenReturn(conversationId);
        Mockito.when(fixture.gateChatStore().findMessagesByGateId(gateId)).thenReturn(List.of(
                new GateChatMessageView(UUID.randomUUID(), "agent", "Previous answer", Instant.now())));
        Mockito.when(dedicated.prompt(Mockito.eq(conversationId), Mockito.anyString(), Mockito.eq("model"),
                Mockito.any())).thenAnswer(invocation -> {
                    var listener = invocation.getArgument(3, ru.hgd.sdlc.application.execution.acp.AcpTurnListener.class);
                    Assertions.assertEquals(ru.hgd.sdlc.application.execution.acp.AcpTurnPolicy.ASK_AGENT,
                            listener.turnPolicy());
                    listener.onMessage("Dedicated answer");
                    return "end_turn";
                });
        Mockito.clearInvocations(fixture.acpProcesses());

        var command = new GateAskCommand("New question", "Selected diff", "model", null);
        var events = new ArrayList<GateAskStreamEvent>();
        fixture.service().streamAsk(runId, gateId, command, null, actor, events::add);

        Assertions.assertEquals(List.of(new GateAskStreamEvent("message", "Dedicated answer"),
                new GateAskStreamEvent("done", Map.of("stop_reason", "end_turn"))), events);
        Mockito.verify(dedicated).prompt(Mockito.eq(conversationId),
                Mockito.argThat(prompt -> prompt.contains("Previous answer") && prompt.contains("New question")
                        && prompt.contains("Selected diff") && prompt.contains("Review it")),
                Mockito.eq("model"), Mockito.any());
        Mockito.verify(fixture.gateChatStore()).writeMessage(conversationId, "agent", "Dedicated answer");
        Mockito.verifyNoInteractions(fixture.acpProcesses(), fixture.acpRuntimePort(), fixture.workspacePort());

        Mockito.when(fixture.gateChatStore().findBoundConversationId(gateId, runId, identity.workerId()))
                .thenReturn(Optional.of(conversationId));
        Mockito.when(dedicated.models(conversationId)).thenReturn(new AcpSessionModels(
                List.of(new AcpModelInfo("model", "Dedicated model", "")), "model"));
        var modelState = fixture.service().getChatModelState(gateId, null);
        Assertions.assertTrue(modelState.dedicatedSession());
        Assertions.assertNull(modelState.currentSessionId());
        Assertions.assertEquals("model", modelState.currentModelId());
        Assertions.assertEquals(List.of("session-1"),
                modelState.availableSessions().stream().map(option -> option.sessionId()).toList());

        fixture.run().setClearedAt(Instant.now());
        var cleared = fixture.service().getChatModelState(gateId, null);
        Assertions.assertTrue(cleared.availableSessions().isEmpty());
        Assertions.assertEquals("model", cleared.currentModelId());
        Assertions.assertThrows(UnprocessableEntityException.class,
                () -> fixture.service().getChatModelState(gateId, "session-1"));
        Assertions.assertThrows(UnprocessableEntityException.class,
                () -> fixture.ask("Question", null, null, "session-1"));
        Mockito.verifyNoInteractions(fixture.acpProcesses(), fixture.acpRuntimePort(), fixture.workspacePort());
    }

    @Test
    void gateAskAndCleanupExcludeEachOtherBeforePromptCreation() throws Exception {
        UUID gateId = UUID.randomUUID();
        UUID runId = UUID.randomUUID();
        var fixture = fixture(gateId, runId, UUID.randomUUID());
        try (var cleanup = fixture.activities().tryBeginCleanup(runId)) {
            Assertions.assertThrows(ru.hgd.sdlc.domain.shared.ConflictException.class,
                    () -> fixture.ask("Question", null, null, "session-1"));
            Mockito.verifyNoInteractions(fixture.workspacePort(), fixture.acpProcesses());
        }
        Mockito.doAnswer(call -> {
            Assertions.assertNull(fixture.activities().tryBeginCleanupWithProcessRecovery(runId));
            throw new java.io.IOException("write failed");
        }).when(fixture.workspacePort()).createDirectories(Mockito.any());
        Assertions.assertThrows(UnprocessableEntityException.class,
                () -> fixture.ask("Question", null, null, "session-1"));
        Mockito.verify(fixture.workspacePort()).createDirectories(Mockito.any());
        try (var cleanup = fixture.activities().tryBeginCleanup(runId)) {
            Assertions.assertNotNull(cleanup);
        }
    }

    @Test
    void getChatModelStateLoadsModelsFromUpstreamAcpSession() {
        UUID gateId = UUID.randomUUID();
        UUID runId = UUID.randomUUID();
        UUID gateExecutionId = UUID.randomUUID();
        TestFixture fixture = fixture(gateId, runId, gateExecutionId);

        Mockito.when(fixture.acpRuntimePort.loadSessionModels(Mockito.any())).thenReturn(new AcpSessionModels(
                List.of(new AcpModelInfo("acp-gpt", "ACP GPT", "reported by runtime")),
                "acp-gpt"
        ));

        GateChatModelStateResult result = fixture.service().getChatModelState(gateId, "session-1");

        Assertions.assertTrue(result.dedicatedSession());
        Assertions.assertEquals("session-1", result.currentSessionId());
        Assertions.assertEquals("acp-gpt", result.currentModelId());
        Assertions.assertEquals("ACP GPT", result.availableModels().get(0).name());
        ArgumentCaptor<AcpRuntimePort.SessionModelsRequest> requestCaptor =
                ArgumentCaptor.forClass(AcpRuntimePort.SessionModelsRequest.class);
        Mockito.verify(fixture.acpRuntimePort).loadSessionModels(requestCaptor.capture());
        Assertions.assertEquals("session-1", requestCaptor.getValue().sessionId());
        Assertions.assertEquals("codex", requestCaptor.getValue().codingAgent());
    }

    @Test
    void getChatModelStateReturnsSuccessfulAiSessionsAndRespectsSelection() {
        UUID gateId = UUID.randomUUID();
        UUID runId = UUID.randomUUID();
        UUID gateExecutionId = UUID.randomUUID();
        TestFixture fixture = fixture(gateId, runId, gateExecutionId);

        NodeExecutionEntity firstAi = NodeExecutionEntity.builder()
                .id(UUID.randomUUID())
                .runId(runId)
                .nodeId("ai-propose")
                .nodeKind("ai")
                .attemptNo(1)
                .status(NodeExecutionStatus.SUCCEEDED)
                .agentSessionId("a5f73570-a5a2-4374-97d9-c45c9437f53b")
                .startedAt(Instant.parse("2026-07-16T10:00:00Z"))
                .build();
        NodeExecutionEntity latestAi = NodeExecutionEntity.builder()
                .id(UUID.randomUUID())
                .runId(runId)
                .nodeId("ai-review")
                .nodeKind("ai")
                .attemptNo(2)
                .status(NodeExecutionStatus.SUCCEEDED)
                .agentSessionId("dd88262d-7e6a-43d1-8f48-2ef706c654c4")
                .startedAt(Instant.parse("2026-07-16T10:05:00Z"))
                .build();
        NodeExecutionEntity failedAi = NodeExecutionEntity.builder()
                .id(UUID.randomUUID())
                .runId(runId)
                .nodeId("ai-failed")
                .nodeKind("ai")
                .attemptNo(1)
                .status(NodeExecutionStatus.FAILED)
                .agentSessionId("failed-session")
                .startedAt(Instant.parse("2026-07-16T10:10:00Z"))
                .build();

        Mockito.when(fixture.nodeExecutionRepository.findByRunIdOrderByStartedAtAsc(runId))
                .thenReturn(List.of(firstAi, latestAi, failedAi, fixture.gateExecution()));
        Mockito.when(fixture.acpRuntimePort.loadSessionModels(Mockito.any())).thenReturn(new AcpSessionModels(
                List.of(new AcpModelInfo("acp-gpt", "ACP GPT", "reported by runtime")),
                "acp-gpt"
        ));

        GateChatModelStateResult result = fixture.service().getChatModelState(gateId, latestAi.getAgentSessionId());

        Assertions.assertEquals("dd88262d-7e6a-43d1-8f48-2ef706c654c4", result.currentSessionId());
        Assertions.assertEquals(2, result.availableSessions().size());
        Assertions.assertEquals("ai-propose", result.availableSessions().get(0).nodeId());
        Assertions.assertEquals(1, result.availableSessions().get(0).attemptNo());
        Assertions.assertEquals("ai-review", result.availableSessions().get(1).nodeId());
        Assertions.assertEquals(2, result.availableSessions().get(1).attemptNo());
        Assertions.assertTrue(result.availableSessions().get(1).label().contains("ai-review"));
        Assertions.assertTrue(result.availableSessions().get(1).label().contains("attempt 2"));

        ArgumentCaptor<AcpRuntimePort.SessionModelsRequest> requestCaptor =
                ArgumentCaptor.forClass(AcpRuntimePort.SessionModelsRequest.class);
        Mockito.verify(fixture.acpRuntimePort).loadSessionModels(requestCaptor.capture());
        Assertions.assertEquals("dd88262d-7e6a-43d1-8f48-2ef706c654c4", requestCaptor.getValue().sessionId());
    }

    @Test
    void askUsesExplicitSuccessfulAiSessionWhenProvided() {
        UUID gateId = UUID.randomUUID();
        UUID runId = UUID.randomUUID();
        UUID gateExecutionId = UUID.randomUUID();
        TestFixture fixture = fixture(gateId, runId, gateExecutionId);

        NodeExecutionEntity firstAi = NodeExecutionEntity.builder()
                .id(UUID.randomUUID())
                .runId(runId)
                .nodeId("ai-propose")
                .nodeKind("ai")
                .attemptNo(1)
                .status(NodeExecutionStatus.SUCCEEDED)
                .agentSessionId("a5f73570-a5a2-4374-97d9-c45c9437f53b")
                .startedAt(Instant.parse("2026-07-16T10:00:00Z"))
                .build();
        NodeExecutionEntity latestAi = NodeExecutionEntity.builder()
                .id(UUID.randomUUID())
                .runId(runId)
                .nodeId("ai-review")
                .nodeKind("ai")
                .attemptNo(1)
                .status(NodeExecutionStatus.SUCCEEDED)
                .agentSessionId("dd88262d-7e6a-43d1-8f48-2ef706c654c4")
                .startedAt(Instant.parse("2026-07-16T10:05:00Z"))
                .build();

        Mockito.when(fixture.nodeExecutionRepository.findByRunIdOrderByStartedAtAsc(runId))
                .thenReturn(List.of(firstAi, latestAi, fixture.gateExecution()));
        Mockito.when(fixture.acpRuntimePort.executeAskTurn(Mockito.any(), Mockito.any())).thenAnswer(invocation -> {
            ru.hgd.sdlc.application.execution.acp.AcpTurnListener listener = invocation.getArgument(1);
            listener.onMessage("answer from selected session");
            return new AcpTurnResult(
                    "a5f73570-a5a2-4374-97d9-c45c9437f53b",
                    new AcpModelSelection("o4-mini", "o4-mini", "requested"),
                    "end_turn",
                    "answer from selected session"
            );
        });

        GateAskResult result = fixture.ask("Which session?", null, "o4-mini",
                "a5f73570-a5a2-4374-97d9-c45c9437f53b");

        Assertions.assertEquals("answer from selected session", result.answer());
        ArgumentCaptor<AcpRuntimePort.AskTurnRequest> requestCaptor =
                ArgumentCaptor.forClass(AcpRuntimePort.AskTurnRequest.class);
        Mockito.verify(fixture.acpRuntimePort).executeAskTurn(requestCaptor.capture(), Mockito.any());
        Assertions.assertEquals("a5f73570-a5a2-4374-97d9-c45c9437f53b", requestCaptor.getValue().sessionId());
    }

    @Test
    void askReturnsVisibleFallbackWhenAcpTurnCompletesWithoutText() {
        UUID gateId = UUID.randomUUID();
        UUID runId = UUID.randomUUID();
        UUID gateExecutionId = UUID.randomUUID();
        TestFixture fixture = fixture(gateId, runId, gateExecutionId);

        NodeExecutionEntity aiExecution = NodeExecutionEntity.builder()
                .id(UUID.randomUUID())
                .runId(runId)
                .nodeId("ai-propose")
                .nodeKind("ai")
                .attemptNo(1)
                .status(NodeExecutionStatus.SUCCEEDED)
                .agentSessionId("session-1")
                .startedAt(Instant.parse("2026-07-16T10:00:00Z"))
                .build();

        Mockito.when(fixture.nodeExecutionRepository.findByRunIdOrderByStartedAtAsc(runId))
                .thenReturn(List.of(aiExecution, fixture.gateExecution()));
        Mockito.when(fixture.acpRuntimePort.executeAskTurn(Mockito.any(), Mockito.any())).thenReturn(new AcpTurnResult(
                "session-1",
                new AcpModelSelection(null, null, "agent_default"),
                "end_turn",
                "   "
        ));

        GateAskResult result = fixture.ask("Please edit src/a.js", null, null, "session-1");

        Assertions.assertEquals(
                "Ask agent cannot modify files from this chat. Use Request Rework or Human Takeover to change files.",
                result.answer()
        );
        ArgumentCaptor<String> roleCaptor = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> contentCaptor = ArgumentCaptor.forClass(String.class);
        Mockito.verify(fixture.gateChatStore, Mockito.times(2))
                .writeMessage(Mockito.any(), roleCaptor.capture(), contentCaptor.capture());
        Assertions.assertEquals("agent", roleCaptor.getAllValues().get(1));
        Assertions.assertEquals(result.answer(), contentCaptor.getAllValues().get(1));
    }

    @Test
    void askRejectsExplicitSessionOutsideSuccessfulAiExecutions() {
        UUID gateId = UUID.randomUUID();
        UUID runId = UUID.randomUUID();
        UUID gateExecutionId = UUID.randomUUID();
        TestFixture fixture = fixture(gateId, runId, gateExecutionId);

        NodeExecutionEntity validAi = NodeExecutionEntity.builder()
                .id(UUID.randomUUID())
                .runId(runId)
                .nodeId("ai-propose")
                .nodeKind("ai")
                .attemptNo(1)
                .status(NodeExecutionStatus.SUCCEEDED)
                .agentSessionId("valid-session")
                .startedAt(Instant.parse("2026-07-16T10:00:00Z"))
                .build();

        Mockito.when(fixture.nodeExecutionRepository.findByRunIdOrderByStartedAtAsc(runId))
                .thenReturn(List.of(validAi, fixture.gateExecution()));

        UnprocessableEntityException ex = Assertions.assertThrows(
                UnprocessableEntityException.class,
                () -> fixture.ask("Question", null, null, "foreign-session")
        );

        Assertions.assertTrue(ex.getMessage().contains("Gate ask session is not available for this gate"));
        Mockito.verify(fixture.acpRuntimePort, Mockito.never()).executeAskTurn(Mockito.any(), Mockito.any());
    }

    @Test
    void streamAskCancelsAcpTurnWhenStreamWriteFails() {
        UUID gateId = UUID.randomUUID();
        UUID runId = UUID.randomUUID();
        UUID gateExecutionId = UUID.randomUUID();
        TestFixture fixture = fixture(gateId, runId, gateExecutionId);
        NodeExecutionEntity aiExecution = NodeExecutionEntity.builder()
                .id(UUID.randomUUID())
                .runId(runId)
                .nodeId("ai-propose")
                .nodeKind("ai")
                .attemptNo(1)
                .status(NodeExecutionStatus.SUCCEEDED)
                .agentSessionId("session-1")
                .startedAt(Instant.parse("2026-07-16T10:00:00Z"))
                .build();
        Mockito.when(fixture.nodeExecutionRepository.findByRunIdOrderByStartedAtAsc(runId))
                .thenReturn(List.of(aiExecution, fixture.gateExecution()));
        Mockito.when(fixture.acpRuntimePort.executeAskTurn(Mockito.any(), Mockito.any())).thenAnswer(invocation -> {
            ru.hgd.sdlc.application.execution.acp.AcpTurnListener listener = invocation.getArgument(1);
            listener.onMessage("partial");
            return new AcpTurnResult(
                    "session-1",
                    new AcpModelSelection(null, null, "agent_default"),
                    "end_turn",
                    "partial"
            );
        });

        fixture.stream("Question", null, null, "session-1", event -> {
                    throw new RuntimeException(new IOException("broken pipe"));
                }
        );

        ArgumentCaptor<AcpRuntimePort.CancelTurnRequest> cancelCaptor =
                ArgumentCaptor.forClass(AcpRuntimePort.CancelTurnRequest.class);
        Mockito.verify(fixture.acpRuntimePort).cancelTurn(cancelCaptor.capture());
        Assertions.assertEquals(runId, cancelCaptor.getValue().run().id());
        Assertions.assertEquals(gateId, cancelCaptor.getValue().gateId());
        Assertions.assertEquals("session-1", cancelCaptor.getValue().sessionId());
    }

    @Test
    void askMapsAcpProcessLimitToCapacityAndPersistsUserMessage() {
        UUID gateId = UUID.randomUUID();
        UUID runId = UUID.randomUUID();
        UUID gateExecutionId = UUID.randomUUID();
        TestFixture fixture = fixture(gateId, runId, gateExecutionId);
        NodeExecutionEntity aiExecution = NodeExecutionEntity.builder()
                .id(UUID.randomUUID())
                .runId(runId)
                .nodeId("ai-propose")
                .nodeKind("ai")
                .attemptNo(1)
                .status(NodeExecutionStatus.SUCCEEDED)
                .agentSessionId("session-1")
                .startedAt(Instant.parse("2026-07-16T10:00:00Z"))
                .build();
        Mockito.when(fixture.nodeExecutionRepository.findByRunIdOrderByStartedAtAsc(runId))
                .thenReturn(List.of(aiExecution, fixture.gateExecution()));
        Mockito.when(fixture.acpRuntimePort.executeAskTurn(Mockito.any(), Mockito.any()))
                .thenThrow(new AcpProcessLimitReachedException(
                        "ACP process limit reached",
                        java.util.Map.of("max_live_processes", 1)
                ));

        CapacityUnavailableException ex = Assertions.assertThrows(
                CapacityUnavailableException.class,
                () -> fixture.ask("Question", null, null, "session-1")
        );

        Assertions.assertEquals("ACP_CAPACITY_UNAVAILABLE", ex.getErrorCode());
        ArgumentCaptor<String> roleCaptor = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> contentCaptor = ArgumentCaptor.forClass(String.class);
        Mockito.verify(fixture.gateChatStore, Mockito.times(1))
                .writeMessage(Mockito.any(), roleCaptor.capture(), contentCaptor.capture());
        Assertions.assertEquals("user", roleCaptor.getValue());
        Assertions.assertEquals("Question", contentCaptor.getValue());
    }

    @Test
    void streamAskEmitsCapacityEventAndPersistsUserMessage() {
        UUID gateId = UUID.randomUUID();
        UUID runId = UUID.randomUUID();
        UUID gateExecutionId = UUID.randomUUID();
        TestFixture fixture = fixture(gateId, runId, gateExecutionId);
        NodeExecutionEntity aiExecution = NodeExecutionEntity.builder()
                .id(UUID.randomUUID())
                .runId(runId)
                .nodeId("ai-propose")
                .nodeKind("ai")
                .attemptNo(1)
                .status(NodeExecutionStatus.SUCCEEDED)
                .agentSessionId("session-1")
                .startedAt(Instant.parse("2026-07-16T10:00:00Z"))
                .build();
        Mockito.when(fixture.nodeExecutionRepository.findByRunIdOrderByStartedAtAsc(runId))
                .thenReturn(List.of(aiExecution, fixture.gateExecution()));
        Mockito.when(fixture.acpRuntimePort.executeAskTurn(Mockito.any(), Mockito.any()))
                .thenThrow(new AcpProcessLimitReachedException(
                        "ACP process limit reached",
                        java.util.Map.of("max_live_processes", 1)
                ));
        java.util.ArrayList<GateAskStreamEvent> events = new java.util.ArrayList<>();

        fixture.stream("Question", null, null, "session-1", events::add);

        Assertions.assertEquals(1, events.size());
        Assertions.assertEquals("capacity", events.get(0).type());
        ArgumentCaptor<String> roleCaptor = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> contentCaptor = ArgumentCaptor.forClass(String.class);
        Mockito.verify(fixture.gateChatStore, Mockito.times(1))
                .writeMessage(Mockito.any(), roleCaptor.capture(), contentCaptor.capture());
        Assertions.assertEquals("user", roleCaptor.getValue());
        Assertions.assertEquals("Question", contentCaptor.getValue());
    }

    @Test
    void rejectsChatAndModelsForOpenAndClosedAiClarificationGates() {
        UUID gateId = UUID.randomUUID();
        TestFixture fixture = fixture(gateId, UUID.randomUUID(), UUID.randomUUID());
        fixture.gate().setGateKind(GateKind.AI_CLARIFICATION);

        for (GateStatus status : List.of(GateStatus.AWAITING_INPUT, GateStatus.SUBMITTED)) {
            fixture.gate().setStatus(status);
            Assertions.assertThrows(UnprocessableEntityException.class,
                    () -> fixture.ask("Question", null, null, "session-1"));
            Assertions.assertThrows(UnprocessableEntityException.class,
                    () -> fixture.stream("Question", null, null, "session-1", event -> {}));
            Assertions.assertThrows(UnprocessableEntityException.class,
                    () -> fixture.service().getChatModelState(gateId, null));
        }
        Mockito.verifyNoInteractions(fixture.acpRuntimePort());
    }

    @Test
    void historicGateCannotLoadTheClarificationSession() {
        UUID gateId = UUID.randomUUID();
        UUID runId = UUID.randomUUID();
        TestFixture fixture = fixture(gateId, runId, UUID.randomUUID());
        NodeExecutionEntity waiting = NodeExecutionEntity.builder()
                .runId(runId)
                .nodeKind("ai")
                .agentSessionId("session-1")
                .status(NodeExecutionStatus.WAITING_GATE)
                .clarificationStateJson("{}")
                .build();
        Mockito.when(fixture.nodeExecutionRepository().findByRunIdAndStatusInOrderByStartedAtDesc(
                runId, List.of(NodeExecutionStatus.WAITING_GATE, NodeExecutionStatus.RUNNING)))
                .thenReturn(List.of(waiting));

        for (RunStatus status : List.of(RunStatus.WAITING_GATE, RunStatus.QUEUED, RunStatus.RUNNING)) {
            fixture.run().setStatus(status);
            Assertions.assertThrows(UnprocessableEntityException.class,
                    () -> fixture.ask("Question", null, null, "session-1"));
            Assertions.assertThrows(UnprocessableEntityException.class,
                    () -> fixture.service().getChatModelState(gateId, "session-1"));
        }
        Mockito.verifyNoInteractions(fixture.acpRuntimePort());
    }

    private TestFixture fixture(UUID gateId, UUID runId, UUID gateExecutionId) {
        ExecutionGateInstanceRepository gateRepository = Mockito.mock(ExecutionGateInstanceRepository.class);
        ExecutionNodeExecutionRepository nodeExecutionRepository = Mockito.mock(ExecutionNodeExecutionRepository.class);
        ExecutionRunRepository runRepository = Mockito.mock(ExecutionRunRepository.class);
        GateChatStore gateChatStore = Mockito.mock(GateChatStore.class);
        UserRepository userRepository = Mockito.mock(UserRepository.class);
        var acpProcesses = Mockito.mock(AcpProcessLifecyclePort.class);
        Mockito.when(acpProcesses.tryAcquireGateAskProcess(runId)).thenReturn(true);
        AcpRuntimePort acpRuntimePort = Mockito.mock(AcpRuntimePort.class);
        WorkspacePort workspacePort = Mockito.mock(WorkspacePort.class);
        SettingsService settingsService = Mockito.mock(SettingsService.class);
        RunWorkspacePaths runWorkspacePaths = Mockito.mock(RunWorkspacePaths.class);
        GateAskService service = new GateAskService(
                gateRepository,
                nodeExecutionRepository,
                runRepository,
                gateChatStore,
                userRepository,
                acpProcesses,
                acpRuntimePort,
                workspacePort,
                settingsService,
                new ObjectMapper(),
                runWorkspacePaths,
                new ByteArrayResource("""
                        Instruction: {NODE_INSTRUCTION}
                        {CHAT_HISTORY_SECTION}
                        Question: {QUESTION}
                        {SELECTED_DIFF_SECTION}
                        """.getBytes()),
                new ByteArrayResource("Вопрос: {QUESTION}".getBytes())
        );
        GateInstanceEntity gate = GateInstanceEntity.builder()
                .id(gateId).runId(runId).nodeId("review").gateKind(GateKind.HUMAN_APPROVAL)
                .status(GateStatus.APPROVED).nodeExecutionId(gateExecutionId)
                .build();
        NodeExecutionEntity aiExecution = NodeExecutionEntity.builder()
                .id(UUID.randomUUID())
                .runId(runId)
                .nodeId("draft")
                .nodeKind("ai")
                .status(NodeExecutionStatus.SUCCEEDED)
                .agentSessionId("session-1")
                .startedAt(Instant.parse("2026-07-15T00:00:00Z"))
                .build();
        NodeExecutionEntity gateExecution = NodeExecutionEntity.builder()
                .id(gateExecutionId)
                .runId(runId)
                .nodeId("review")
                .nodeKind("human_approval")
                .attemptNo(1)
                .status(NodeExecutionStatus.SUCCEEDED)
                .startedAt(Instant.parse("2026-07-16T10:06:00Z"))
                .build();
        RunEntity run = RunEntity.builder()
                .id(runId)
                .flowSnapshotJson("""
                        {"coding_agent":"codex","nodes":[{"id":"review","node_kind":"human_approval","instruction":"Review it"}]}
                        """)
                .workspaceRoot("/tmp/run-" + runId).createdBy("gate-owner").status(RunStatus.COMPLETED)
                .build();
        User owner = User.builder().id(UUID.randomUUID()).username("gate-owner").enabled(true).build();
        var identity = new Identity("gate-worker", UUID.randomUUID());
        var local = Mockito.mock(WorkerRegistrationSession.class);
        Mockito.when(local.identity()).thenReturn(identity);
        Mockito.when(local.acceptsWork()).thenReturn(true);
        var authorization = Mockito.mock(AuthorizationService.class);
        var reviews = Mockito.mock(ExecutionGateReviewUseCase.class);
        service.configureGateBinding(local, authorization, reviews);
        var activities = new StaticListableBeanFactory(Map.of("activities", new RunActivityRegistry()));
        service.configureRunWorkspaceAdmission(activities.getBean(RunActivityRegistry.class),
                activities.getBeanProvider(OwnedRunDispatcher.class));
        Mockito.when(gateRepository.findById(gateId)).thenReturn(Optional.of(gate));
        Mockito.when(nodeExecutionRepository.findById(gateExecutionId)).thenReturn(Optional.of(gateExecution));
        Mockito.when(nodeExecutionRepository.findByRunIdOrderByStartedAtAsc(runId))
                .thenReturn(List.of(aiExecution, gateExecution));
        Mockito.when(runRepository.findById(runId)).thenReturn(Optional.of(run));
        Mockito.when(runWorkspacePaths.resolveRunWorkspaceRoot(run)).thenReturn(Path.of("/tmp/run-" + runId));
        Mockito.when(settingsService.getPromptLanguage()).thenReturn("en");
        // Gate conversation (lazy create via the execution-owned store): resolve returns
        // a fresh conversation id; history is empty on first ask.
        UUID conversationId = UUID.randomUUID();
        Mockito.when(gateChatStore.resolveOwnedConversation(Mockito.eq(identity), Mockito.same(run), Mockito.same(gate),
                        Mockito.eq(owner.getId()), Mockito.any())).thenAnswer(invocation -> {
                    invocation.getArgument(4, Runnable.class).run();
                    return conversationId;
                });
        Mockito.when(gateChatStore.findMessagesByGateId(gateId)).thenReturn(List.of());
        Mockito.when(userRepository.findByUsername(owner.getUsername())).thenReturn(Optional.of(owner));
        Mockito.when(userRepository.findById(owner.getId())).thenReturn(Optional.of(owner));
        return new TestFixture(
                activities.getBean(RunActivityRegistry.class),
                service,
                gate,
                run,
                gateExecution,
                nodeExecutionRepository,
                gateChatStore,
                acpRuntimePort,
                userRepository,
                acpProcesses,
                workspacePort,
                owner,
                identity
        );
    }

    private record TestFixture(
            RunActivityRegistry activities,
            GateAskService service,
            GateInstanceEntity gate,
            RunEntity run,
            NodeExecutionEntity gateExecution,
            ExecutionNodeExecutionRepository nodeExecutionRepository,
            GateChatStore gateChatStore,
            AcpRuntimePort acpRuntimePort,
            UserRepository userRepository,
            AcpProcessLifecyclePort acpProcesses,
            WorkspacePort workspacePort,
            User actor,
            Identity identity
    ) {
        GateAskResult ask(String question, String diff, String model, String sessionId) {
            return service.ask(run.getId(), gate.getId(), new GateAskCommand(question, diff, model, sessionId), null, actor);
        }

        void stream(String question, String diff, String model, String sessionId,
                java.util.function.Consumer<GateAskStreamEvent> events) {
            service.streamAsk(run.getId(), gate.getId(), new GateAskCommand(question, diff, model, sessionId), null, actor, events);
        }
    }
}
