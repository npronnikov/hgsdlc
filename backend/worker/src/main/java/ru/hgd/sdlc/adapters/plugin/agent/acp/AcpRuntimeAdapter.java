package ru.hgd.sdlc.adapters.plugin.agent.acp;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.execution.acp.AcpModelInfo;
import ru.hgd.sdlc.application.execution.acp.AcpModelSelection;
import ru.hgd.sdlc.application.execution.acp.AcpPreparedTurn;
import ru.hgd.sdlc.application.execution.acp.AcpSessionModels;
import ru.hgd.sdlc.application.execution.acp.AcpSessionOperation;
import ru.hgd.sdlc.application.execution.acp.AcpTurnListener;
import ru.hgd.sdlc.application.execution.acp.AcpTurnPolicy;
import ru.hgd.sdlc.application.execution.acp.AcpTurnResult;
import ru.hgd.sdlc.application.execution.exception.AcpProcessLimitReachedException;
import ru.hgd.sdlc.application.execution.exception.AcpRuntimeException;
import ru.hgd.sdlc.application.execution.exception.RunWorkerUnavailableException;
import ru.hgd.sdlc.adapters.plugin.shared.WorkerRunProcesses.TaskCleanupException;
import ru.hgd.sdlc.application.execution.port.out.AcpRuntimePort;
import ru.hgd.sdlc.application.execution.port.out.AcpProcessSettings;
import ru.hgd.sdlc.domain.execution.AcpProcessStatus;
import ru.hgd.sdlc.application.execution.acp.AcpRunLaunch;
import ru.hgd.sdlc.domain.execution.TokenUsage;
import ru.hgd.sdlc.domain.shared.util.TextUtil;

import java.io.IOException;
import java.nio.file.Files;
import java.time.Duration;
import java.util.Arrays;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletionException;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiFunction;
import java.util.function.Function;

@Component
@Profile("!e2e")
public class AcpRuntimeAdapter implements AcpRuntimePort {
    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(AcpRuntimeAdapter.class);
    private final AcpProcessManager processManager;
    private final AcpProcessSettings settings;
    private final ObjectMapper objectMapper;
    private final AcpSessionResumeProperties sessionResumeProperties;

    @org.springframework.beans.factory.annotation.Autowired
    public AcpRuntimeAdapter(
            AcpProcessManager processManager,
            AcpProcessSettings settings,
            ObjectMapper objectMapper,
            AcpSessionResumeProperties sessionResumeProperties
    ) {
        this.processManager = processManager;
        this.settings = settings;
        this.objectMapper = objectMapper;
        this.sessionResumeProperties = sessionResumeProperties;
    }

    public AcpRuntimeAdapter(
            AcpProcessManager processManager,
            AcpProcessSettings settings,
            ObjectMapper objectMapper
    ) {
        this(processManager, settings, objectMapper, new AcpSessionResumeProperties());
    }

    @Override
    public AcpTurnResult executeNodeTurn(NodeTurnRequest request) {
        try (var task = processManager.beginTask()) {
            return withSessionResume(request, (operation, session) -> executeNodeTurnOnce(request, operation, session));
        } catch (RuntimeException failure) {
            if (failure instanceof TaskCleanupException
                    || Arrays.stream(failure.getSuppressed()).anyMatch(TaskCleanupException.class::isInstance)) {
                var unavailable = new RunWorkerUnavailableException("Final Judge ACP task cleanup failed");
                unavailable.initCause(failure);
                throw unavailable;
            }
            throw failure;
        }
    }

