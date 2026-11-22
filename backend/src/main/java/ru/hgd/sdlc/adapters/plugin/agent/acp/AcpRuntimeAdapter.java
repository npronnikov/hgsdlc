package ru.hgd.sdlc.adapters.plugin.agent.acp;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.execution.acp.AcpModelInfo;
import ru.hgd.sdlc.application.execution.acp.AcpModelSelection;
import ru.hgd.sdlc.application.execution.acp.AcpSessionModels;
import ru.hgd.sdlc.application.execution.acp.AcpSessionOperation;
import ru.hgd.sdlc.application.execution.acp.AcpTurnListener;
import ru.hgd.sdlc.application.execution.acp.AcpTurnPolicy;
import ru.hgd.sdlc.application.execution.acp.AcpTurnResult;
import ru.hgd.sdlc.application.execution.exception.AcpRuntimeException;
import ru.hgd.sdlc.application.execution.port.out.AcpRuntimePort;
import ru.hgd.sdlc.application.settings.SettingsService;
import ru.hgd.sdlc.domain.execution.AcpProcessStatus;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.TokenUsage;
import ru.hgd.sdlc.domain.shared.util.TextUtil;

import java.io.IOException;
import java.nio.file.Files;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletionException;
import java.util.concurrent.TimeoutException;

@Component
@Profile("!e2e")
public class AcpRuntimeAdapter implements AcpRuntimePort {
    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(AcpRuntimeAdapter.class);
    private final AcpProcessManager processManager;
    private final SettingsService settingsService;
    private final ObjectMapper objectMapper;
    private final AcpSessionResumeProperties sessionResumeProperties;
    private final AcpContextCompactionProperties contextCompactionProperties;

    @org.springframework.beans.factory.annotation.Autowired
    public AcpRuntimeAdapter(
            AcpProcessManager processManager,
            SettingsService settingsService,
            ObjectMapper objectMapper,
            AcpSessionResumeProperties sessionResumeProperties,
            AcpContextCompactionProperties contextCompactionProperties
    ) {
        this.processManager = processManager;
        this.settingsService = settingsService;
        this.objectMapper = objectMapper;
        this.sessionResumeProperties = sessionResumeProperties;
        this.contextCompactionProperties = contextCompactionProperties;
    }

    public AcpRuntimeAdapter(
            AcpProcessManager processManager,
            SettingsService settingsService,
            ObjectMapper objectMapper,
            AcpSessionResumeProperties sessionResumeProperties
    ) {
        this(processManager, settingsService, objectMapper, sessionResumeProperties, new AcpContextCompactionProperties());
    }

    public AcpRuntimeAdapter(
            AcpProcessManager processManager,
            SettingsService settingsService,
            ObjectMapper objectMapper
    ) {
        this(processManager, settingsService, objectMapper, new AcpSessionResumeProperties());
    }

    @Override
    public AcpTurnResult executeNodeTurn(NodeTurnRequest request) {
        int maxAttempts = Math.max(1, sessionResumeProperties.getMaxAttempts());
        java.util.concurrent.atomic.AtomicReference<String> sessionIdRef = new java.util.concurrent.atomic.AtomicReference<>(
                ru.hgd.sdlc.domain.shared.util.TextUtil.trimToNull(request.sessionId())
        );
        AcpSessionOperation operation = request.sessionOperation();
        for (int attempt = 1; ; attempt++) {
            try {
                return executeNodeTurnOnce(request, operation, sessionIdRef);
            } catch (AcpRuntimeException ex) {
                boolean lastAttempt = attempt >= maxAttempts;
                if (lastAttempt || isReplyTurn(request) || !sessionResumeProperties.isRetryable(ex.getErrorCode())) {
                    throw ex;
                }
                // Сессия уже создана — продолжаем ЕЁ (session/load по сохранённому id,
                // в т.ч. в пересозданном процессе), задачу узла не начинаем заново
                String savedSessionId = sessionIdRef.get();
                AcpSessionOperation nextOperation = savedSessionId != null
                        ? AcpSessionOperation.LOAD_SESSION
                        : operation;
                Duration backoff = sessionResumeProperties.backoffForAttempt(attempt);
                log.warn("acp_session_resume_retry runId={} nodeExecutionId? attempt={}/{} errorCode={} backoff={}ms resume={} sessionId={}",
                        request.run().getId(), attempt, maxAttempts, ex.getErrorCode(), backoff.toMillis(),
                        nextOperation == AcpSessionOperation.LOAD_SESSION, savedSessionId);
                sleepBeforeRetry(backoff);
                operation = nextOperation;
            }
        }
    }

