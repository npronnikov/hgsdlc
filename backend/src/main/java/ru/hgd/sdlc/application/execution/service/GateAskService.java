package ru.hgd.sdlc.application.execution.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Lazy;
import org.springframework.core.io.Resource;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.execution.acp.AcpTurnListener;
import ru.hgd.sdlc.application.execution.acp.AcpTurnPolicy;
import ru.hgd.sdlc.application.execution.acp.AcpTurnResult;
import ru.hgd.sdlc.application.execution.exception.AcpRuntimeException;
import ru.hgd.sdlc.application.assistant.port.out.AssistantChatMessageRepository;
import ru.hgd.sdlc.application.assistant.port.out.AssistantConversationRepository;
import ru.hgd.sdlc.application.auth.port.out.UserRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionGateInstanceRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.port.out.AcpRuntimePort;
import ru.hgd.sdlc.application.execution.result.GateAskResult;
import ru.hgd.sdlc.application.execution.result.GateAskStreamEvent;
import ru.hgd.sdlc.application.execution.result.GateChatModelInfoResult;
import ru.hgd.sdlc.application.execution.result.GateChatModelStateResult;
import ru.hgd.sdlc.application.execution.result.GateChatSessionInfoResult;
import ru.hgd.sdlc.application.execution.exception.AcpProcessLimitReachedException;
import ru.hgd.sdlc.application.execution.exception.CapacityUnavailableException;
import ru.hgd.sdlc.application.execution.support.RunWorkspacePaths;
import ru.hgd.sdlc.application.settings.SettingsService;
import ru.hgd.sdlc.application.shared.port.out.WorkspacePort;
import ru.hgd.sdlc.application.catalog.workflow.result.FlowModel;
import ru.hgd.sdlc.application.catalog.workflow.result.NodeModel;
import ru.hgd.sdlc.domain.catalog.workflow.NodeKind;
import ru.hgd.sdlc.domain.assistant.AssistantChatMessageEntity;
import ru.hgd.sdlc.domain.assistant.AssistantConversationEntity;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.execution.GateInstanceEntity;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.NodeExecutionStatus;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.shared.NotFoundException;
import ru.hgd.sdlc.domain.shared.UnprocessableEntityException;
import ru.hgd.sdlc.domain.shared.util.TextUtil;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;

@Service
public class GateAskService {

    private static final Logger log = LoggerFactory.getLogger(GateAskService.class);
    private static final String EMPTY_ASK_AGENT_RESPONSE = "Ask agent cannot modify files from this chat. "
            + "Use Request Rework or Human Takeover to change files.";

    private final ExecutionGateInstanceRepository gateInstanceRepository;
    private final ExecutionNodeExecutionRepository nodeExecutionRepository;
    private final ExecutionRunRepository runRepository;
    private final AssistantConversationRepository conversationRepository;
    private final AssistantChatMessageRepository assistantChatMessageRepository;
    private final UserRepository userRepository;
    private final AcpRuntimePort acpRuntimePort;
    private final WorkspacePort workspacePort;
    private final SettingsService settingsService;
    private final ObjectMapper objectMapper;
    private final RunWorkspacePaths runWorkspacePaths;
    private final String enTemplate;
    private final String ruTemplate;

    public GateAskService(
            ExecutionGateInstanceRepository gateInstanceRepository,
            ExecutionNodeExecutionRepository nodeExecutionRepository,
            ExecutionRunRepository runRepository,
            AssistantConversationRepository conversationRepository,
            AssistantChatMessageRepository assistantChatMessageRepository,
            UserRepository userRepository,
            AcpRuntimePort acpRuntimePort,
            WorkspacePort workspacePort,
            @Lazy SettingsService settingsService,
            ObjectMapper objectMapper,
            RunWorkspacePaths runWorkspacePaths,
            @Value("classpath:runtime/ask-prompt-template.en.md") Resource enTemplateResource,
            @Value("classpath:runtime/ask-prompt-template.ru.md") Resource ruTemplateResource
    ) {
        this.gateInstanceRepository = gateInstanceRepository;
        this.nodeExecutionRepository = nodeExecutionRepository;
        this.runRepository = runRepository;
        this.conversationRepository = conversationRepository;
        this.assistantChatMessageRepository = assistantChatMessageRepository;
        this.userRepository = userRepository;
        this.acpRuntimePort = acpRuntimePort;
        this.workspacePort = workspacePort;
        this.settingsService = settingsService;
        this.objectMapper = objectMapper;
        this.runWorkspacePaths = runWorkspacePaths;
        this.enTemplate = readResource(enTemplateResource);
        this.ruTemplate = readResource(ruTemplateResource);
    }

