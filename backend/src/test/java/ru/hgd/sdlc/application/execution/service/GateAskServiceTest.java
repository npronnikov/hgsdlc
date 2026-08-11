package ru.hgd.sdlc.application.execution.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import org.springframework.core.io.ByteArrayResource;
import ru.hgd.sdlc.application.assistant.port.out.AssistantChatMessageRepository;
import ru.hgd.sdlc.application.assistant.port.out.AssistantConversationRepository;
import ru.hgd.sdlc.application.auth.port.out.UserRepository;
import ru.hgd.sdlc.application.execution.acp.AcpModelInfo;
import ru.hgd.sdlc.application.execution.acp.AcpModelSelection;
import ru.hgd.sdlc.application.execution.acp.AcpSessionModels;
import ru.hgd.sdlc.application.execution.acp.AcpTurnResult;
import ru.hgd.sdlc.application.execution.exception.AcpProcessLimitReachedException;
import ru.hgd.sdlc.application.execution.port.out.AcpRuntimePort;
import ru.hgd.sdlc.application.execution.port.out.ExecutionGateInstanceRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.result.GateAskResult;
import ru.hgd.sdlc.application.execution.result.GateAskStreamEvent;
import ru.hgd.sdlc.application.execution.result.GateChatModelStateResult;
import ru.hgd.sdlc.application.execution.exception.CapacityUnavailableException;
import ru.hgd.sdlc.application.execution.support.RunWorkspacePaths;
import ru.hgd.sdlc.application.settings.SettingsService;
import ru.hgd.sdlc.application.shared.port.out.WorkspacePort;
import ru.hgd.sdlc.domain.assistant.AssistantChatMessageEntity;
import ru.hgd.sdlc.domain.assistant.AssistantConversationEntity;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.execution.GateInstanceEntity;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.NodeExecutionStatus;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.shared.UnprocessableEntityException;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

class GateAskServiceTest {

    @Test
    void askUsesLatestUpstreamAiSessionAndPersistsMessages() {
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

        GateAskResult result = fixture.service().ask(gateId, "What changed?", null, "o4-mini");

        Assertions.assertEquals("answer", result.answer());
        ArgumentCaptor<AcpRuntimePort.AskTurnRequest> requestCaptor =
                ArgumentCaptor.forClass(AcpRuntimePort.AskTurnRequest.class);
        Mockito.verify(fixture.acpRuntimePort).executeAskTurn(requestCaptor.capture(), Mockito.any());
        Assertions.assertEquals("session-1", requestCaptor.getValue().sessionId());
        Assertions.assertEquals("o4-mini", requestCaptor.getValue().requestedModel());
        Assertions.assertEquals("codex", requestCaptor.getValue().codingAgent());
        ArgumentCaptor<AssistantChatMessageEntity> messageCaptor = ArgumentCaptor.forClass(AssistantChatMessageEntity.class);
        Mockito.verify(fixture.assistantChatMessageRepository, Mockito.times(2)).save(messageCaptor.capture());
        Assertions.assertEquals("user", messageCaptor.getAllValues().get(0).getRole());
        Assertions.assertEquals("What changed?", messageCaptor.getAllValues().get(0).getContent());
        Assertions.assertNotNull(messageCaptor.getAllValues().get(0).getConversationId());
        Assertions.assertEquals("agent", messageCaptor.getAllValues().get(1).getRole());
        Assertions.assertEquals("answer", messageCaptor.getAllValues().get(1).getContent());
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

        GateChatModelStateResult result = fixture.service().getChatModelState(gateId);

        Assertions.assertEquals("acp-gpt", result.currentModelId());
        Assertions.assertEquals("ACP GPT", result.availableModels().get(0).name());
        ArgumentCaptor<AcpRuntimePort.SessionModelsRequest> requestCaptor =
                ArgumentCaptor.forClass(AcpRuntimePort.SessionModelsRequest.class);
        Mockito.verify(fixture.acpRuntimePort).loadSessionModels(requestCaptor.capture());
        Assertions.assertEquals("session-1", requestCaptor.getValue().sessionId());
        Assertions.assertEquals("codex", requestCaptor.getValue().codingAgent());
    }

    @Test
    void getChatModelStateReturnsSuccessfulAiSessionsAndDefaultsToLatest() {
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

        GateChatModelStateResult result = fixture.service().getChatModelState(gateId, null);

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

        GateAskResult result = fixture.service().ask(
                gateId,
                "Which session?",
                null,
                "o4-mini",
                "a5f73570-a5a2-4374-97d9-c45c9437f53b"
        );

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

        GateAskResult result = fixture.service().ask(gateId, "Please edit src/a.js", null);

        Assertions.assertEquals(
                "Ask agent cannot modify files from this chat. Use Request Rework or Human Takeover to change files.",
                result.answer()
        );
        ArgumentCaptor<AssistantChatMessageEntity> messageCaptor = ArgumentCaptor.forClass(AssistantChatMessageEntity.class);
        Mockito.verify(fixture.assistantChatMessageRepository, Mockito.times(2)).save(messageCaptor.capture());
        Assertions.assertEquals("agent", messageCaptor.getAllValues().get(1).getRole());
        Assertions.assertEquals(result.answer(), messageCaptor.getAllValues().get(1).getContent());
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
                () -> fixture.service().ask(gateId, "Question", null, null, "foreign-session")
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

        fixture.service().streamAsk(
                gateId,
                "Question",
                null,
                null,
                null,
                event -> {
                    throw new RuntimeException(new IOException("broken pipe"));
                }
        );

        ArgumentCaptor<AcpRuntimePort.CancelTurnRequest> cancelCaptor =
                ArgumentCaptor.forClass(AcpRuntimePort.CancelTurnRequest.class);
        Mockito.verify(fixture.acpRuntimePort).cancelTurn(cancelCaptor.capture());
        Assertions.assertEquals(runId, cancelCaptor.getValue().run().getId());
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
                () -> fixture.service().ask(gateId, "Question", null)
        );