    /** Пауза между попытками продолжения сессии; отдельный метод — для тестов. */
    void sleepBeforeRetry(Duration backoff) {
        try {
            Thread.sleep(backoff.toMillis());
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new AcpRuntimeException("ACP_SESSION_RESUME_INTERRUPTED", "Session resume wait interrupted");
        }
    }

    // attempt-логика одной попытки; sessionIdRef фиксирует id сразу после создания,
    // чтобы сбой промпта не потерял сессию для повторной попытки
    AcpTurnResult executeNodeTurnOnce(
            NodeTurnRequest request,
            AcpSessionOperation operation,
            java.util.concurrent.atomic.AtomicReference<String> sessionIdRef
    ) {
        AcpRunProcess process = processManager.ensureRunProcess(
                request.run(),
                request.codingAgent(),
                request.additionalCliArgs(),
                request.environment(),
                request.mcpConfigFingerprint(),
                request.stderrPath()
        );
        AcpClientSideConnection connection = process.connection();
        // after a compaction reload the live process is replaced; the attempt's stderr
        // log is written once at the end, so tails of replaced processes accumulate here
        java.util.concurrent.atomic.AtomicReference<AcpClientSideConnection> liveConnection =
                new java.util.concurrent.atomic.AtomicReference<>(connection);
        StringBuilder replacedStderrTails = new StringBuilder();
        try {
            Duration sessionOpTimeout = nodeTurnTimeout(request);
            AcpClientSideConnection.SessionResult session = operation == AcpSessionOperation.LOAD_SESSION
                    ? connection.loadSession(request.runWorkspaceRoot(), sessionIdRef.get(), sessionOpTimeout)
                    : connection.newSession(request.runWorkspaceRoot(), sessionOpTimeout);
            sessionIdRef.set(session.sessionId());
            if (request.clarificationTurn() != null) {
                if (isReplyTurn(request) && !request.sessionId().equals(session.sessionId())) {
                    throw new AcpRuntimeException("ACP_SESSION_MISMATCH", "ACP loaded a different session ID");
                }
                request.clarificationTurn().onSessionReady().accept(session.sessionId());
            }

            AcpModelSelection modelSelection = selectModel(
                    connection,
                    session,
                    request.requestedModel(),
                    hasResolvedModels(request.run()),
                    nodeTurnTimeout(request)
            );
            String prompt = isReplyTurn(request) ? request.clarificationTurn().reply() : readPrompt(request);
            try (AcpFileLogTurnListener listener = new AcpFileLogTurnListener(
                    AcpTurnPolicy.AI_NODE,
                    request.stdoutPath(),
                    objectMapper,
                    isReplyTurn(request)
            )) {
                processManager.markStatus(request.run().getId(), AcpProcessStatus.ACTIVE);
                AcpClientSideConnection.PromptTurnResult promptResult = promptWithCompaction(
                        connection,
                        request,
                        session,
                        modelSelection,
                        prompt,
                        listener,
                        liveConnection,
                        replacedStderrTails
                );
                listener.done(promptResult.stopReason());
                return new AcpTurnResult(
                        session.sessionId(),
                        modelSelection,
                        promptResult.stopReason(),
                        promptResult.text()
                );
            } catch (RuntimeException ex) {
                if (isTimeout(ex) || ex instanceof AcpRuntimeException acp && acp.getErrorCode().startsWith("ACP_COMPLETION_")) {
                    processManager.stop(request.run().getId(), "ACP attempt completion failed");
                }
                throw ex;
            } finally {
                processManager.markStatus(request.run().getId(), AcpProcessStatus.IDLE);
            }
        } finally {
            // covers spawn-of-session/model/prompt failures alike; take-and-clear gives
            // each node attempt its own stderr window in agent.stderr.log
            String stderrTail = replacedStderrTails.isEmpty()
                    ? liveConnection.get().takeStderrTail()
                    : replacedStderrTails + liveConnection.get().takeStderrTail();
            AcpStderrLogWriter.write(request.stderrPath(), stderrTail, isReplyTurn(request));
        }
    }