    public GateAskResult ask(UUID gateId, String question, String selectedDiff) {
        return ask(gateId, question, selectedDiff, null, null);
    }

    public GateAskResult ask(UUID gateId, String question, String selectedDiff, String model) {
        return ask(gateId, question, selectedDiff, model, null);
    }

    public GateAskResult ask(UUID gateId, String question, String selectedDiff, String model, String sessionId) {
        return executeAsk(gateId, question, selectedDiff, model, sessionId, event -> {
        }, true);
    }

    public void streamAsk(
            UUID gateId,
            String question,
            String selectedDiff,
            String model,
            Consumer<GateAskStreamEvent> eventConsumer
    ) {
        streamAsk(gateId, question, selectedDiff, model, null, eventConsumer);
    }

    public void streamAsk(
            UUID gateId,
            String question,
            String selectedDiff,
            String model,
            String sessionId,
            Consumer<GateAskStreamEvent> eventConsumer
    ) {
        executeAsk(gateId, question, selectedDiff, model, sessionId, eventConsumer, false);
    }

    private GateAskResult executeAsk(
            UUID gateId,
            String question,
            String selectedDiff,
            String model,
            String selectedSessionId,
            Consumer<GateAskStreamEvent> eventConsumer,
            boolean throwOnError
    ) {
        AskSessionContext context = resolveAskSessionContext(gateId, selectedSessionId);
        NodeExecutionEntity gateExecution = context.gateExecution();
        RunEntity run = context.run();
        String sessionId = context.sessionId();

        UUID conversationId = resolveGateConversationId(gateId, run);
        List<AssistantChatMessageEntity> history =
                assistantChatMessageRepository.findByConversationIdOrderByCreatedAtAsc(conversationId);

        String nodeInstruction = resolveNodeInstruction(run, gateExecution.getNodeId());
        String prompt = buildPrompt(nodeInstruction, history, question, selectedDiff);

        Path askRoot = resolveAskRoot(run, gateId);
        UUID askId = UUID.randomUUID();
        Path promptPath = askRoot.resolve(askId + ".prompt.md");
        Path stdoutPath = askRoot.resolve(askId + ".stdout.log");
        Path stderrPath = askRoot.resolve(askId + ".stderr.log");

        try {
            workspacePort.createDirectories(askRoot);
            workspacePort.writeString(promptPath, prompt, StandardCharsets.UTF_8);
        } catch (IOException ex) {
            throw new UnprocessableEntityException("Failed to write ask prompt: " + ex.getMessage());
        }

        String codingAgent = resolveCodingAgent(run);
        Path runWorkspaceRoot = runWorkspacePaths.resolveRunWorkspaceRoot(run);
        StringBuilder answer = new StringBuilder();
        AcpTurnListener listener = new StreamingAskTurnListener(eventConsumer, answer);
        try {
            AcpTurnResult result = acpRuntimePort.executeAskTurn(new AcpRuntimePort.AskTurnRequest(
                    run,
                    gateId,
                    codingAgent,
                    runWorkspaceRoot,
                    prompt,
                    stdoutPath,
                    model,
                    sessionId
            ), listener);
            String finalAnswer = TextUtil.trimToNull(answer.toString());
            if (finalAnswer == null) {
                finalAnswer = TextUtil.trimToNull(result.text());
            }
            if (finalAnswer == null) {
                finalAnswer = EMPTY_ASK_AGENT_RESPONSE;
            }
            saveUserMessage(conversationId, question);
            saveAgentMessage(conversationId, finalAnswer);
            emit(eventConsumer, new GateAskStreamEvent("done", Map.of("stop_reason", result.stopReason())));
            return new GateAskResult(finalAnswer);
        } catch (AcpProcessLimitReachedException ex) {
            Map<String, Object> details = ex.getDetails();
            saveUserMessage(conversationId, question);
            emit(eventConsumer, new GateAskStreamEvent("capacity", Map.of(
                    "error_code", CapacityUnavailableException.ERROR_CODE,
                    "message", ex.getMessage(),
                    "details", details,
                    "retry_after_seconds", 10
            )));
            if (throwOnError) {
                throw new CapacityUnavailableException(ex.getMessage(), details);
            }
            return new GateAskResult(ex.getMessage());
        } catch (RuntimeException ex) {
            boolean streamWriteFailure = isStreamWriteFailure(ex);
            if (streamWriteFailure) {
                cancelAskTurn(run, gateId, codingAgent, runWorkspaceRoot, sessionId);
            }
            String message = streamWriteFailure
                    ? "Ask agent stream write failed: " + rootCauseMessage(ex)
                    : ex instanceof AcpRuntimeException
                    ? ex.getMessage()
                    : "Ask agent execution failed: " + ex.getMessage();
            saveUserMessage(conversationId, question);
            String persisted = persistAskError(conversationId, answer, message);
            if (!streamWriteFailure) {
                emit(eventConsumer, new GateAskStreamEvent("error", Map.of("message", message)));
            }
            if (throwOnError) {
                throw new UnprocessableEntityException(message);
            }
            return new GateAskResult(persisted);
        }
    }