        Assertions.assertEquals("ACP_CAPACITY_UNAVAILABLE", ex.getErrorCode());
        ArgumentCaptor<AssistantChatMessageEntity> messageCaptor = ArgumentCaptor.forClass(AssistantChatMessageEntity.class);
        Mockito.verify(fixture.assistantChatMessageRepository, Mockito.times(1)).save(messageCaptor.capture());
        Assertions.assertNotNull(messageCaptor.getValue().getConversationId());
        Assertions.assertEquals("user", messageCaptor.getValue().getRole());
        Assertions.assertEquals("Question", messageCaptor.getValue().getContent());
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

        fixture.service().streamAsk(gateId, "Question", null, null, events::add);

        Assertions.assertEquals(1, events.size());
        Assertions.assertEquals("capacity", events.get(0).type());
        ArgumentCaptor<AssistantChatMessageEntity> messageCaptor = ArgumentCaptor.forClass(AssistantChatMessageEntity.class);
        Mockito.verify(fixture.assistantChatMessageRepository, Mockito.times(1)).save(messageCaptor.capture());
        Assertions.assertNotNull(messageCaptor.getValue().getConversationId());
        Assertions.assertEquals("user", messageCaptor.getValue().getRole());
        Assertions.assertEquals("Question", messageCaptor.getValue().getContent());
    }

    private TestFixture fixture(UUID gateId, UUID runId, UUID gateExecutionId) {
        ExecutionGateInstanceRepository gateRepository = Mockito.mock(ExecutionGateInstanceRepository.class);
        ExecutionNodeExecutionRepository nodeExecutionRepository = Mockito.mock(ExecutionNodeExecutionRepository.class);
        ExecutionRunRepository runRepository = Mockito.mock(ExecutionRunRepository.class);
        AssistantConversationRepository conversationRepository = Mockito.mock(AssistantConversationRepository.class);
        AssistantChatMessageRepository assistantChatMessageRepository = Mockito.mock(AssistantChatMessageRepository.class);
        UserRepository userRepository = Mockito.mock(UserRepository.class);
        AcpRuntimePort acpRuntimePort = Mockito.mock(AcpRuntimePort.class);
        WorkspacePort workspacePort = Mockito.mock(WorkspacePort.class);
        SettingsService settingsService = Mockito.mock(SettingsService.class);
        RunWorkspacePaths runWorkspacePaths = Mockito.mock(RunWorkspacePaths.class);
        GateAskService service = new GateAskService(
                gateRepository,
                nodeExecutionRepository,
                runRepository,
                conversationRepository,
                assistantChatMessageRepository,
                userRepository,
                acpRuntimePort,
                workspacePort,
                settingsService,
                new ObjectMapper(),
                runWorkspacePaths,
                new ByteArrayResource("Instruction: {NODE_INSTRUCTION}\nQuestion: {QUESTION}".getBytes()),
                new ByteArrayResource("Вопрос: {QUESTION}".getBytes())
        );
        GateInstanceEntity gate = GateInstanceEntity.builder()
                .id(gateId)
                .runId(runId)
                .nodeExecutionId(gateExecutionId)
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
                .workspaceRoot("/tmp/run-" + runId)
                .build();
        User owner = Mockito.mock(User.class);
        Mockito.when(owner.getId()).thenReturn(UUID.randomUUID());
        Mockito.when(gateRepository.findById(gateId)).thenReturn(Optional.of(gate));
        Mockito.when(nodeExecutionRepository.findById(gateExecutionId)).thenReturn(Optional.of(gateExecution));
        Mockito.when(nodeExecutionRepository.findByRunIdOrderByStartedAtAsc(runId))
                .thenReturn(List.of(aiExecution, gateExecution));
        Mockito.when(runRepository.findById(runId)).thenReturn(Optional.of(run));
        Mockito.when(runWorkspacePaths.resolveRunWorkspaceRoot(run)).thenReturn(Path.of("/tmp/run-" + runId));
        Mockito.when(settingsService.getPromptLanguage()).thenReturn("en");
        // Gate conversation (lazy create): no prior conversation, save returns the entity with its generated id.
        Mockito.when(conversationRepository.findByGateId(gateId)).thenReturn(Optional.empty());
        Mockito.when(conversationRepository.save(Mockito.any(AssistantConversationEntity.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));
        Mockito.when(conversationRepository.findById(Mockito.any(UUID.class)))
                .thenAnswer(invocation -> Optional.of(AssistantConversationEntity.builder()
                        .id(invocation.getArgument(0))
                        .ownerUserId(UUID.randomUUID())
                        .gateId(gateId)
                        .title("Gate chat")
                        .createdAt(Instant.now())
                        .updatedAt(Instant.now())
                        .build()));
        Mockito.when(userRepository.findAllByOrderByCreatedAtAsc()).thenReturn(List.of(owner));
        Mockito.when(assistantChatMessageRepository.findByConversationIdOrderByCreatedAtAsc(Mockito.any(UUID.class)))
                .thenReturn(List.of());
        return new TestFixture(
                service,
                gateExecution,
                nodeExecutionRepository,
                assistantChatMessageRepository,
                acpRuntimePort
        );
    }

    private record TestFixture(
            GateAskService service,
            NodeExecutionEntity gateExecution,
            ExecutionNodeExecutionRepository nodeExecutionRepository,
            AssistantChatMessageRepository assistantChatMessageRepository,
            AcpRuntimePort acpRuntimePort
    ) {
    }
}