    /**
     * Промпт узла с упреждающей компактизацией контекста: при заполнении окна
     * модели до порога текущий turn отменяется (session/cancel), выполняется
     * команда компактизации агента отдельным turn-ом, процесс пересоздаётся и
     * сессия загружается заново ({@link #reloadCompactedSession}), затем промпт
     * узла повторяется. Агентская ошибка промпта (переполнение окна) лечится
     * тем же путём.
     */
    private AcpClientSideConnection.PromptTurnResult promptWithCompaction(
            AcpClientSideConnection connection,
            NodeTurnRequest request,
            AcpClientSideConnection.SessionResult session,
            AcpModelSelection modelSelection,
            String prompt,
            AcpFileLogTurnListener listener,
            java.util.concurrent.atomic.AtomicReference<AcpClientSideConnection> liveConnection,
            StringBuilder replacedStderrTails
    ) {
        String compressCommand = isReplyTurn(request) ? null : contextCompactionProperties.commandFor(request.codingAgent());
        long windowTokens = resolveContextWindowTokens(session, modelSelection);
        String sessionId = session.sessionId();

        int compactions = 0;
        while (true) {
            AcpContextCompactionWatch watch = compressCommand == null
                    ? null
                    : new AcpContextCompactionWatch(connection, sessionId, windowTokens,
                            contextCompactionProperties.getThresholdPercent());
            AcpTurnListener effectiveListener = watch == null ? listener : watch.wrap(listener);
            AcpClientSideConnection.PromptTurnResult promptResult = null;
            AcpRuntimeException failure = null;
            try {
                Duration promptTimeout = nodeTurnTimeout(request);
                promptResult = request.readOnlyRoots().isEmpty() ? connection.prompt(
                        sessionId,
                        prompt,
                        AcpTurnPolicy.AI_NODE,
                        effectiveListener,
                        promptTimeout
                ) : connection.prompt(sessionId, prompt, AcpTurnPolicy.AI_NODE, effectiveListener,
                        promptTimeout, request.readOnlyRoots());
            } catch (AcpRuntimeException ex) {
                failure = ex;
            }
            int maxCompactions = contextCompactionProperties.getMaxCompactionsPerTurn();
            boolean taskFinished = promptResult != null && "end_turn".equalsIgnoreCase(promptResult.stopReason());
            boolean thresholdReached = watch != null && watch.compactionTriggered();
            // восстановление: агентская ошибка промпта лечится компрессией + перезагрузкой
            boolean recoverable = failure != null && watch != null
                    && agentRequestFailed(failure)
                    && compactions < maxCompactions;
            // профилактика: порог окна достигнут, turn не завершён — компрессим заранее
            boolean preventive = promptResult != null && thresholdReached && !taskFinished
                    && compactions < maxCompactions;

            if (!recoverable && !preventive) {
                if (promptResult != null) {
                    if (thresholdReached && !taskFinished) {
                        log.warn("acp_context_compaction_limit runId={} sessionId={} compactions={} contextTokens={} thresholdTokens={}: лимит на turn, продолжаю без компактизации",
                                request.run().getId(), sessionId, compactions, watch.contextTokens(), watch.thresholdTokens());
                    }
                    return promptResult;
                }
                throw failure;
            }

            compactions++;
            if (failure != null) {
                log.warn("acp_context_compaction_recovery runId={} sessionId={} attempt={} contextTokens={}: промпт упал ({}), выполняю '{}' и повторяю задачу",
                        request.run().getId(), sessionId, compactions, watch.contextTokens(),
                        failure.getMessage(), compressCommand);
            } else {
                log.warn("acp_context_compaction runId={} sessionId={} attempt={} contextTokens={} windowTokens={} thresholdPercent={}: выполняю '{}' и перезагружаю сессию",
                        request.run().getId(), sessionId, compactions, watch.contextTokens(), windowTokens,
                        contextCompactionProperties.getThresholdPercent(), compressCommand);
            }
            // компактизация — полноценный turn агента: его события идут в тот же listener
            connection.prompt(sessionId, compressCommand, AcpTurnPolicy.AI_NODE, listener, nodeTurnTimeout(request));
            String replacedStderrTail = connection.takeStderrTail();
            if (replacedStderrTail != null && !replacedStderrTail.isBlank()) {
                replacedStderrTails.append(replacedStderrTail).append('\n');
            }
            // компактная история станет контекстом только в свежем процессе
            connection = reloadCompactedSession(request, sessionId, modelSelection).connection();
            liveConnection.set(connection);
            processManager.markStatus(request.run().getId(), AcpProcessStatus.ACTIVE);
        }
    }