    @Transactional
    public List<AssistantChatMessageEntity> getChatHistory(UUID gateId) {
        return conversationRepository.findByGateId(gateId)
                .map(conversation -> assistantChatMessageRepository.findByConversationIdOrderByCreatedAtAsc(conversation.getId()))
                .orElse(List.of());
    }

    public GateChatModelStateResult getChatModelState(UUID gateId) {
        return getChatModelState(gateId, null);
    }

    public GateChatModelStateResult getChatModelState(UUID gateId, String selectedSessionId) {
        AskSessionContext context = resolveAskSessionContext(gateId, selectedSessionId);
        List<NodeExecutionEntity> availableExecutions = findAvailableAiSessionExecutions(context.run());
        var models = acpRuntimePort.loadSessionModels(new AcpRuntimePort.SessionModelsRequest(
                context.run(),
                gateId,
                resolveCodingAgent(context.run()),
                runWorkspacePaths.resolveRunWorkspaceRoot(context.run()),
                context.sessionId()
        ));
        return new GateChatModelStateResult(
                models.availableModels().stream()
                        .map(model -> new GateChatModelInfoResult(
                                model.modelId(),
                                model.name(),
                                model.description()
                        ))
                        .toList(),
                models.currentModelId(),
                toSessionInfo(availableExecutions),
                context.sessionId()
        );
    }

    @Transactional
    protected void saveUserMessage(UUID conversationId, String question) {
        Instant now = Instant.now();
        assistantChatMessageRepository.save(AssistantChatMessageEntity.builder()
                .id(UUID.randomUUID())
                .conversationId(conversationId)
                .role("user")
                .content(question)
                .createdAt(now)
                .build());
        touchConversationUpdatedAt(conversationId);
    }

    @Transactional
    protected void saveAgentMessage(UUID conversationId, String answer) {
        Instant now = Instant.now();
        assistantChatMessageRepository.save(AssistantChatMessageEntity.builder()
                .id(UUID.randomUUID())
                .conversationId(conversationId)
                .role("agent")
                .content(answer)
                .createdAt(now)
                .build());
        touchConversationUpdatedAt(conversationId);
    }

