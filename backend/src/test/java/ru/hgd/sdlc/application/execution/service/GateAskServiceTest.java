package ru.hgd.sdlc.application.execution.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import org.springframework.core.io.ByteArrayResource;
import ru.hgd.sdlc.application.execution.acp.AcpModelInfo;
import ru.hgd.sdlc.application.execution.acp.AcpModelSelection;
import ru.hgd.sdlc.application.execution.acp.AcpSessionModels;
import ru.hgd.sdlc.application.execution.acp.AcpTurnResult;
import ru.hgd.sdlc.application.execution.port.out.AcpRuntimePort;
import ru.hgd.sdlc.application.execution.port.out.ExecutionGateChatMessageRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionGateInstanceRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.result.GateAskResult;
import ru.hgd.sdlc.application.execution.result.GateChatModelStateResult;
import ru.hgd.sdlc.application.execution.support.RunWorkspacePaths;
import ru.hgd.sdlc.application.settings.SettingsService;
import ru.hgd.sdlc.application.shared.port.out.WorkspacePort;
import ru.hgd.sdlc.domain.execution.GateChatMessageEntity;
import ru.hgd.sdlc.domain.execution.GateInstanceEntity;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.NodeExecutionStatus;
import ru.hgd.sdlc.domain.execution.RunEntity;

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
        ExecutionGateInstanceRepository gateRepository = Mockito.mock(ExecutionGateInstanceRepository.class);
        ExecutionNodeExecutionRepository nodeExecutionRepository = Mockito.mock(ExecutionNodeExecutionRepository.class);
        ExecutionRunRepository runRepository = Mockito.mock(ExecutionRunRepository.class);
        ExecutionGateChatMessageRepository chatRepository = Mockito.mock(ExecutionGateChatMessageRepository.class);
        AcpRuntimePort acpRuntimePort = Mockito.mock(AcpRuntimePort.class);
        WorkspacePort workspacePort = Mockito.mock(WorkspacePort.class);
        SettingsService settingsService = Mockito.mock(SettingsService.class);
        RunWorkspacePaths runWorkspacePaths = Mockito.mock(RunWorkspacePaths.class);
        GateAskService service = new GateAskService(
                gateRepository,
                nodeExecutionRepository,
                runRepository,
                chatRepository,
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
                .status(NodeExecutionStatus.SUCCEEDED)
                .startedAt(Instant.parse("2026-07-15T00:01:00Z"))
                .build();
        RunEntity run = RunEntity.builder()
                .id(runId)
                .flowSnapshotJson("""
                        {"coding_agent":"codex","nodes":[{"id":"review","node_kind":"human_approval","instruction":"Review it"}]}
                        """)
                .workspaceRoot("/tmp/run-" + runId)
                .build();
        Mockito.when(gateRepository.findById(gateId)).thenReturn(Optional.of(gate));
        Mockito.when(nodeExecutionRepository.findById(gateExecutionId)).thenReturn(Optional.of(gateExecution));
        Mockito.when(nodeExecutionRepository.findByRunIdOrderByStartedAtAsc(runId))
                .thenReturn(List.of(aiExecution, gateExecution));
        Mockito.when(runRepository.findById(runId)).thenReturn(Optional.of(run));
        Mockito.when(chatRepository.findByGateIdOrderByCreatedAtAsc(gateId)).thenReturn(List.of());
        Mockito.when(settingsService.getPromptLanguage()).thenReturn("en");
        Mockito.when(runWorkspacePaths.resolveRunWorkspaceRoot(run)).thenReturn(Path.of("/tmp/run-" + runId));
        Mockito.when(acpRuntimePort.executeAskTurn(Mockito.any(), Mockito.any())).thenAnswer(invocation -> {
            ru.hgd.sdlc.application.execution.acp.AcpTurnListener listener = invocation.getArgument(1);
            listener.onMessage("answer");
            return new AcpTurnResult(
                    "session-1",
                    new AcpModelSelection("o4-mini", "o4-mini", "requested"),
                    "end_turn",
                    "answer"
            );
        });

        GateAskResult result = service.ask(gateId, "What changed?", null, "o4-mini");

        Assertions.assertEquals("answer", result.answer());
        ArgumentCaptor<AcpRuntimePort.AskTurnRequest> requestCaptor =
                ArgumentCaptor.forClass(AcpRuntimePort.AskTurnRequest.class);
        Mockito.verify(acpRuntimePort).executeAskTurn(requestCaptor.capture(), Mockito.any());
        Assertions.assertEquals("session-1", requestCaptor.getValue().sessionId());
        Assertions.assertEquals("o4-mini", requestCaptor.getValue().requestedModel());
        Assertions.assertEquals("codex", requestCaptor.getValue().codingAgent());
        ArgumentCaptor<GateChatMessageEntity> messageCaptor = ArgumentCaptor.forClass(GateChatMessageEntity.class);
        Mockito.verify(chatRepository, Mockito.times(2)).save(messageCaptor.capture());
        Assertions.assertEquals("user", messageCaptor.getAllValues().get(0).getRole());
        Assertions.assertEquals("What changed?", messageCaptor.getAllValues().get(0).getContent());
        Assertions.assertEquals("agent", messageCaptor.getAllValues().get(1).getRole());
        Assertions.assertEquals("answer", messageCaptor.getAllValues().get(1).getContent());
    }

    @Test
    void getChatModelStateLoadsModelsFromUpstreamAcpSession() {
        UUID gateId = UUID.randomUUID();
        UUID runId = UUID.randomUUID();
        UUID gateExecutionId = UUID.randomUUID();
        ExecutionGateInstanceRepository gateRepository = Mockito.mock(ExecutionGateInstanceRepository.class);
        ExecutionNodeExecutionRepository nodeExecutionRepository = Mockito.mock(ExecutionNodeExecutionRepository.class);
        ExecutionRunRepository runRepository = Mockito.mock(ExecutionRunRepository.class);
        ExecutionGateChatMessageRepository chatRepository = Mockito.mock(ExecutionGateChatMessageRepository.class);
        AcpRuntimePort acpRuntimePort = Mockito.mock(AcpRuntimePort.class);
        WorkspacePort workspacePort = Mockito.mock(WorkspacePort.class);
        SettingsService settingsService = Mockito.mock(SettingsService.class);
        RunWorkspacePaths runWorkspacePaths = Mockito.mock(RunWorkspacePaths.class);
        GateAskService service = new GateAskService(
                gateRepository,
                nodeExecutionRepository,
                runRepository,
                chatRepository,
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
                .status(NodeExecutionStatus.SUCCEEDED)
                .startedAt(Instant.parse("2026-07-15T00:01:00Z"))
                .build();
        RunEntity run = RunEntity.builder()
                .id(runId)
                .flowSnapshotJson("""
                        {"coding_agent":"codex","nodes":[{"id":"review","node_kind":"human_approval","instruction":"Review it"}]}
                        """)
                .workspaceRoot("/tmp/run-" + runId)
                .build();
        Mockito.when(gateRepository.findById(gateId)).thenReturn(Optional.of(gate));
        Mockito.when(nodeExecutionRepository.findById(gateExecutionId)).thenReturn(Optional.of(gateExecution));
        Mockito.when(nodeExecutionRepository.findByRunIdOrderByStartedAtAsc(runId))
                .thenReturn(List.of(aiExecution, gateExecution));
        Mockito.when(runRepository.findById(runId)).thenReturn(Optional.of(run));
        Mockito.when(runWorkspacePaths.resolveRunWorkspaceRoot(run)).thenReturn(Path.of("/tmp/run-" + runId));
        Mockito.when(acpRuntimePort.loadSessionModels(Mockito.any())).thenReturn(new AcpSessionModels(
                List.of(new AcpModelInfo("acp-gpt", "ACP GPT", "reported by runtime")),
                "acp-gpt"
        ));

        GateChatModelStateResult result = service.getChatModelState(gateId);

        Assertions.assertEquals("acp-gpt", result.currentModelId());
        Assertions.assertEquals("ACP GPT", result.availableModels().get(0).name());
        ArgumentCaptor<AcpRuntimePort.SessionModelsRequest> requestCaptor =
                ArgumentCaptor.forClass(AcpRuntimePort.SessionModelsRequest.class);
        Mockito.verify(acpRuntimePort).loadSessionModels(requestCaptor.capture());
        Assertions.assertEquals("session-1", requestCaptor.getValue().sessionId());
        Assertions.assertEquals("codex", requestCaptor.getValue().codingAgent());
    }
}