    /**
     * Компактная история применяется только при реконструкции сессии из файла,
     * поэтому после команды компактизации процесс пересоздаётся и сессия
     * загружается заново. Модель переустанавливается явно: загруженная сессия
     * поднимается с дефолтной моделью агента.
     */
    private AcpRunProcess reloadCompactedSession(
            NodeTurnRequest request,
            String sessionId,
            AcpModelSelection modelSelection
    ) {
        processManager.stop(request.run().getId(), "context compaction reload");
        AcpRunProcess process = processManager.ensureRunProcess(
                request.run(),
                request.codingAgent(),
                request.additionalCliArgs(),
                request.environment(),
                request.mcpConfigFingerprint(),
                request.stderrPath()
        );
        AcpClientSideConnection connection = process.connection();
        connection.loadSession(request.runWorkspaceRoot(), sessionId, nodeTurnTimeout(request));
        if (modelSelection != null && modelSelection.effectiveModel() != null) {
            connection.setModel(sessionId, modelSelection.effectiveModel(), nodeTurnTimeout(request));
        }
        return process;
    }

    /**
     * Окно модели — {@code _meta.contextLimit} из каталога агента;
     * если каталог его не несёт — настройка по умолчанию.
     */
    long resolveContextWindowTokens(
            AcpClientSideConnection.SessionResult session,
            AcpModelSelection modelSelection
    ) {
        String currentModelId = modelSelection != null && modelSelection.effectiveModel() != null
                ? modelSelection.effectiveModel()
                : session.models() == null ? null : session.models().currentModelId();
        if (currentModelId != null && session.models() != null && session.models().availableModels() != null) {
            for (AcpClientSideConnection.ModelInfo model : session.models().availableModels()) {
                if (model == null || model.modelId() == null || !model.modelId().equals(currentModelId)) {
                    continue;
                }
                Long contextLimit = model.contextLimit();
                if (contextLimit != null) {
                    return contextLimit;
                }
            }
        }
        return contextCompactionProperties.getDefaultContextWindowTokens();
    }