    /**
     * Resolve the 1:1 assistant conversation backing this gate's chat thread
     * (creating it lazily on first ask). The owner is the run's creator
     * ({@code run.createdBy} username → User); access is governed by
     * gate-RBAC ({@code requireGateRespond}) at the controller, so ownership
     * is nominal — the fallback to the first user keeps {@code owner_user_id}
     * NOT-NULL for system-launched runs.
     */
    @Transactional
    protected UUID resolveGateConversationId(UUID gateId, RunEntity run) {
        UUID ownerUserId = userRepository.findByUsername(run.getCreatedBy())
                .map(User::getId)
                .orElseGet(() -> userRepository.findAllByOrderByCreatedAtAsc().stream()
                        .findFirst()
                        .map(User::getId)
                        .orElseThrow(() -> new IllegalStateException(
                                "No users exist to own a gate conversation for gate " + gateId)));
        return conversationRepository.findByGateId(gateId)
                .map(AssistantConversationEntity::getId)
                .orElseGet(() -> {
                    Instant now = Instant.now();
                    return conversationRepository.save(AssistantConversationEntity.builder()
                            .id(UUID.randomUUID())
                            .ownerUserId(ownerUserId)
                            .gateId(gateId)
                            .title("Gate chat")
                            .createdAt(now)
                            .updatedAt(now)
                            .build()).getId();
                });
    }

    private void touchConversationUpdatedAt(UUID conversationId) {
        conversationRepository.findById(conversationId).ifPresent(c -> {
            c.setUpdatedAt(Instant.now());
            conversationRepository.save(c);
        });
    }

    private String buildPrompt(
            String nodeInstruction,
            List<AssistantChatMessageEntity> history,
            String question,
            String selectedDiff
    ) {
        String lang = settingsService.getPromptLanguage();
        String template = "ru".equals(lang) ? ruTemplate : enTemplate;

        String chatHistorySection = buildChatHistorySection(history, "ru".equals(lang));
        String selectedDiffSection = buildSelectedDiffSection(selectedDiff, "ru".equals(lang));

        return template
                .replace("{NODE_INSTRUCTION}", nodeInstruction == null ? "" : nodeInstruction)
                .replace("{CHAT_HISTORY_SECTION}", chatHistorySection)
                .replace("{QUESTION}", question == null ? "" : question)
                .replace("{SELECTED_DIFF_SECTION}", selectedDiffSection);
    }