    private <T> T withSessionResume(NodeTurnRequest request,
            BiFunction<AcpSessionOperation, AtomicReference<String>, T> attemptTurn) {
        int maxAttempts = Math.max(1, sessionResumeProperties.getMaxAttempts());
        AtomicReference<String> sessionIdRef = new AtomicReference<>(
                ru.hgd.sdlc.domain.shared.util.TextUtil.trimToNull(request.sessionId())
        );
        AcpSessionOperation operation = request.sessionOperation();
        for (int attempt = 1; ; attempt++) {
            try {
                return attemptTurn.apply(operation, sessionIdRef);
            } catch (AcpRuntimeException ex) {
                boolean lastAttempt = attempt >= maxAttempts;
                if (lastAttempt || isReplyTurn(request) || !sessionResumeProperties.isRetryable(ex.getErrorCode())
                        || processManager.hasUnconfirmedProcesses(request.run().id())) {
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
                        request.run().id(), attempt, maxAttempts, ex.getErrorCode(), backoff.toMillis(),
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
    AcpTurnResult executeNodeTurnOnce(NodeTurnRequest request, AcpSessionOperation operation,
            AtomicReference<String> sessionIdRef) {
        try (var prepared = prepareNodeTurnOnce(request, operation, sessionIdRef, false)) {
            return prompt(prepared);
        }
    }

    @Override
    public AcpPreparedTurn prepareNodeTurn(NodeTurnRequest request) {
        try {
            return withSessionResume(request, (operation, session) -> prepareNodeTurnOnce(request, operation, session, true));
        } catch (AcpProcessLimitReachedException capacity) {
            throw capacity;
        } catch (RuntimeException preparationFailure) {
            try {
                processManager.stop(request.run().id(), "ACP attempt preparation failed");
            } catch (RuntimeException stopFailure) {
                if (stopFailure != preparationFailure) {
                    stopFailure.addSuppressed(preparationFailure);
                }
                throw stopFailure;
            }
            throw preparationFailure;
        }
    }

    AcpPreparedTurn prepareNodeTurnOnce(NodeTurnRequest request, AcpSessionOperation operation,
            AtomicReference<String> sessionIdRef, boolean checkTrackedProcess) {
        var process = processForTurn(request.run(), request.codingAgent(), request.stderrPath(),
                request.readOnlyRoots(), request.requestedModel());
        AcpClientSideConnection connection = process.connection();
        try {
            Duration sessionOpTimeout = nodeTurnTimeout(request);
            AcpClientSideConnection.SessionResult session = operation == AcpSessionOperation.LOAD_SESSION
                    ? connection.loadSession(request.runWorkspaceRoot(), sessionIdRef.get(), request.mcpServers(), sessionOpTimeout)
                    : connection.newSession(request.runWorkspaceRoot(), request.mcpServers(), sessionOpTimeout);
            sessionIdRef.set(session.sessionId());
            if (request.clarificationTurn() != null) {
                if (isReplyTurn(request) && !request.sessionId().equals(session.sessionId())) {
                    throw new AcpRuntimeException("ACP_SESSION_MISMATCH", "ACP loaded a different session ID");
                }
                if (!checkTrackedProcess) {
                    request.clarificationTurn().onSessionReady().accept(session.sessionId());
                }
            }

            AcpModelSelection modelSelection = selectModel(
                    connection,
                    session,
                    request.requestedModel(),
                    hasResolvedModels(request.run()),
                    nodeTurnTimeout(request)
            );
            String prompt = isReplyTurn(request) ? request.clarificationTurn().reply() : readPrompt(request);
            return prepareConnectedTurn(request, process, session.sessionId(), modelSelection, prompt, checkTrackedProcess);
        } catch (RuntimeException failure) {
            flushNodeStderr(request, connection);
            throw failure;
        }
    }

    private AcpPreparedTurn prepareConnectedTurn(NodeTurnRequest request, AcpRunProcess process, String sessionId,
            AcpModelSelection modelSelection, String prompt, boolean checkTrackedProcess) {
        Function<AcpPreparedTurn.Followup, AcpPreparedTurn> followup = null;
        if (checkTrackedProcess) {
            followup = next -> prepareConnectedTurn(followupRequest(request, sessionId, next), process, sessionId,
                    modelSelection, next.reply(), true);
        }
        return new AcpPreparedTurn(sessionId, modelSelection,
                () -> sendNodePrompt(request, process, sessionId, modelSelection, prompt, checkTrackedProcess),
                () -> flushNodeStderr(request, process.connection()),
                () -> {
                    if (checkTrackedProcess) {
                        processManager.stopPreparedProcess(process, "ACP attempt start did not send a prompt");
                    }
                }, followup);
    }

    private NodeTurnRequest followupRequest(NodeTurnRequest previous, String sessionId, AcpPreparedTurn.Followup turn) {
        return new NodeTurnRequest(previous.run(), previous.node(), previous.execution(), previous.codingAgent(),
                previous.runWorkspaceRoot(), null, previous.stdoutPath(), previous.stderrPath(), previous.requestedModel(),
                previous.sessionMode(), AcpSessionOperation.LOAD_SESSION, sessionId, "explicit", "retry_continuation",
                previous.mcpServers(),
                previous.readOnlyRoots(), new TurnContinuation(turn.turnNo(), turn.deadlineNanos(), turn.reply(),
                        ignored -> {}));
    }

    private AcpTurnResult sendNodePrompt(NodeTurnRequest request, AcpRunProcess process, String sessionId,
            AcpModelSelection modelSelection, String prompt, boolean checkTrackedProcess) {
        if (checkTrackedProcess && !processManager.beginPreparedPrompt(process)) {
            throw new AcpRuntimeException("ACP_PREPARED_PROCESS_REVOKED", "ACP process changed before prompt");
        }
        try (AcpFileLogTurnListener listener = new AcpFileLogTurnListener(
                AcpTurnPolicy.AI_NODE,
                request.stdoutPath(),
                objectMapper,
                isReplyTurn(request)
        )) {
            if (!checkTrackedProcess) {
                processManager.markStatus(request.run().id(), AcpProcessStatus.ACTIVE);
            }
            Duration promptTimeout = nodeTurnTimeout(request);
            AcpClientSideConnection connection = process.connection();
            AcpClientSideConnection.PromptTurnResult promptResult = request.readOnlyRoots().isEmpty()
                    ? connection.prompt(sessionId, prompt, AcpTurnPolicy.AI_NODE, listener, promptTimeout)
                    : connection.prompt(sessionId, prompt, AcpTurnPolicy.AI_NODE, listener,
                            promptTimeout, request.readOnlyRoots());
            listener.done(promptResult.stopReason());
            return new AcpTurnResult(sessionId, modelSelection, promptResult.stopReason(), promptResult.text());
        } catch (RuntimeException ex) {
            if (isTimeout(ex) || ex instanceof AcpRuntimeException acp && acp.getErrorCode().startsWith("ACP_COMPLETION_")) {
                try {
                    if (checkTrackedProcess) {
                        processManager.stopPreparedProcess(process, "ACP attempt completion failed");
                    } else {
                        processManager.stop(request.run().id(), "ACP attempt completion failed");
                    }
                } catch (RuntimeException stopFailure) {
                    if (stopFailure != ex) {
                        stopFailure.addSuppressed(ex);
                    }
                    throw stopFailure;
                }
            }
            throw ex;
        } finally {
            if (checkTrackedProcess) {
                processManager.finishPreparedPrompt(process);
            } else {
                processManager.markStatus(request.run().id(), AcpProcessStatus.IDLE);
            }
        }
    }

    private void flushNodeStderr(NodeTurnRequest request, AcpClientSideConnection connection) {
        AcpStderrLogWriter.write(request.stderrPath(), connection.takeStderrTail(), isReplyTurn(request));
    }

    @Override
    public AcpTurnResult executeAskTurn(AskTurnRequest request, AcpTurnListener listener) {
        try (var task = processManager.beginTask()) {
            return executeAsk(request, listener);
        }
    }

    private AcpTurnResult executeAsk(AskTurnRequest request, AcpTurnListener listener) {
        String sessionId = TextUtil.trimToNull(request.sessionId());
        if (sessionId == null) {
            throw new AcpRuntimeException("ACP_ASK_SESSION_MISSING", "Gate ask requires an upstream ACP session");
        }
        var process = processForTurn(request.run(), request.codingAgent(), request.stderrPath(),
                List.of(), request.requestedModel());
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
                processManager.markStatus(request.run().id(), AcpProcessStatus.ACTIVE);
                AcpClientSideConnection.PromptTurnResult promptResult = connection.prompt(
                        session.sessionId(),
                        request.prompt(),
                        AcpTurnPolicy.ASK_AGENT,
                        turnListener,
                        Duration.ofSeconds(settings.getAiTimeoutSeconds())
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
                    processManager.stop(request.run().id(), "ACP ask timeout");
                }
                throw ex;
            } finally {
                processManager.markStatus(request.run().id(), AcpProcessStatus.IDLE);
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
        processManager.cancelTurn(request.run().id(), sessionId);
    }

    @Override
    public AcpSessionModels loadSessionModels(SessionModelsRequest request) {
        try (var task = processManager.beginTask()) {
            return loadAskModels(request);
        }
    }

    private AcpSessionModels loadAskModels(SessionModelsRequest request) {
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

    private AcpRunProcess processForTurn(AcpRunLaunch run,
            String agent, Path stderr, List<Path> inputs, String requested) {
        if (processManager.bindsModel(agent)) {
            return processManager.ensureRunProcess(run, agent, stderr, inputs, TextUtil.trimToNull(requested));
        }
        return inputs.isEmpty() ? processManager.ensureRunProcess(run, agent, stderr)
                : processManager.ensureRunProcess(run, agent, stderr, inputs);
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
            if (!requested.equals(current)) {
                connection.setModel(session.sessionId(), requested, timeout);
            }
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

    private boolean hasResolvedModels(AcpRunLaunch run) {
        return run != null && run.hasResolvedModels();
    }

    /**
     * Same deadline source as {@code prompt()}: aiTimeoutSeconds (default 900s). Session
     * ops must fail fast with ACP_TIMEOUT against a live-but-mute agent instead of
     * pinning the run-step thread forever (wf_68069663, finding #1).
     */
    private Duration aiOpTimeout() {
        return Duration.ofSeconds(settings.getAiTimeoutSeconds());
    }

    private Duration nodeTurnTimeout(NodeTurnRequest request) {
        Duration opTimeout = aiOpTimeout();
        if (request.clarificationTurn() == null) {
            return opTimeout;
        }
        long remaining = request.clarificationTurn().deadlineNanos() - System.nanoTime();
        if (remaining <= 0) {
            throw new AcpRuntimeException("ACP_TIMEOUT", "The AI attempt has exhausted its active timeout");
        }
        // Общий дедлайн попытки ограничивает промпт сверху, но не отменяет таймаут отдельной
        // попытки: ретраи session-resume получают полный aiOpTimeout, пока дедлайн не исчерпан
        return remaining < opTimeout.toNanos() ? Duration.ofNanos(remaining) : opTimeout;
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

}