    @Override
    public AcpTurnResult executeAskTurn(AskTurnRequest request, AcpTurnListener listener) {
        String sessionId = TextUtil.trimToNull(request.sessionId());
        if (sessionId == null) {
            throw new AcpRuntimeException("ACP_ASK_SESSION_MISSING", "Gate ask requires an upstream ACP session");
        }
        AcpRunProcess process = processManager.ensureRunProcess(
                request.run(),
                request.codingAgent(),
                List.of(),
                Map.of(),
                "",
                request.stderrPath()
        );
        AcpClientSideConnection connection = process.connection();
        Duration sessionOpTimeout = aiOpTimeout();
        try {
            AcpClientSideConnection.SessionResult session =
                    connection.loadSession(request.runWorkspaceRoot(), sessionId, sessionOpTimeout);
            AcpModelSelection modelSelection = selectModel(
                    connection,
                    session,
                    request.requestedModel(),
                    hasResolvedModels(request.run()),
                    sessionOpTimeout
            );
            try (AcpFileLogTurnListener fileListener = new AcpFileLogTurnListener(
                    AcpTurnPolicy.ASK_AGENT,
                    request.stdoutPath(),
                    objectMapper
            )) {
                AcpTurnListener turnListener = fanOut(fileListener, listener);
                processManager.markStatus(request.run().getId(), AcpProcessStatus.ACTIVE);
                AcpClientSideConnection.PromptTurnResult promptResult = connection.prompt(
                        session.sessionId(),
                        request.prompt(),
                        AcpTurnPolicy.ASK_AGENT,
                        turnListener,
                        Duration.ofSeconds(settingsService.getAiTimeoutSeconds())
                );
                fileListener.done(promptResult.stopReason());
                return new AcpTurnResult(
                        session.sessionId(),
                        modelSelection,
                        promptResult.stopReason(),
                        promptResult.text()
                );
            } catch (RuntimeException ex) {
                if (isTimeout(ex)) {
                    processManager.stop(request.run().getId(), "ACP ask timeout");
                }
                throw ex;
            } finally {
                processManager.markStatus(request.run().getId(), AcpProcessStatus.IDLE);
            }
        } finally {
            // same take-and-clear window semantics as node turns, so ask stderr
            // never leaks into the next node's agent.stderr.log
            AcpStderrLogWriter.write(request.stderrPath(), connection.takeStderrTail());
        }
    }

    @Override
    public void cancelTurn(CancelTurnRequest request) {
        String sessionId = TextUtil.trimToNull(request.sessionId());
        if (sessionId == null || request.run() == null) {
            return;
        }
        processManager.cancelTurn(request.run().getId(), sessionId);
    }

    @Override
    public AcpSessionModels loadSessionModels(SessionModelsRequest request) {
        String sessionId = TextUtil.trimToNull(request.sessionId());
        if (sessionId == null) {
            throw new AcpRuntimeException("ACP_SESSION_MISSING", "ACP session id is required to load models");
        }
        AcpRunProcess process = processManager.ensureRunProcess(request.run(), request.codingAgent());
        AcpClientSideConnection connection = process.connection();
        AcpClientSideConnection.SessionResult session =
                connection.loadSession(request.runWorkspaceRoot(), sessionId, aiOpTimeout());
        // drain-and-discard: idle-window stderr must not leak into the next node turn's agent.stderr.log
        connection.takeStderrTail();
        AcpClientSideConnection.SessionModelState models = session.models();
        if (models == null) {
            return new AcpSessionModels(List.of(), null);
        }
        List<AcpModelInfo> available = models.availableModels() == null
                ? List.of()
                : models.availableModels().stream()
                .filter(java.util.Objects::nonNull)
                .map(model -> new AcpModelInfo(
                        model.modelId(),
                        model.name(),
                        model.description()
                ))
                .toList();
        return new AcpSessionModels(available, TextUtil.trimToNull(models.currentModelId()));
    }

    private AcpTurnListener fanOut(AcpTurnListener first, AcpTurnListener second) {
        if (second == null) {
            return first;
        }
        return new AcpTurnListener() {
            @Override
            public AcpTurnPolicy turnPolicy() {
                return AcpTurnPolicy.ASK_AGENT;
            }

            @Override
            public void onThought(String chunk) {
                first.onThought(chunk);
                second.onThought(chunk);
            }

            @Override
            public void onMessage(String chunk) {
                first.onMessage(chunk);
                second.onMessage(chunk);
            }

            @Override
            public void onUsage(TokenUsage usage, String source) {
                first.onUsage(usage, source);
                second.onUsage(usage, source);
            }

            @Override
            public void onToolCall(String toolCallId, String title, String kind, String status) {
                first.onToolCall(toolCallId, title, kind, status);
                second.onToolCall(toolCallId, title, kind, status);
            }

            @Override
            public void onToolCallUpdate(String toolCallId, String status) {
                first.onToolCallUpdate(toolCallId, status);
                second.onToolCallUpdate(toolCallId, status);
            }
        };
    }