    private String buildChatHistorySection(List<AssistantChatMessageEntity> history, boolean russian) {
        if (history == null || history.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        sb.append(russian ? "## ИСТОРИЯ ДИАЛОГА\n" : "## CONVERSATION SO FAR\n");
        for (AssistantChatMessageEntity msg : history) {
            String roleLabel = "user".equals(msg.getRole())
                    ? (russian ? "Пользователь" : "User")
                    : (russian ? "Агент" : "Agent");
            sb.append(roleLabel).append(": ").append(msg.getContent()).append("\n\n");
        }
        sb.append("\n");
        return sb.toString();
    }

    private String buildSelectedDiffSection(String selectedDiff, boolean russian) {
        if (selectedDiff == null || selectedDiff.isBlank()) {
            return "";
        }
        String header = russian
                ? "## ВЫДЕЛЕННЫЙ ФРАГМЕНТ (пользователь спрашивает именно об этом)\n"
                : "## SELECTED CODE FRAGMENT (user is asking about this specifically)\n";
        return header + "```\n" + selectedDiff + "\n```\n\n";
    }

    private String resolveCodingAgent(RunEntity run) {
        try {
            FlowModel flowModel = objectMapper.readValue(run.getFlowSnapshotJson(), FlowModel.class);
            String agent = flowModel.getCodingAgent();
            if (agent != null && !agent.isBlank()) {
                return agent.trim().toLowerCase(java.util.Locale.ROOT);
            }
        } catch (JsonProcessingException ex) {
            log.warn("Failed to parse flow snapshot for coding agent resolution, run {}", run.getId());
        }
        return settingsService.getRuntimeCodingAgent();
    }

    private String resolveNodeInstruction(RunEntity run, String nodeId) {
        try {
            FlowModel flowModel = objectMapper.readValue(run.getFlowSnapshotJson(), FlowModel.class);
            if (flowModel.getNodes() == null) {
                return "";
            }
            return flowModel.getNodes().stream()
                    .filter(n -> nodeId != null && nodeId.equals(n.getId()))
                    .findFirst()
                    .map(NodeModel::getInstruction)
                    .orElse("");
        } catch (JsonProcessingException ex) {
            log.warn("Failed to parse flow snapshot for run {}", run.getId());
            return "";
        }
    }

    private Path resolveAskRoot(RunEntity run, UUID gateId) {
        Path runWorkspaceRoot = runWorkspacePaths.resolveRunWorkspaceRoot(run);
        return runWorkspaceRoot.resolve(".hgsdlc").resolve("ask").resolve(gateId.toString());
    }

    private String readResource(Resource resource) {
        try (var stream = resource.getInputStream()) {
            return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException ex) {
            throw new IllegalStateException("Failed to load ask prompt template: " + resource.getFilename(), ex);
        }
    }

    private List<NodeExecutionEntity> findAvailableAiSessionExecutions(RunEntity run) {
        return nodeExecutionRepository.findByRunIdOrderByStartedAtAsc(run.getId()).stream()
                .filter(execution -> NodeExecutionStatus.SUCCEEDED == execution.getStatus())
                .filter(execution -> NodeKind.AI.equals(execution.getNodeKind()))
                .filter(execution -> TextUtil.trimToNull(execution.getAgentSessionId()) != null)
                .toList();
    }

    private List<GateChatSessionInfoResult> toSessionInfo(List<NodeExecutionEntity> executions) {
        return executions.stream()
                .map(execution -> {
                    String sessionId = TextUtil.trimToNull(execution.getAgentSessionId());
                    String shortSessionId = sessionId == null || sessionId.length() <= 8
                            ? sessionId
                            : sessionId.substring(0, 8);
                    String label = execution.getNodeId()
                            + " · attempt " + execution.getAttemptNo()
                            + (shortSessionId == null ? "" : " · " + shortSessionId);
                    return new GateChatSessionInfoResult(
                            sessionId,
                            execution.getId(),
                            execution.getNodeId(),
                            execution.getAttemptNo(),
                            execution.getStartedAt(),
                            label
                    );
                })
                .toList();
    }

    private NodeExecutionEntity selectAvailableAiSessionExecution(
            List<NodeExecutionEntity> availableExecutions,
            String selectedSessionId
    ) {
        String requested = TextUtil.trimToNull(selectedSessionId);
        if (requested == null) {
            return availableExecutions.stream()
                    .reduce((ignored, latest) -> latest)
                    .orElseThrow(() -> new UnprocessableEntityException("Gate ask requires an upstream agent session"));
        }
        return availableExecutions.stream()
                .filter(execution -> requested.equals(TextUtil.trimToNull(execution.getAgentSessionId())))
                .findFirst()
                .orElseThrow(() -> new UnprocessableEntityException("Gate ask session is not available for this gate"));
    }

    private NodeExecutionEntity resolveUpstreamAgentExecution(
            RunEntity run,
            NodeExecutionEntity gateExecution,
            String selectedSessionId
    ) {
        String requested = TextUtil.trimToNull(selectedSessionId);
        if (requested == null && TextUtil.trimToNull(gateExecution.getAgentSessionId()) != null) {
            return gateExecution;
        }
        return selectAvailableAiSessionExecution(findAvailableAiSessionExecutions(run), selectedSessionId);
    }

    private AskSessionContext resolveAskSessionContext(UUID gateId, String selectedSessionId) {
        GateInstanceEntity gate = gateInstanceRepository.findById(gateId)
                .orElseThrow(() -> new NotFoundException("Gate not found: " + gateId));

        NodeExecutionEntity gateExecution = nodeExecutionRepository.findById(gate.getNodeExecutionId())
                .orElseThrow(() -> new NotFoundException("NodeExecution not found: " + gate.getNodeExecutionId()));

        RunEntity run = runRepository.findById(gate.getRunId())
                .orElseThrow(() -> new NotFoundException("Run not found: " + gate.getRunId()));

        NodeExecutionEntity upstreamExecution = resolveUpstreamAgentExecution(run, gateExecution, selectedSessionId);
        String sessionId = TextUtil.trimToNull(upstreamExecution.getAgentSessionId());
        if (sessionId == null) {
            throw new UnprocessableEntityException("Gate ask requires an upstream agent session");
        }
        return new AskSessionContext(gateExecution, run, sessionId);
    }

    private void emit(Consumer<GateAskStreamEvent> consumer, GateAskStreamEvent event) {
        if (consumer != null) {
            consumer.accept(event);
        }
    }

    private String persistAskError(UUID conversationId, StringBuilder answer, String message) {
        String partial = TextUtil.trimToNull(answer.toString());
        String persisted = partial == null ? message : partial + "\n\n" + message;
        saveAgentMessage(conversationId, persisted);
        return persisted;
    }

    private void cancelAskTurn(RunEntity run, UUID gateId, String codingAgent, Path runWorkspaceRoot, String sessionId) {
        try {
            acpRuntimePort.cancelTurn(new AcpRuntimePort.CancelTurnRequest(
                    run,
                    gateId,
                    codingAgent,
                    runWorkspaceRoot,
                    sessionId
            ));
        } catch (RuntimeException cancelEx) {
            log.warn("Failed to cancel ACP ask turn after stream write failure, run {}", run.getId(), cancelEx);
        }
    }

    private boolean isStreamWriteFailure(Throwable ex) {
        Throwable current = ex;
        while (current != null) {
            if (current instanceof IOException) {
                return true;
            }
            String className = current.getClass().getName();
            if (className.endsWith("ClientAbortException")) {
                return true;
            }
            current = current.getCause();
        }
        return false;
    }

    private String rootCauseMessage(Throwable ex) {
        Throwable current = ex;
        Throwable root = ex;
        while (current != null) {
            root = current;
            current = current.getCause();
        }
        return root.getMessage() == null ? ex.getMessage() : root.getMessage();
    }

    private record AskSessionContext(
            NodeExecutionEntity gateExecution,
            RunEntity run,
            String sessionId
    ) {
    }

    private final class StreamingAskTurnListener implements AcpTurnListener {
        private final Consumer<GateAskStreamEvent> eventConsumer;
        private final StringBuilder answer;

        private StreamingAskTurnListener(Consumer<GateAskStreamEvent> eventConsumer, StringBuilder answer) {
            this.eventConsumer = eventConsumer;
            this.answer = answer;
        }

        @Override
        public AcpTurnPolicy turnPolicy() {
            return AcpTurnPolicy.ASK_AGENT;
        }

        @Override
        public void onThought(String chunk) {
            emit(eventConsumer, new GateAskStreamEvent("thought", chunk == null ? "" : chunk));
        }

        @Override
        public void onMessage(String chunk) {
            String safeChunk = chunk == null ? "" : chunk;
            answer.append(safeChunk);
            emit(eventConsumer, new GateAskStreamEvent("message", safeChunk));
        }

        @Override
        public void onToolCall(String toolCallId, String title, String kind, String status) {
            emit(eventConsumer, new GateAskStreamEvent("tool_call", Map.of(
                    "tool_call_id", toolCallId == null ? "" : toolCallId,
                    "title", title == null ? "" : title,
                    "kind", kind == null ? "" : kind,
                    "status", status == null ? "" : status
            )));
        }

        @Override
        public void onToolCallUpdate(String toolCallId, String status) {
            emit(eventConsumer, new GateAskStreamEvent("tool_call_update", Map.of(
                    "tool_call_id", toolCallId == null ? "" : toolCallId,
                    "status", status == null ? "" : status
            )));
        }
    }
}
