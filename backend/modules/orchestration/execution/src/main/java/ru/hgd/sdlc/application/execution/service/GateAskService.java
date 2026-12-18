package ru.hgd.sdlc.application.execution.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Lazy;
import org.springframework.core.io.Resource;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.execution.acp.AcpSessionModels;
import ru.hgd.sdlc.application.execution.acp.AcpTurnListener;
import ru.hgd.sdlc.application.execution.acp.AcpTurnPolicy;
import ru.hgd.sdlc.application.execution.acp.AcpTurnResult;
import ru.hgd.sdlc.application.execution.command.GateAskCommand;
import ru.hgd.sdlc.application.execution.exception.AcpRuntimeException;
import ru.hgd.sdlc.application.auth.port.in.UserIdentityQueries;
import ru.hgd.sdlc.application.authz.port.in.RunAccess;
import ru.hgd.sdlc.application.execution.exception.RunWorkerUnavailableException;
import ru.hgd.sdlc.application.execution.port.in.GateAssistantMutationAccess;
import ru.hgd.sdlc.application.execution.port.out.AcpProcessLifecyclePort;
import ru.hgd.sdlc.application.execution.port.out.ExecutionGateInstanceRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.port.out.AcpRuntimePort;
import ru.hgd.sdlc.application.execution.support.AcpRuntimeSnapshots;
import ru.hgd.sdlc.application.execution.port.out.GateChatStore;
import ru.hgd.sdlc.application.execution.port.out.GateConversationAcp;
import ru.hgd.sdlc.application.execution.port.out.RunOwnerGateConversation;
import ru.hgd.sdlc.application.execution.result.GateAskResult;
import ru.hgd.sdlc.application.execution.result.GateAskStreamEvent;
import ru.hgd.sdlc.application.execution.result.GateChatMessageView;
import ru.hgd.sdlc.application.execution.result.GateChatModelInfoResult;
import ru.hgd.sdlc.application.execution.result.GateChatModelStateResult;
import ru.hgd.sdlc.application.execution.result.GateChatSessionInfoResult;
import ru.hgd.sdlc.application.execution.exception.AcpProcessLimitReachedException;
import ru.hgd.sdlc.application.execution.exception.CapacityUnavailableException;
import ru.hgd.sdlc.application.execution.support.RunWorkspacePaths;
import ru.hgd.sdlc.application.execution.support.WorkerExecutionMode;
import ru.hgd.sdlc.application.settings.port.out.GateAskSettings;
import ru.hgd.sdlc.application.shared.port.out.WorkspacePort;
import ru.hgd.sdlc.application.catalog.workflow.result.FlowModel;
import ru.hgd.sdlc.application.catalog.workflow.result.NodeModel;
import ru.hgd.sdlc.domain.catalog.workflow.NodeKind;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.execution.GateInstanceEntity;
import ru.hgd.sdlc.domain.execution.GateKind;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.NodeExecutionStatus;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.ForbiddenException;
import ru.hgd.sdlc.domain.shared.NotFoundException;
import ru.hgd.sdlc.domain.shared.UnprocessableEntityException;
import ru.hgd.sdlc.domain.shared.util.TextUtil;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Function;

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
    private final AcpProcessLifecyclePort acpProcesses;
    private final AcpRuntimePort acpRuntimePort;
    private final WorkspacePort workspacePort;
    private final GateAskSettings settingsService;
    private final ObjectMapper objectMapper;
    private final RunWorkspacePaths runWorkspacePaths;
    private final String enTemplate;
    private final String ruTemplate;

    private GateConversationAcp gateConversationAcp;
    private RunOwnerGateConversation ownerConversation;

    @Autowired
    void setGateConversationAcp(GateConversationAcp gateConversationAcp) {
        this.gateConversationAcp = gateConversationAcp;
    }
    private boolean ownedGateBinding;
    private ObjectProvider<WorkerRegistrationSession> registration;
    private RunAccess authorizationService;
    private GateAssistantMutationAccess gateReviews;
    private ObjectProvider<RunActivityRegistry> runActivities;
    private ObjectProvider<OwnedRunDispatcher> runDispatcher;

    @Autowired
    void configureOwnedGateBinding(@Value(WorkerExecutionMode.V2_EXPRESSION) boolean enabled,
            ObjectProvider<WorkerRegistrationSession> registration, RunAccess authorizationService,
            @Lazy GateAssistantMutationAccess gateReviews) {
        this.ownedGateBinding = enabled;
        this.registration = registration;
        this.authorizationService = authorizationService;
        this.gateReviews = gateReviews;
    }

    @Autowired
    void configureRunWorkspaceAdmission(ObjectProvider<RunActivityRegistry> activities,
            ObjectProvider<OwnedRunDispatcher> dispatcher) {
        this.runActivities = activities;
        this.runDispatcher = dispatcher;
    }

    @Autowired(required = false)
    void setOwnerConversation(RunOwnerGateConversation ownerConversation) {
        this.ownerConversation = ownerConversation;
    }

    public GateAskService(
            ExecutionGateInstanceRepository gateInstanceRepository,
            ExecutionNodeExecutionRepository nodeExecutionRepository,
            ExecutionRunRepository runRepository,
            GateChatStore gateChatStore,
            UserIdentityQueries userRepository,
            AcpProcessLifecyclePort acpProcesses,
            AcpRuntimePort acpRuntimePort,
            WorkspacePort workspacePort,
            @Lazy GateAskSettings settingsService,
            ObjectMapper objectMapper,
            RunWorkspacePaths runWorkspacePaths,
            @Value("classpath:runtime/ask-prompt-template.en.md") Resource enTemplateResource,
            @Value("classpath:runtime/ask-prompt-template.ru.md") Resource ruTemplateResource
    ) {
        this.gateInstanceRepository = gateInstanceRepository;
        this.nodeExecutionRepository = nodeExecutionRepository;
        this.runRepository = runRepository;
        this.gateChatStore = gateChatStore;
        this.userRepository = userRepository;
        this.acpProcesses = acpProcesses;
        this.acpRuntimePort = acpRuntimePort;
        this.workspacePort = workspacePort;
        this.settingsService = settingsService;
        this.objectMapper = objectMapper;
        this.runWorkspacePaths = runWorkspacePaths;
        this.enTemplate = readResource(enTemplateResource);
        this.ruTemplate = readResource(ruTemplateResource);
    }

    public GateAskResult ask(UUID runId, UUID gateId, GateAskCommand command, String authorization, User actor) {
        if (ownerConversation != null) {
            return ownerConversation.ask(runId, gateId, command, authorization);
        }
        return withGateAskProcess(gateId, command.sessionId(), context -> executeAsk(gateId, context,
                command.question(), command.selectedDiff(), command.model(), event -> {}, true, actor));
    }

    public void streamAsk(UUID runId, UUID gateId, GateAskCommand command, String authorization, User actor,
            Consumer<GateAskStreamEvent> events) {
        if (ownerConversation != null) {
            ownerConversation.streamAsk(runId, gateId, command, authorization, events);
            return;
        }
        withGateAskProcess(gateId, command.sessionId(), context -> executeAsk(gateId, context,
                command.question(), command.selectedDiff(), command.model(), events, false, actor));
    }

    public GateChatModelStateResult getChatModelState(UUID runId, UUID gateId, String sessionId, String authorization) {
        if (ownerConversation == null) {
            return getChatModelState(gateId, sessionId);
        }
        return ownerConversation.models(runId, gateId, sessionId, authorization);
    }

    public GateAskResult ask(UUID gateId, String question, String selectedDiff) {
        return ask(gateId, question, selectedDiff, null, null);
    }

    public GateAskResult ask(UUID gateId, String question, String selectedDiff, String model) {
        return ask(gateId, question, selectedDiff, model, null);
    }

    public GateAskResult ask(UUID gateId, String question, String selectedDiff, String model, String sessionId) {
        return withGateAskProcess(gateId, sessionId,
                context -> executeAsk(gateId, context, question, selectedDiff, model, event -> {}, true, null));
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
        withGateAskProcess(gateId, sessionId,
                context -> executeAsk(gateId, context, question, selectedDiff, model, eventConsumer, false, null));
    }

    private GateAskResult executeAsk(
            UUID gateId,
            AskSessionContext context,
            String question,
            String selectedDiff,
            String model,
            Consumer<GateAskStreamEvent> eventConsumer,
            boolean throwOnError,
            User actor
    ) {
        NodeExecutionEntity gateExecution = context.gateExecution();
        RunEntity run = context.run();
        String sessionId = context.sessionId();

        UUID conversationId = ownedGateBinding ? resolveOwnedGateConversation(context, actor)
                : resolveGateConversationId(gateId, run, gateExecution.getNodeId());
        List<GateChatMessageView> history = gateChatStore.findMessagesByGateId(gateId);

        String nodeInstruction = resolveNodeInstruction(run, gateExecution.getNodeId());
        String prompt = buildPrompt(nodeInstruction, history, question, selectedDiff, sessionId == null);
        if (sessionId == null) {
            return executeTurn(conversationId, question, eventConsumer, throwOnError,
                    listener -> new AskTurn(gateConversationAcp.prompt(conversationId, prompt, model, listener), null),
                    () -> gateConversationAcp.cancel(conversationId), () -> {});
        }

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
        return executeTurn(conversationId, question, eventConsumer, throwOnError, listener -> {
            AcpTurnResult result = acpRuntimePort.executeAskTurn(new AcpRuntimePort.AskTurnRequest(
                    AcpRuntimeSnapshots.run(run),
                    gateId,
                    codingAgent,
                    runWorkspaceRoot,
                    prompt,
                    stdoutPath,
                    stderrPath,
                    model,
                    sessionId
            ), listener);
            return new AskTurn(result.stopReason(), result.text());
        }, null, () -> cancelAskTurn(run, gateId, codingAgent, runWorkspaceRoot, sessionId));
    }

    private GateAskResult executeTurn(UUID conversationId, String question, Consumer<GateAskStreamEvent> events,
            boolean throwOnError, Function<AcpTurnListener, AskTurn> prompt, Runnable cancelWhileStreaming,
            Runnable cancelAfterFailure) {
        StringBuilder answer = new StringBuilder();
        AcpTurnListener listener = new StreamingAskTurnListener(event -> {
            try {
                emit(events, event);
            } catch (RuntimeException failure) {
                if (cancelWhileStreaming != null && isStreamWriteFailure(failure)) {
                    cancelWhileStreaming.run();
                }
                throw failure;
            }
        }, answer);
        try {
            AskTurn result = prompt.apply(listener);
            String finalAnswer = TextUtil.trimToNull(answer.toString());
            if (finalAnswer == null) {
                finalAnswer = TextUtil.trimToNull(result.text());
            }
            if (finalAnswer == null) {
                finalAnswer = EMPTY_ASK_AGENT_RESPONSE;
            }
            saveUserMessage(conversationId, question);
            saveAgentMessage(conversationId, finalAnswer);
            emit(events, new GateAskStreamEvent("done", Map.of("stop_reason", result.stopReason())));
            return new GateAskResult(finalAnswer);
        } catch (AcpProcessLimitReachedException ex) {
            Map<String, Object> details = ex.getDetails();
            saveUserMessage(conversationId, question);
            emit(events, new GateAskStreamEvent("capacity", Map.of(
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
            boolean streamWriteFailure = isStreamWriteFailure(ex)
                    || cancelWhileStreaming != null && ex instanceof AcpRuntimeException acp
                    && "ACP_CLIENT_GONE".equals(acp.getErrorCode());
            if (streamWriteFailure) {
                cancelAfterFailure.run();
            }
            String message = streamWriteFailure
                    ? "Ask agent stream write failed: " + rootCauseMessage(ex)
                    : ex instanceof AcpRuntimeException
                    ? ex.getMessage()
                    : "Ask agent execution failed: " + ex.getMessage();
            saveUserMessage(conversationId, question);
            String persisted = persistAskError(conversationId, answer, message);
            if (!streamWriteFailure) {
                emit(events, new GateAskStreamEvent("error", Map.of("message", message)));
            }
            if (throwOnError) {
                throw new UnprocessableEntityException(message);
            }
            return new GateAskResult(persisted);
        }
    }

    @Transactional
    public List<GateChatMessageView> getChatHistory(UUID gateId) {
        return gateChatStore.findMessagesByGateId(gateId);
    }

    public GateChatModelStateResult getChatModelState(UUID gateId) {
        return getChatModelState(gateId, null);
    }

    public GateChatModelStateResult getChatModelState(UUID gateId, String selectedSessionId) {
        return withGateAskProcess(gateId, selectedSessionId, context -> loadChatModelState(gateId, context));
    }

    private GateChatModelStateResult loadChatModelState(UUID gateId, AskSessionContext context) {
        List<NodeExecutionEntity> availableExecutions = findAvailableAiSessionExecutions(context.run());
        AcpSessionModels models = context.sessionId() == null
                ? gateConversationAcp.models(gateChatStore.findBoundConversationId(gateId, context.run().getId(),
                        requireLocalGateWorker().identity().workerId()).orElse(null))
                : acpRuntimePort.loadSessionModels(new AcpRuntimePort.SessionModelsRequest(
                        AcpRuntimeSnapshots.run(context.run()), gateId, resolveCodingAgent(context.run()),
                        runWorkspacePaths.resolveRunWorkspaceRoot(context.run()), context.sessionId()));
        return new GateChatModelStateResult(
                models.availableModels().stream()
                        .map(model -> new GateChatModelInfoResult(
                                model.modelId(),
                                model.name(),
                                model.description()
                        ))
                        .toList(),
                models.currentModelId(),
                toSessionInfo(availableExecutions.stream()
                        .filter(execution -> !context.reservedSessionIds().contains(
                                TextUtil.trimToNull(execution.getAgentSessionId())))
                        .toList()),
                context.sessionId(),
                ownedGateBinding
        );
    }

    // No @Transactional here: these are self-invoked (proxy never sees them) and protected
    // (annotation-based TX is public-only) — the writes run in GateChatStoreImpl's own TX.
    protected void saveUserMessage(UUID conversationId, String question) {
        gateChatStore.writeMessage(conversationId, "user", question);
    }

    protected void saveAgentMessage(UUID conversationId, String answer) {
        gateChatStore.writeMessage(conversationId, "agent", answer);
    }

    // Lazy 1:1 conversation backing the gate chat; owner is the run creator (nominal — gate-RBAC governs access),
    // fallback to the first user keeps owner_user_id NOT-NULL for system-launched runs.
    protected UUID resolveGateConversationId(UUID gateId, RunEntity run, String nodeId) {
        return gateChatStore.resolveOrCreateConversation(
                gateId, resolveGateOwnerUserId(gateId, run), run.getFlowSnapshotJson(), nodeId);
    }

    private UUID resolveOwnedGateConversation(AskSessionContext context, User actor) {
        authorizationService.requireAuthenticated(actor, "Authentication is required for Gate Ask");
        var local = requireLocalGateWorker();
        UUID gateId = context.gate().getId();
        var run = context.run();
        return gateChatStore.resolveOwnedConversation(local.identity(), run, context.gate(),
                resolveGateOwnerUserId(gateId, run), () -> {
                    var current = userRepository.findById(actor.getId())
                            .orElseThrow(() -> new ForbiddenException("The Gate user is no longer available"));
                    authorizationService.requireGateRespond(gateId, current);
                    gateReviews.requireAssistantMutationAccess(gateId, current);
                });
    }

    private WorkerRegistrationSession requireLocalGateWorker() {
        var local = registration.getIfAvailable();
        if (local == null || !local.acceptsWork()) {
            throw new RunWorkerUnavailableException("The assigned Gate worker is unavailable");
        }
        return local;
    }

    private UUID resolveGateOwnerUserId(UUID gateId, RunEntity run) {
        return userRepository.findByUsername(run.getCreatedBy())
                .map(User::getId)
                .orElseGet(() -> userRepository.findAllByOrderByCreatedAtAsc().stream()
                        .findFirst()
                        .map(User::getId)
                        .orElseThrow(() -> new IllegalStateException(
                                "No users exist to own a gate conversation for gate " + gateId)));
    }

    private String buildPrompt(
            String nodeInstruction,
            List<GateChatMessageView> history,
            String question,
            String selectedDiff,
            boolean dedicated
    ) {
        boolean russian = "ru".equals(settingsService.getPromptLanguage());
        String template = russian ? ruTemplate : enTemplate;
        String workspaceAccess;
        if (dedicated) {
            workspaceAccess = russian ? "Используй приведённый контекст. Файлы запуска недоступны."
                    : "Use the supplied context. The Run files are unavailable.";
        } else {
            workspaceAccess = russian ? "У тебя есть полный доступ к файлам проекта для справки."
                    : "You have full access to the project files for reference.";
        }

        return template
                .replace("{WORKSPACE_ACCESS}", workspaceAccess)
                .replace("{NODE_INSTRUCTION}", nodeInstruction == null ? "" : nodeInstruction)
                .replace("{CHAT_HISTORY_SECTION}", buildChatHistorySection(history, russian))
                .replace("{QUESTION}", question == null ? "" : question)
                .replace("{SELECTED_DIFF_SECTION}", buildSelectedDiffSection(selectedDiff, russian));
    }

    private String buildChatHistorySection(List<GateChatMessageView> history, boolean russian) {
        if (history == null || history.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        sb.append(russian ? "## ИСТОРИЯ ДИАЛОГА\n" : "## CONVERSATION SO FAR\n");
        for (GateChatMessageView msg : history) {
            String roleLabel = "user".equals(msg.role())
                    ? (russian ? "Пользователь" : "User")
                    : (russian ? "Агент" : "Agent");
            sb.append(roleLabel).append(": ").append(msg.content()).append("\n\n");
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

    private <T> T withGateAskProcess(UUID gateId, String selectedSessionId, Function<AskSessionContext, T> operation) {
        GateInstanceEntity gate = gateInstanceRepository.findById(gateId)
                .orElseThrow(() -> new NotFoundException("Gate not found: " + gateId));

        if (gate.getGateKind() == GateKind.AI_CLARIFICATION) {
            throw new UnprocessableEntityException("Ask Agent is unavailable for AI clarification gates");
        }

        RunEntity run = runRepository.findById(gate.getRunId())
                .orElseThrow(() -> new NotFoundException("Run not found: " + gate.getRunId()));
        if (ownedGateBinding && TextUtil.trimToNull(selectedSessionId) == null) {
            return operation.apply(resolveAskSessionContext(gate, run, null, true));
        }
        var activities = runActivities == null ? null : runActivities.getIfAvailable();
        RunActivityRegistry.Permit writer;
        try {
            writer = activities == null ? null : activities.awaitIdleAndEnter(run.getId(), Duration.ofSeconds(5));
        } catch (InterruptedException stopped) {
            Thread.currentThread().interrupt();
            throw new ConflictException("The run's workspace is busy");
        } catch (RunActivityRegistry.RunStoppingException busy) {
            throw new ConflictException("The run's workspace is busy");
        }
        try (writer) {
            if (!acpProcesses.tryAcquireGateAskProcess(run.getId())) {
                throw new ConflictException("The run's ACP process is busy");
            }
            try {
                return operation.apply(resolveAskSessionContext(gate, run, selectedSessionId, false));
            } finally {
                acpProcesses.releaseGateAskProcess(run.getId());
            }
        } finally {
            // A gate answer can become queued during this request. Wake after releasing
            // the workspace writer, including the case where slot release woke a scanner
            // too early to admit the next tick.
            if (writer != null && runDispatcher != null) {
                try {
                    runDispatcher.ifAvailable(dispatcher -> dispatcher.wake(run.getId()));
                } catch (RuntimeException failure) {
                    log.warn("Failed to wake run {} after its Gate Ask request", run.getId(), failure);
                }
            }
        }
    }

    private AskSessionContext resolveAskSessionContext(GateInstanceEntity gate, RunEntity run,
            String selectedSessionId, boolean dedicated) {
        NodeExecutionEntity gateExecution = nodeExecutionRepository.findById(gate.getNodeExecutionId())
                .orElseThrow(() -> new NotFoundException("NodeExecution not found: " + gate.getNodeExecutionId()));
        Set<String> reserved = reservedSessionIds(run);
        if (dedicated) {
            return new AskSessionContext(gate, gateExecution, run, null, reserved);
        }

        NodeExecutionEntity upstreamExecution = resolveUpstreamAgentExecution(run, gateExecution, selectedSessionId);
        String sessionId = TextUtil.trimToNull(upstreamExecution.getAgentSessionId());
        if (sessionId == null) {
            throw new UnprocessableEntityException("Gate ask requires an upstream agent session");
        }
        if (reserved.contains(sessionId)) {
            throw new UnprocessableEntityException("The agent session is reserved for AI clarification");
        }
        return new AskSessionContext(gate, gateExecution, run, sessionId, reserved);
    }

    private Set<String> reservedSessionIds(RunEntity run) {
        if (run.getStatus() != RunStatus.WAITING_GATE && run.getStatus() != RunStatus.QUEUED
                && run.getStatus() != RunStatus.RUNNING) {
            return Set.of();
        }
        return nodeExecutionRepository.findByRunIdAndStatusInOrderByStartedAtDesc(
                        run.getId(), List.of(NodeExecutionStatus.WAITING_GATE, NodeExecutionStatus.RUNNING)).stream()
                .filter(execution -> execution.getClarificationStateJson() != null)
                .map(NodeExecutionEntity::getAgentSessionId)
                .map(TextUtil::trimToNull)
                .filter(Objects::nonNull)
                .collect(Collectors.toUnmodifiableSet());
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
                    AcpRuntimeSnapshots.run(run),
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

    private record AskTurn(String stopReason, String text) {}

    private record AskSessionContext(
            GateInstanceEntity gate,
            NodeExecutionEntity gateExecution,
            RunEntity run,
            String sessionId,
            Set<String> reservedSessionIds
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