    private boolean isTimeout(Throwable ex) {
        Throwable current = ex;
        while (current != null) {
            if (current instanceof AcpRuntimeException acpException
                    && "ACP_TIMEOUT".equals(acpException.getErrorCode())) {
                return true;
            }
            if (current instanceof TimeoutException) {
                return true;
            }
            if (current instanceof CompletionException && current.getCause() != null) {
                current = current.getCause();
            } else {
                current = current.getCause();
            }
        }
        return false;
    }

    private AcpModelSelection selectModel(
            AcpClientSideConnection connection,
            AcpClientSideConnection.SessionResult session,
            String requestedModel,
            boolean strict,
            Duration timeout
    ) {
        String requested = TextUtil.trimToNull(requestedModel);
        String current = session.models() == null ? null : TextUtil.trimToNull(session.models().currentModelId());
        if (requested == null) {
            return new AcpModelSelection(null, current, current == null ? "agent_default" : "current_model");
        }
        List<String> availableModelIds = session.models() == null || session.models().availableModels() == null
                ? List.of()
                : session.models().availableModels().stream()
                .filter(java.util.Objects::nonNull)
                .map(AcpClientSideConnection.ModelInfo::modelId)
                .map(TextUtil::trimToNull)
                .filter(java.util.Objects::nonNull)
                .distinct()
                .toList();
        boolean supported = availableModelIds.isEmpty() || availableModelIds.contains(requested);
        if (supported) {
            connection.setModel(session.sessionId(), requested, timeout);
            return new AcpModelSelection(requested, requested, "requested");
        }
        if (strict) {
            throw new AcpRuntimeException(
                    "RUN_MODEL_UNAVAILABLE",
                    "Requested run model is no longer available: " + requested,
                    Map.of(
                            "requested_model", requested,
                            "available_models", availableModelIds
                    )
            );
        }
        return new AcpModelSelection(requested, current, "fallback_current_model");
    }

    private boolean hasResolvedModels(RunEntity run) {
        return run != null && TextUtil.trimToNull(run.getModelResolutionJson()) != null;
    }

    /**
     * Same deadline source as {@code prompt()}: aiTimeoutSeconds (default 900s). Session
     * ops must fail fast with ACP_TIMEOUT against a live-but-mute agent instead of
     * pinning the run-step thread forever (wf_68069663, finding #1).
     */
    private Duration aiOpTimeout() {
        return Duration.ofSeconds(settingsService.getAiTimeoutSeconds());
    }

    private Duration nodeTurnTimeout(NodeTurnRequest request) {
        if (request.clarificationTurn() == null) {
            return aiOpTimeout();
        }
        long remaining = request.clarificationTurn().deadlineNanos() - System.nanoTime();
        if (remaining <= 0) {
            throw new AcpRuntimeException("ACP_TIMEOUT", "The AI attempt has exhausted its active timeout");
        }
        return Duration.ofNanos(remaining);
    }

    private static boolean isReplyTurn(NodeTurnRequest request) {
        return request.clarificationTurn() != null && request.clarificationTurn().isReplyTurn();
    }

    private String readPrompt(NodeTurnRequest request) {
        try {
            return Files.readString(request.promptPath());
        } catch (IOException ex) {
            throw new AcpRuntimeException("ACP_PROMPT_READ_FAILED", "Failed to read prompt: " + ex.getMessage());
        }
    }
    /**
     * Агентская ошибка запроса (например, переполнение окна модели). Барьер
     * завершения оборачивает её в {@code ACP_COMPLETION_OBSERVATION_LOST},
     * сохраняя исходный код в {@code details.original_error_code} — recovery
     * компактизации распознаёт его там; session-resume повторы остаются закрыты.
     */
    private static boolean agentRequestFailed(AcpRuntimeException failure) {
        if ("ACP_REQUEST_FAILED".equals(failure.getErrorCode())) {
            return true;
        }
        if (!"ACP_COMPLETION_OBSERVATION_LOST".equals(failure.getErrorCode()) || failure.getDetails() == null) {
            return false;
        }
        return "ACP_REQUEST_FAILED".equals(failure.getDetails().get("original_error_code"));
    }

}
