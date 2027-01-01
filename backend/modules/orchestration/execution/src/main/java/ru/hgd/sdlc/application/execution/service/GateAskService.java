package ru.hgd.sdlc.application.execution.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Lazy;
import org.springframework.core.io.Resource;
import org.springframework.stereotype.Service;
import ru.hgd.sdlc.application.auth.port.in.UserIdentityQueries;
import ru.hgd.sdlc.application.authz.port.in.RunAccess;
import ru.hgd.sdlc.application.catalog.workflow.result.FlowModel;
import ru.hgd.sdlc.application.catalog.workflow.result.NodeModel;
import ru.hgd.sdlc.application.execution.acp.AcpSessionModels;
import ru.hgd.sdlc.application.execution.acp.AcpTurnListener;
import ru.hgd.sdlc.application.execution.acp.AcpTurnPolicy;
import ru.hgd.sdlc.application.execution.command.GateAskCommand;
import ru.hgd.sdlc.application.execution.exception.AcpClientErrors;
import ru.hgd.sdlc.application.execution.exception.AcpProcessLimitReachedException;
import ru.hgd.sdlc.application.execution.exception.AcpRuntimeException;
import ru.hgd.sdlc.application.execution.exception.CapacityUnavailableException;
import ru.hgd.sdlc.application.execution.exception.RunWorkerUnavailableException;
import ru.hgd.sdlc.application.execution.port.in.GateAssistantMutationAccess;
import ru.hgd.sdlc.application.execution.port.out.ExecutionGateInstanceRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.port.out.GateChatStore;
import ru.hgd.sdlc.application.execution.port.out.GateConversationAcp;
import ru.hgd.sdlc.application.execution.result.GateAskResult;
import ru.hgd.sdlc.application.execution.result.GateAskStreamEvent;
import ru.hgd.sdlc.application.execution.result.GateChatModelInfoResult;
import ru.hgd.sdlc.application.execution.result.GateChatModelStateResult;
import ru.hgd.sdlc.application.execution.result.GatePromptPreview;
import ru.hgd.sdlc.application.settings.port.out.GateAskSettings;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.execution.GateInstanceEntity;
import ru.hgd.sdlc.domain.execution.GateKind;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.ForbiddenException;
import ru.hgd.sdlc.domain.shared.NotFoundException;
import ru.hgd.sdlc.domain.shared.UnprocessableEntityException;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.shared.util.TextUtil;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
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
    private final GateChatStore gateChatStore;
    private final UserIdentityQueries userRepository;
    private final GateAskSettings settingsService;
    private final ObjectMapper objectMapper;
    private final String enTemplate;
    private final String ruTemplate;
    private final GateConversationAcp acp;
    private final WorkerRegistrationSession registration;
    private final RunAccess authorizationService;
    private final GateAssistantMutationAccess gateReviews;

    public GateAskService(
            ExecutionGateInstanceRepository gateInstanceRepository,
            ExecutionNodeExecutionRepository nodeExecutionRepository,
            ExecutionRunRepository runRepository,
            GateChatStore gateChatStore,
            UserIdentityQueries userRepository,
            GateConversationAcp acp,
            WorkerRegistrationSession registration,
            RunAccess authorizationService,
            @Lazy GateAssistantMutationAccess gateReviews,
            @Lazy GateAskSettings settingsService,
            ObjectMapper objectMapper,
            @Value("classpath:runtime/ask-prompt-template.en.md") Resource enTemplateResource,
            @Value("classpath:runtime/ask-prompt-template.ru.md") Resource ruTemplateResource
    ) {
        this.gateInstanceRepository = gateInstanceRepository;
        this.nodeExecutionRepository = nodeExecutionRepository;
        this.runRepository = runRepository;
        this.gateChatStore = gateChatStore;
        this.userRepository = userRepository;
        this.acp = acp;
        this.registration = registration;
        this.authorizationService = authorizationService;
        this.gateReviews = gateReviews;
        this.settingsService = settingsService;
        this.objectMapper = objectMapper;
        this.enTemplate = readResource(enTemplateResource);
        this.ruTemplate = readResource(ruTemplateResource);
    }

    public GateAskResult ask(UUID runId, UUID gateId, GateAskCommand command, String authorization, User actor) {
        return execute(runId, gateId, command, actor, event -> {}, true);
    }

    public void streamAsk(UUID runId, UUID gateId, GateAskCommand command, String authorization, User actor,
            Consumer<GateAskStreamEvent> events) {
        execute(runId, gateId, command, actor, events, false);
    }

    public GatePromptPreview preview(UUID runId, UUID gateId, GateAskCommand command, User actor) {
        var gate = requireGate(runId, gateId, actor, true);
        return new GatePromptPreview(buildPrompt(requireRun(runId), gate, command));
    }

    public GateChatModelStateResult getChatModelState(UUID runId, UUID gateId, User actor) {
        requireGate(runId, gateId, actor, false);
        var id = gateChatStore.findBoundConversationId(gateId, runId,
                requireLocalGateWorker().identity().workerId(), actor.getId());
        AcpSessionModels models = acp.models(id.orElse(null));
        return new GateChatModelStateResult(models.availableModels().stream()
                .map(model -> new GateChatModelInfoResult(model.modelId(), model.name(), model.description())).toList(),
                models.currentModelId());
    }

    private GateInstanceEntity requireGate(UUID runId, UUID gateId, User actor, boolean mutation) {
        authorizationService.requireAuthenticated(actor, "Authentication is required for Gate Ask");
        var gate = gateInstanceRepository.findById(gateId)
                .filter(row -> runId.equals(row.getRunId()))
                .orElseThrow(() -> new NotFoundException("Gate not found: " + gateId));
        if (gate.getGateKind() == GateKind.AI_CLARIFICATION) {
            throw new UnprocessableEntityException("Ask Agent is unavailable for AI clarification gates");
        }
        authorizationService.requireGateRespond(gateId, actor);
        if (mutation) {
            if (gate.getClosedAt() != null || !RunReadQueryService.OPEN_GATE_STATUSES.contains(gate.getStatus())) {
                throw new ConflictException("This gate is closed");
            }
            gateReviews.requireAssistantMutationAccess(gateId, actor);
        }
        return gate;
    }

    private RunEntity requireRun(UUID runId) {
        return runRepository.findById(runId).orElseThrow(() -> new NotFoundException("Run not found: " + runId));
    }

    private GateAskResult execute(UUID runId, UUID gateId, GateAskCommand command, User actor,
            Consumer<GateAskStreamEvent> events, boolean throwOnError) {
        var gate = requireGate(runId, gateId, actor, true);
        var run = requireRun(runId);
        String question = command.question();
        String key = TextUtil.trimToNull(command.idempotencyKey());
        if (question == null || question.isBlank() || (key != null && key.length() > 120)) {
            throw new ValidationException("Invalid Gate question or idempotency key");
        }
        String prompt = buildPrompt(run, gate, command);
        var local = requireLocalGateWorker();
        UUID id = gateChatStore.resolveOwnedConversation(local.identity(), run, gate, actor.getId(), () -> {
            var current = userRepository.findById(actor.getId()).filter(User::isEnabled)
                    .orElseThrow(() -> new ForbiddenException("The Gate user is no longer available"));
            authorizationService.requireGateRespond(gateId, current);
            gateReviews.requireAssistantMutationAccess(gateId, current);
        });
        if (command.conversationId() != null && !id.equals(command.conversationId())) {
            throw new ConflictException("The Gate chat changed");
        }
        var replay = gateChatStore.acceptQuestion(id, actor.getId(), question, key);
        if (replay.isPresent()) {
            emit(events, new GateAskStreamEvent("message", replay.get()));
            emit(events, new GateAskStreamEvent("done", Map.of("stop_reason", "end_turn")));
            return new GateAskResult(replay.get());
        }
        StringBuilder answer = new StringBuilder();
        AcpTurnListener listener = new StreamingAskTurnListener(event -> {
            try {
                emit(events, event);
            } catch (RuntimeException failure) {
                if (isStreamWriteFailure(failure)) acp.cancel(id);
                throw failure;
            }
        }, answer);
        String stopReason;
        try {
            stopReason = acp.prompt(id, prompt, command.model(), listener);
        } catch (AcpProcessLimitReachedException ex) {
            Map<String, Object> details = ex.getDetails();
            emit(events, new GateAskStreamEvent("capacity", Map.of(
                    "error_code", CapacityUnavailableException.ERROR_CODE,
                    "message", ex.getMessage(), "details", details, "retry_after_seconds", 10)));
            if (throwOnError) throw new CapacityUnavailableException(ex.getMessage(), details);
            return new GateAskResult(ex.getMessage());
        } catch (RuntimeException ex) {
            boolean disconnected = isStreamWriteFailure(ex) || ex instanceof AcpRuntimeException failure
                    && "ACP_CLIENT_GONE".equals(failure.getErrorCode());
            String message = disconnected ? "Ask agent stream write failed" : AcpClientErrors.safeErrorMessage(ex);
            String partial = TextUtil.trimToNull(answer.toString());
            String persisted = partial == null ? message : partial + "\n\n" + message;
            gateChatStore.recordAnswer(id, persisted, key, true);
            if (!disconnected) {
                emit(events, new GateAskStreamEvent("error", Map.of(
                        "code", AcpClientErrors.errorCode(ex), "message", message)));
            }
            if (throwOnError) {
                if (ex instanceof AcpRuntimeException) throw AcpClientErrors.rewrapForClient(ex);
                if (ex instanceof ConflictException) throw ex;
                throw new UnprocessableEntityException(message);
            }
            return new GateAskResult(persisted);
        }
        String text = TextUtil.trimToNull(answer.toString());
        String finalAnswer = text == null ? EMPTY_ASK_AGENT_RESPONSE : text;
        gateChatStore.recordAnswer(id, finalAnswer, key, false);
        emit(events, new GateAskStreamEvent("done", Map.of("stop_reason", stopReason == null ? "end_turn" : stopReason)));
        return new GateAskResult(finalAnswer);
    }

    private WorkerRegistrationSession requireLocalGateWorker() {
        if (!registration.acceptsWork()) {
            throw new RunWorkerUnavailableException("The assigned Gate worker is unavailable");
        }
        return registration;
    }

    private static final java.util.regex.Pattern PLACEHOLDER = java.util.regex.Pattern.compile(
            "[{](WORKSPACE_ACCESS|NODE_INSTRUCTION|QUESTION|SELECTED_DIFF_SECTION)[}]");

    private String buildPrompt(RunEntity run, GateInstanceEntity gate, GateAskCommand command) {
        var execution = nodeExecutionRepository.findById(gate.getNodeExecutionId())
                .filter(row -> run.getId().equals(row.getRunId()) && gate.getNodeId().equals(row.getNodeId()))
                .orElseThrow(() -> new NotFoundException("Gate attempt not found"));
        boolean russian = "ru".equals(settingsService.getPromptLanguage());
        String workspace = russian ? "Используй приведённый контекст. Файлы запуска недоступны."
                : "Use the supplied context. The Run files are unavailable.";
        var values = Map.of("WORKSPACE_ACCESS", workspace,
                "NODE_INSTRUCTION", resolveNodeInstruction(run, execution.getNodeId()),
                "QUESTION", command.question() == null ? "" : command.question(),
                "SELECTED_DIFF_SECTION", buildSelectedDiffSection(command.selectedDiff(), russian));
        // A placeholder in the user's text or in a diff must remain literal.
        String prompt = PLACEHOLDER.matcher(russian ? ruTemplate : enTemplate)
                .replaceAll(match -> java.util.regex.Matcher.quoteReplacement(values.get(match.group(1))));
        return acp.mask(prompt);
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

    private String readResource(Resource resource) {
        try (var stream = resource.getInputStream()) {
            return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException ex) {
            throw new IllegalStateException("Failed to load ask prompt template: " + resource.getFilename(), ex);
        }
    }

    private void emit(Consumer<GateAskStreamEvent> consumer, GateAskStreamEvent event) {
        if (consumer != null) {
            consumer.accept(event);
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
