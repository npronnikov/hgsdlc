package ru.hgd.sdlc.adapters.plugin.agent.acp;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonSubTypes;
import com.fasterxml.jackson.annotation.JsonTypeInfo;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import ru.hgd.sdlc.application.execution.acp.AcpTurnListener;
import ru.hgd.sdlc.application.execution.acp.AcpUserQuestion;
import ru.hgd.sdlc.application.execution.acp.AcpTurnPolicy;
import ru.hgd.sdlc.application.execution.exception.AcpRuntimeException;
import ru.hgd.sdlc.application.execution.usage.TokenUsageParserSupport;
import ru.hgd.sdlc.domain.execution.TokenUsage;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;

public class AcpClientSideConnection implements AutoCloseable {
    private static final int PROTOCOL_VERSION = 1;
    private static final String OPENCODE_CHILD_UPDATES = "opencode/child-session-updates";

    private final ObjectMapper objectMapper;
    /** ACP ToolKind без побочных эффектов и сетевого доступа — допустимы в режиме «План» чата. */
    private static final java.util.Set<String> READ_ONLY_TOOL_KINDS = java.util.Set.of("read", "search", "think");

    private final Path workspaceRoot;
    private final Process process;
    private final AcpJsonRpcClient client;
    private final String codingAgent;
    private volatile JsonNode agentInfo;
    private volatile JsonNode agentCapabilities;
    private final Object activityLock = new Object();
    private final Map<String, AcpCompletionBarrier> sessionActivities = new java.util.concurrent.ConcurrentHashMap<>();
    private volatile boolean replaying;
    private final java.util.concurrent.atomic.AtomicBoolean clientCancelled =
            new java.util.concurrent.atomic.AtomicBoolean(false);
    private final AtomicReference<TurnScope> activeTurn = new AtomicReference<>();
    // Agent capability detected at session/new: newer bridges (e.g. claude-agent-acp >= 0.69)
    // report models as the "model" configOption and dropped session/set_model.
    private volatile boolean modelViaConfigOption = false;
    private volatile boolean modeViaConfigOption;

    public AcpClientSideConnection(Process process, Path workspaceRoot, ObjectMapper objectMapper) {
        this(process, workspaceRoot, objectMapper, null);
    }

    public AcpClientSideConnection(Process process, Path workspaceRoot, ObjectMapper objectMapper, String codingAgent) {
        this.codingAgent = codingAgent;
        this.objectMapper = objectMapper;
        this.workspaceRoot = workspaceRoot.toAbsolutePath().normalize();
        this.process = process;
        this.client = new AcpJsonRpcClient(
                process,
                objectMapper,
                Map.of(
                        "session/request_permission", this::handlePermission,
                        "fs/read_text_file", this::handleReadTextFile,
                        "fs/write_text_file", this::handleWriteTextFile
                ),
                Map.of("session/update", this::handleSessionUpdate,
                        "_qwencode/end_turn", this::handleBackgroundEndTurn,
                        "opencode/session/child_update", this::handleOpenCodeChildUpdate)
        );
        client.failureSignal().thenAccept(error -> {
            TurnScope scope = activeTurn.get();
            if (scope != null && scope.completion() != null) {
                scope.completion().fail(AcpCompletionBarrier.error("OBSERVATION_LOST", "ACP connection lost during completion"));
            }
        });
    }

    // timeout == null -> unbounded wait; every run-path caller passes a deadline.
    public void initialize(Duration timeout) {
        InitializeResult result = await(client.call("initialize", new InitializeParams(
                PROTOCOL_VERSION,
                new ClientCapabilities(new FsCapability(true, true), false,
                        "codex".equals(codingAgent) ? Map.of() : null,
                        "opencode".equals(codingAgent) ? Map.of(OPENCODE_CHILD_UPDATES, true) : null),
                new ClientInfo("hgsdlc-backend", "0.1.0")
        ), InitializeResult.class, timeout));
        if (result.protocolVersion() != PROTOCOL_VERSION) {
            throw AcpCompletionBarrier.error("UNSUPPORTED", "Only the ACP v1 completion contract is supported");
        }
        agentInfo = result.agentInfo();
        agentCapabilities = result.agentCapabilities();
    }

    // timeout == null -> unbounded wait; every run-path caller passes a deadline.
    public SessionResult newSession(Path cwd, Duration timeout) {
        NewSessionResult result = await(client.call(
                "session/new",
                new NewSessionParams(cwd.toAbsolutePath().normalize().toString(), List.of()),
                NewSessionResult.class,
                timeout
        ));
        if (observesChildren()) sessionActivities.put(result.sessionId(), new AcpCompletionBarrier(result.sessionId(), null));
        return new SessionResult(result.sessionId(), modelsOf(result.models(), result.configOptions()),
                modesOf(result.modes(), result.configOptions()));
    }

    // timeout == null -> unbounded wait; every run-path caller passes a deadline.
    public SessionResult loadSession(Path cwd, String sessionId, Duration timeout) {
        if (observesChildren()) sessionActivities.computeIfAbsent(sessionId, id -> new AcpCompletionBarrier(id, null));
        replaying = true;
        try {
            LoadSessionResult result = await(client.call(
                    "session/load",
                    new LoadSessionParams(cwd.toAbsolutePath().normalize().toString(), List.of(), sessionId),
                    LoadSessionResult.class,
                    timeout
            ));
            return new SessionResult(sessionId, modelsOf(result.models(), result.configOptions()),
                    modesOf(result.modes(), result.configOptions()));
        } finally {
            replaying = false;
        }
    }

    // session/new models: legacy `models` field first; newer bridges expose the picker
    // as the "model" configOption (options[].value = selectable model id/alias).
    private SessionModelState modelsOf(SessionModelState models, List<ConfigOption> configOptions) {
        if (models != null && models.availableModels() != null) {
            modelViaConfigOption = false;
            return models;
        }
        ConfigOption model = configOptions == null ? null
                : configOptions.stream().filter(o -> "model".equals(o.id())).findFirst().orElse(null);
        if (model == null || model.options() == null) {
            return models;
        }
        modelViaConfigOption = true;
        return new SessionModelState(
                model.options().stream()
                        .filter(choice -> choice.value() != null)
                        .map(choice -> new ModelInfo(choice.value(), choice.name(), choice.description()))
                        .toList(),
                model.currentValue()
        );
    }

    // Режимы сессии (default/plan/…): поле `modes` из session/new либо configOption "mode"
    // у бриджей, которые перевели выбор режима на configOptions.
    private SessionModeState modesOf(SessionModeState modes, List<ConfigOption> configOptions) {
        if (modes != null && modes.availableModes() != null) {
            modeViaConfigOption = false;
            return modes;
        }
        ConfigOption mode = configOptions == null ? null
                : configOptions.stream().filter(o -> "mode".equals(o.id())).findFirst().orElse(null);
        if (mode == null || mode.options() == null) {
            return modes;
        }
        modeViaConfigOption = true;
        return new SessionModeState(
                mode.currentValue(),
                mode.options().stream()
                        .filter(choice -> choice.value() != null)
                        .map(choice -> new ModeInfo(choice.value(), choice.name()))
                        .toList()
        );
    }

    /** Переключает режим сессии агента ({@code session/set_mode} или configOption "mode"). */
    public void setMode(String sessionId, String modeId, Duration timeout) {
        if (modeViaConfigOption) {
            await(client.call(
                    "session/set_config_option",
                    new SetConfigOptionParams(sessionId, "mode", modeId),
                    SetSessionModelResult.class,
                    timeout
            ));
            return;
        }
        await(client.call(
                "session/set_mode",
                new SetSessionModeParams(sessionId, modeId),
                SetSessionModelResult.class,
                timeout
        ));
    }

    // timeout == null -> unbounded wait; every run-path caller passes a deadline.
    public void setModel(String sessionId, String modelId, Duration timeout) {
        // session/set_model was removed from newer bridges; the model configOption
        // is set via session/set_config_option there.
        if (modelViaConfigOption) {
            await(client.call(
                    "session/set_config_option",
                    new SetConfigOptionParams(sessionId, "model", modelId),
                    SetSessionModelResult.class,
                    timeout
            ));
            return;
        }
        await(client.call(
                "session/set_model",
                new SetSessionModelParams(sessionId, modelId),
                SetSessionModelResult.class,
                timeout
        ));
    }

    public PromptTurnResult prompt(
            String sessionId,
            String text,
            AcpTurnPolicy turnPolicy,
            AcpTurnListener listener,
            Duration timeout
    ) {
        return prompt(sessionId, text, turnPolicy, listener, timeout, List.of());
    }

    public PromptTurnResult prompt(
            String sessionId, String text, AcpTurnPolicy turnPolicy, AcpTurnListener listener,
            Duration timeout, List<Path> readOnlyRoots
    ) {
        AcpCompletionBarrier completion = turnPolicy == AcpTurnPolicy.AI_NODE && codingAgent != null
                ? new AcpCompletionBarrier(sessionId, timeout) : null;
        clientCancelled.set(false);
        TurnScope scope = new TurnScope(sessionId, turnPolicy, listener,
                readOnlyRoots.stream().map(AcpClientSideConnection::resolvedPath).toList(), completion);
        synchronized (activityLock) {
            if (!activeTurn.compareAndSet(null, scope)) {
                throw new AcpRuntimeException("ACP_TURN_ALREADY_ACTIVE", "Another ACP turn is already active");
            }
            if (completion != null) {
                completion.inherit(sessionActivities.get(sessionId));
                if (observesChildren()) sessionActivities.put(sessionId, completion);
            }
        }
        try {
            if (completion != null) {
                verifyCompletionSupport();
                if (hasFailed()) {
                    throw AcpCompletionBarrier.error("OBSERVATION_LOST", "ACP connection is unavailable");
                }
                if (qwenFamily()) completion.baseline(taskSnapshot(sessionId, completion));
                if (!completion.childrenComplete()) {
                    throw AcpCompletionBarrier.error("RESIDUAL_WORK", "Previous child work is unfinished or unconfirmed after session load");
                }
            }
            PromptResult result = await(client.call(
                    "session/prompt",
                    new PromptParams(sessionId, List.of(ContentBlock.text(text))),
                    PromptResult.class,
                    completion == null ? timeout : completion.remaining()
            ));
            TokenUsage usage = parseAcpUsage(result.usage());
            if (usage.known()) {
                scope.listener().onUsage(usage, "acp:session/prompt.usage");
            }
            if (completion != null && !clientCancelled.get()) {
                requireSuccessfulStop(result.stopReason());
                scope.listener().onThought("[ACP completion] Waiting for child work and parent result processing; provider="
                        + codingAgent + "; ACP=1; bridge=" + (agentInfo == null ? "unknown" : agentInfo.path("name").asText()
                        + "@" + agentInfo.path("version").asText()) + "\n");
                if (qwenFamily()) {
                    while (!completion.tasksComplete(taskSnapshot(sessionId, completion))) completion.awaitChange();
                } else {
                    while (true) {
                        while (!completion.childrenComplete()) completion.awaitChange();
                        if (!completion.takeFinalizationRequired()) break;
                        result = await(client.call("session/prompt", new PromptParams(sessionId, List.of(ContentBlock.text(
                                "All observed child work has now finished. Consume the child results and write the step summary for this turn according to your original instructions. Do not repeat the original task or relaunch completed work."))),
                                PromptResult.class, completion.remaining()));
                        requireSuccessfulStop(result.stopReason());
                        TokenUsage finalUsage = parseAcpUsage(result.usage());
                        if (finalUsage.known()) scope.listener().onUsage(finalUsage, "acp:session/prompt.usage");
                    }
                }
                completion.check();
                scope.listener().onThought("[ACP completion] Child work and parent processing completed\n");
            }
            return new PromptTurnResult(result.stopReason(), scope.message().toString());
        } catch (RuntimeException ex) {
            try {
                client.notify("session/cancel", Map.of("sessionId", sessionId));
            } catch (RuntimeException cancelFailure) {
                ex.addSuppressed(cancelFailure);
            }
            if (completion != null && (!(ex instanceof AcpRuntimeException acp)
                    || !acp.getErrorCode().startsWith("ACP_COMPLETION_"))) {
                AcpRuntimeException wrapped = AcpCompletionBarrier.error("OBSERVATION_LOST", "Cannot confirm AI attempt completion");
                if (ex instanceof AcpRuntimeException original && original.getErrorCode() != null) {
                    // Keep the agent-reported code reachable for callers (context
                    // compaction recovery) without reopening session-resume retries.
                    wrapped = new AcpRuntimeException(wrapped.getErrorCode(), wrapped.getMessage(),
                            Map.of("original_error_code", original.getErrorCode()));
                }
                throw withCause(wrapped, ex);
            }
            throw ex;
        } finally {
            activeTurn.compareAndSet(scope, null);
        }
    }

    public void cancel(String sessionId) {
        // Client-initiated cancel (context compaction watch, gate stream teardown).
        // The caller drives the next step itself: a returning "cancelled" turn is
        // a normal result for it, not a completion failure, and the barrier keeps
        // its live state for the follow-up turn in the same session.
        TurnScope scope = activeTurn.get();
        if (scope != null && scope.completion() != null && scope.completion().owns(sessionId)) {
            clientCancelled.set(true);
        }
        client.notify("session/cancel", Map.of("sessionId", sessionId));
    }

    /**
     * Abort the active turn (if any) by completing its pending
     * {@code session/prompt} future exceptionally. The {@code prompt()} method,
     * blocked on {@code .join()}, then throws and its catch fires a single
     * {@code session/cancel} notify while its finally clears {@code activeTurn}.
     * <p>
     * Does NOT send {@code session/cancel} itself — {@code prompt()}'s catch
     * already does that once; sending it here would double-notify. No-op when no
     * turn is active.
     *
     * @param reason human-readable reason surfaced as the ACP error message
     */
    public void abortActiveTurn(String reason) {
        if (activeTurn.get() == null) {
            return;
        }
        client.abortPending(new AcpRuntimeException("ACP_CLIENT_GONE", reason));
    }

    public boolean isAlive() {
        return client.isAlive();
    }

    public boolean hasFailed() {
        return client.failureSignal().isDone();
    }

    public String takeStderrTail() {
        return client.takeStderrTail();
    }

    public Process process() {
        return process;
    }

    /**
     * True while a {@code session/prompt} turn is in flight on this connection.
     * Used by the session store's eviction to skip sessions mid-generation
     * (killing an in-flight stream drops a half-finished reply on the floor).
     */
    public boolean hasActiveTurn() {
        return activeTurn.get() != null;
    }

    private <T> T await(CompletableFuture<T> future) {
        try {
            return future.join();
        } catch (CompletionException ex) {
            Throwable cause = ex.getCause();
            if (cause instanceof AcpRuntimeException acpException) {
                throw acpException;
            }
            if (cause instanceof TimeoutException) {
                throw withCause(new AcpRuntimeException("ACP_TIMEOUT", "ACP call timed out"), cause);
            }
            String message = cause == null || cause.getMessage() == null
                    ? ex.getMessage()
                    : cause.getMessage();
            throw withCause(new AcpRuntimeException("ACP_CALL_FAILED", message), cause);
        }
    }

    private AcpRuntimeException withCause(AcpRuntimeException exception, Throwable cause) {
        if (cause != null) {
            exception.initCause(cause);
        }
        return exception;
    }

    private Object handlePermission(JsonNode params) {
        TurnScope scope = requireActiveTurn();
        requireKnownSession(params);
        RequestPermissionParams request = objectMapper.convertValue(params, RequestPermissionParams.class);
        AcpUserQuestion question = userQuestion(request);
        if (question != null && scope.listener() != null) {
            java.util.concurrent.CompletionStage<Map<String, String>> answer = scope.listener().onUserQuestion(question);
            if (answer != null) {
                // вопрос человеку не меняет файлы — допустим в любой политике хода, если слушатель умеет спросить
                String submit = preferOnce(request.options(), "allow")
                        .map(PermissionOption::optionId)
                        .orElse(null);
                return answer.handle((answers, failure) -> failure != null || answers == null || submit == null
                        ? RequestPermissionResult.cancelled()
                        : RequestPermissionResult.answered(submit, answers)).toCompletableFuture();
            }
        }
        if (scope.turnPolicy() == AcpTurnPolicy.REPO_CHAT_PLAN) {
            // «План» чата: инструменты без побочных эффектов (ACP kind read/search/think)
            // разрешаются, остальные (execute, edit, delete, move, fetch, switch_mode, other) отклоняются
            // точечно вариантом reject. Запись через файловый канал запрещена отдельно.
            String kind = request.toolCall() == null ? null : request.toolCall().path("kind").asText(null);
            String wanted = kind != null && READ_ONLY_TOOL_KINDS.contains(kind) ? "allow" : "reject";
            // сессия агента общая для «Плана» и «Правок»: вариант *_always запомнился бы агентом и
            // продолжил действовать в следующих ходах «Правок», поэтому предпочитается разовый *_once
            return preferOnce(request.options(), wanted)
                    .map(option -> RequestPermissionResult.selected(option.optionId()))
                    .orElseGet(RequestPermissionResult::cancelled);
        }
        if (scope.turnPolicy() == AcpTurnPolicy.ASK_AGENT) {
            // Ask-агент отвечает текстом и не меняет файлы; разрешение на инструмент выдать
            // нельзя и точечно: toolCall не несёт пути, а «read» у агентских Read/Grep читает
            // хост целиком (процесс без песочницы). Воркспейс-файлы ассистент читает через
            // отдельный колбэк fs/read_text_file — он проверяется guarded_path.
            return RequestPermissionResult.cancelled();
        }
        return request.options().stream()
                .filter(option -> option.kind() != null && option.kind().startsWith("allow"))
                .findFirst()
                .map(option -> RequestPermissionResult.selected(option.optionId()))
                .orElseGet(RequestPermissionResult::cancelled);
    }

    /**
     * Вариант разрешения с ACP kind {@code <prefix>_once}, а если его нет — любой {@code <prefix>*}
     * (например, единственный {@code reject_always}).
     */
    static java.util.Optional<PermissionOption> preferOnce(List<PermissionOption> options, String prefix) {
        if (options == null) {
            return java.util.Optional.empty();
        }
        String once = prefix + "_once";
        return options.stream()
                .filter(option -> once.equals(option.kind()))
                .findFirst()
                .or(() -> options.stream()
                        .filter(option -> option.kind() != null && option.kind().startsWith(prefix))
                        .findFirst());
    }

    /** Вопрос ask_user_question (qwen-code): запрос разрешения с {@code _meta.qwenInteractionKind = user_question}. */
    static AcpUserQuestion userQuestion(RequestPermissionParams request) {
        JsonNode toolCall = request.toolCall();
        if (toolCall == null) {
            return null;
        }
        JsonNode meta = toolCall.path("_meta");
        if (!"user_question".equals(meta.path("qwenInteractionKind").asText(null))) {
            return null;
        }
        List<AcpUserQuestion.Question> questions = new java.util.ArrayList<>();
        for (JsonNode item : meta.path("qwenQuestions")) {
            List<AcpUserQuestion.Option> options = new java.util.ArrayList<>();
            for (JsonNode option : item.path("options")) {
                options.add(new AcpUserQuestion.Option(option.path("label").asText(""),
                        option.path("description").asText(null)));
            }
            questions.add(new AcpUserQuestion.Question(item.path("header").asText(null),
                    item.path("question").asText(""), item.path("multiSelect").asBoolean(false), options));
        }
        if (questions.isEmpty()) {
            return null;
        }
        return new AcpUserQuestion(toolCall.path("toolCallId").asText(null), questions);
    }

    private Object handleReadTextFile(JsonNode params) {
        requireKnownSession(params);
        ReadTextFileParams request = objectMapper.convertValue(params, ReadTextFileParams.class);
        Path path = guardedPath(request.path(), false);
        try {
            List<String> lines = Files.readAllLines(path);
            int start = request.line() == null ? 0 : Math.max(request.line() - 1, 0);
            if (start >= lines.size()) {
                return new ReadTextFileResult("");
            }
            int end = request.limit() == null ? lines.size() : Math.min(start + request.limit(), lines.size());
            return new ReadTextFileResult(String.join("\n", lines.subList(start, end)));
        } catch (IOException ex) {
            throw new AcpRuntimeException("ACP_FILE_READ_FAILED", "Failed to read file: " + request.path());
        }
    }

    private Object handleWriteTextFile(JsonNode params) {
        TurnScope scope = requireActiveTurn();
        requireKnownSession(params);
        if (scope.turnPolicy() == AcpTurnPolicy.ASK_AGENT) {
            throw new AcpRuntimeException("ACP_WRITE_DENIED", "Ask-agent turns cannot write files");
        }
        if (scope.turnPolicy() == AcpTurnPolicy.REPO_CHAT_PLAN) {
            throw new AcpRuntimeException("ACP_WRITE_DENIED", "Plan turns cannot write files");
        }
        WriteTextFileParams request = objectMapper.convertValue(params, WriteTextFileParams.class);
        Path path = guardedPath(request.path(), true);
        try {
            if (path.getParent() != null) {
                Files.createDirectories(path.getParent());
            }
            Files.writeString(path, request.content() == null ? "" : request.content());
            return new WriteTextFileResult();
        } catch (IOException ex) {
            throw new AcpRuntimeException("ACP_FILE_WRITE_FAILED", "Failed to write file: " + request.path());
        }
    }

    private Path guardedPath(String rawPath, boolean write) {
        Path path = Path.of(rawPath == null ? "" : rawPath).toAbsolutePath().normalize();
        TurnScope scope = activeTurn.get();
        List<Path> readOnlyRoots = scope == null ? List.of() : scope.readOnlyRoots();
        if (!readOnlyRoots.isEmpty()) {
            Path resolved = resolvedPath(path);
            boolean inReadOnlyRoot = readOnlyRoots.stream().anyMatch(resolved::startsWith);
            if (inReadOnlyRoot) {
                if (write) throw new AcpRuntimeException("ACP_WRITE_DENIED", "Benchmark input workspaces are read-only");
                return resolved;
            }
            // Do not let an input symlink grant access beyond the explicitly permitted roots.
            if (!resolved.startsWith(resolvedPath(workspaceRoot))) {
                throw new AcpRuntimeException("ACP_PATH_DENIED", "ACP file path escapes permitted workspaces");
            }
        }
        // Агент может прислать канонический путь корня (macOS: /tmp → /private/tmp). Это тот же
        // каталог: сравнение остаётся лексическим, симлинки внутри пути не раскрываются.
        if (!path.startsWith(workspaceRoot) && !path.startsWith(resolvedPath(workspaceRoot))) {
            throw new AcpRuntimeException("ACP_PATH_DENIED", "ACP file path escapes run workspace");
        }
        return path;
    }

    private static Path resolvedPath(Path path) {
        Path absolute = path.toAbsolutePath().normalize();
        try {
            if (Files.exists(absolute, java.nio.file.LinkOption.NOFOLLOW_LINKS)) return absolute.toRealPath();
            Path parent = absolute.getParent();
            return parent == null ? absolute : resolvedPath(parent).resolve(absolute.getFileName());
        } catch (IOException ex) {
            throw new AcpRuntimeException("ACP_PATH_DENIED", "Cannot resolve ACP file path: " + path);
        }
    }

    private TurnScope requireActiveTurn() {
        TurnScope scope = activeTurn.get();
        if (scope == null) {
            throw new AcpRuntimeException("ACP_CALLBACK_WITHOUT_TURN", "ACP callback received without an active turn");
        }
        return scope;
    }

    private void handleSessionUpdate(JsonNode params) {
        synchronized (activityLock) {
            dispatchSessionUpdate(params);
        }
    }

    private void dispatchSessionUpdate(JsonNode params) {
        SessionUpdateNotification notification = objectMapper.convertValue(params, SessionUpdateNotification.class);
        TurnScope scope = activeTurn.get();
        if (scope == null || !(scope.sessionId().equals(notification.sessionId())
                || scope.completion() != null && scope.completion().owns(notification.sessionId()))) {
            // Retain live activity between attempts. A load replay only supplies
            // associations: historical idle is not proof that restored work stopped.
            JsonNode update = params.path("update");
            if (replaying && update.isObject()) {
                var association = ((com.fasterxml.jackson.databind.node.ObjectNode) update).deepCopy();
                association.remove("state");
                update = association;
            }
            for (AcpCompletionBarrier activity : sessionActivities.values()) {
                if (activity.owns(notification.sessionId())) {
                    activity.update(notification.sessionId(), update);
                    break;
                }
            }
            return;
        }
        if (scope.completion() != null) scope.completion().update(notification.sessionId(), params.path("update"));
        SessionUpdate update = notification.update();
        if (update instanceof SessionUpdate.AgentMessageChunk chunk && chunk.content() != null) {
            String text = chunk.content().text();
            if (scope.sessionId().equals(notification.sessionId())) scope.message().append(text == null ? "" : text);
            scope.listener().onMessage(text);
            TokenUsage usage = parseAcpUsage(chunk.usageNode());
            if (usage.known()) {
                scope.listener().onUsage(usage, "acp:session/update.agent_message_chunk._meta.usage");
            }
        } else if (update instanceof SessionUpdate.AgentThoughtChunk chunk && chunk.content() != null) {
            scope.listener().onThought(chunk.content().text());
        } else if (update instanceof SessionUpdate.ToolCall toolCall) {
            scope.listener().onToolCall(toolCall.toolCallId(), toolCall.title(), toolCall.kind(), toolCall.status());
        } else if (update instanceof SessionUpdate.ToolCallUpdate toolCallUpdate) {
            scope.listener().onToolCallUpdate(toolCallUpdate.toolCallId(), toolCallUpdate.status());
        } else if (update instanceof SessionUpdate.TokenUsageUpdate usageUpdate) {
            TokenUsage usage = parseAcpUsage(usageUpdate.usageNode());
            if (usage.known()) {
                scope.listener().onUsage(usage, "acp:session/update.token_usage");
            }
        }
    }

    private void requireKnownSession(JsonNode params) {
        TurnScope scope = activeTurn.get();
        if (scope != null && scope.completion() != null && !scope.completion().owns(params.path("sessionId").asText())) {
            var failure = AcpCompletionBarrier.error("UNKNOWN_SESSION", "Callback from unannounced session");
            scope.completion().fail(failure);
            throw failure;
        }
    }

    private void handleBackgroundEndTurn(JsonNode params) {
        TurnScope scope = activeTurn.get();
        if (scope != null && scope.completion() != null) scope.completion().notificationEnd(params);
    }

    private void handleOpenCodeChildUpdate(JsonNode params) {
        if (!"opencode".equals(codingAgent)) return;
        synchronized (activityLock) {
            String root = params.path("rootSessionId").asText();
            AcpCompletionBarrier activity = sessionActivities.get(root);
            if (activity == null) return;
            String parent = params.path("parentSessionId").asText();
            String child = params.path("childSessionId").asText();
            if (!activity.owns(parent) || child.isBlank()) {
                activity.fail(AcpCompletionBarrier.error("OBSERVATION_LOST", "Invalid OpenCode child association"));
                return;
            }
            var association = objectMapper.createObjectNode();
            association.put("sessionUpdate", "subagent_update");
            association.put("sessionId", child);
            if ("status".equals(params.path("type").asText()) && !replaying) {
                String status = params.path("status").asText();
                var state = association.putObject("state");
                switch (status) {
                    case "created", "running" -> state.put("state", "running");
                    case "completed" -> { state.put("state", "idle"); state.put("stopReason", "end_turn"); }
                    case "failed", "interrupted" -> { state.put("state", "idle"); state.put("stopReason", status); }
                    default -> state.put("state", "unknown");
                }
            }
            activity.update(parent, association);
            if ("update".equals(params.path("type").asText())) {
                var notification = objectMapper.createObjectNode();
                notification.put("sessionId", child);
                notification.set("update", params.path("update"));
                dispatchSessionUpdate(notification);
            }
        }
    }

    private boolean observesChildren() {
        return "codex".equals(codingAgent) || "opencode".equals(codingAgent);
    }

    private boolean qwenFamily() {
        return "qwen".equals(codingAgent) || "gigacode".equals(codingAgent);
    }

    private JsonNode taskSnapshot(String sessionId, AcpCompletionBarrier completion) {
        Duration remaining = completion.remaining();
        Duration timeout = remaining == null || remaining.compareTo(Duration.ofSeconds(5)) > 0
                ? Duration.ofSeconds(5) : remaining;
        return await(client.call("qwen/status/session/tasks", Map.of("sessionId", sessionId), JsonNode.class, timeout));
    }

    private void verifyCompletionSupport() {
        if (qwenFamily()) return; // The status RPC is probed before any model work.
        String name = agentInfo == null ? "" : agentInfo.path("name").asText();
        String version = agentInfo == null ? "" : agentInfo.path("version").asText();
        if ("claude".equals(codingAgent) && name.contains("claude") && versionAtLeast(version, 0, 59, 0)) return;
        if ("codex".equals(codingAgent) && name.contains("codex") && versionAtLeast(version, 2, 6, 0)) return;
        if ("opencode".equals(codingAgent) && "OpenCode".equalsIgnoreCase(name) && agentCapabilities != null
                && agentCapabilities.path("_meta").path(OPENCODE_CHILD_UPDATES).asBoolean()) return;
        throw AcpCompletionBarrier.error("UNSUPPORTED", "No verified AI completion contract for " + codingAgent
                + " (" + name + " " + version + "). Upgrade to a supported ACP bridge.");
    }

    private static boolean versionAtLeast(String version, int major, int minor, int patch) {
        if (!version.matches("[0-9]+\\.[0-9]+\\.[0-9]+")) return false;
        String[] parts = version.split("\\.");
        int[] minimum = {major, minor, patch};
        try {
            for (int i = 0; i < 3; i++) {
                int comparison = Integer.compare(Integer.parseInt(parts[i]), minimum[i]);
                if (comparison != 0) return comparison > 0;
            }
            return true;
        } catch (NumberFormatException ex) {
            return false;
        }
    }

    private void requireSuccessfulStop(String stopReason) {
        if (!"end_turn".equals(stopReason)) throw AcpCompletionBarrier.error("STOPPED", "AI turn stopped: " + stopReason);
    }

    private TokenUsage parseAcpUsage(JsonNode usageNode) {
        TokenUsage usage = TokenUsageParserSupport.parseAcpUsage(usageNode);
        if (usage.known() && (usageNode.path("cumulative").asBoolean()
                || "session".equals(usageNode.path("scope").textValue()))) {
            return new TokenUsage(usage.inputTokens(), usage.outputTokens(), usage.cachedInputTokens(),
                    usage.cacheCreationInputTokens(), usage.cacheReadInputTokens(), usage.reasoningOutputTokens(),
                    usage.totalTokens(), true, 1, 0, Map.of("cumulative", true));
        }
        return usage;
    }

    @Override
    public void close() {
        client.close();
    }

    private record TurnScope(
            String sessionId,
            AcpTurnPolicy turnPolicy,
            AcpTurnListener listener,
            StringBuilder message,
            List<Path> readOnlyRoots,
            AcpCompletionBarrier completion
    ) {
        TurnScope(String sessionId, AcpTurnPolicy turnPolicy, AcpTurnListener listener, List<Path> readOnlyRoots, AcpCompletionBarrier completion) {
            this(sessionId, turnPolicy, listener == null ? new AcpTurnListener() {
                @Override
                public AcpTurnPolicy turnPolicy() {
                    return turnPolicy;
                }
            } : listener, new StringBuilder(), List.copyOf(readOnlyRoots), completion);
        }
    }

    public record SessionResult(String sessionId, SessionModelState models, SessionModeState modes) {
        public SessionResult(String sessionId, SessionModelState models) {
            this(sessionId, models, null);
        }
    }

    /** Режимы сессии агента из session/new: текущий и доступные (default, plan, …). */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record SessionModeState(String currentModeId, List<ModeInfo> availableModes) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record ModeInfo(String id, String name) {
    }

    record SetSessionModeParams(String sessionId, String modeId) {
    }

    public record PromptTurnResult(String stopReason, String text) {
    }

    record InitializeParams(int protocolVersion, ClientCapabilities clientCapabilities, ClientInfo clientInfo) {
    }

    record ClientInfo(String name, String version) {
    }

    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    record ClientCapabilities(FsCapability fs, boolean terminal, Map<String, Object> subagents,
                              @JsonProperty("_meta") Map<String, Object> meta) {
    }

    record FsCapability(boolean readTextFile, boolean writeTextFile) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record InitializeResult(int protocolVersion, JsonNode agentInfo, JsonNode agentCapabilities) {
    }

    record NewSessionParams(String cwd, List<Object> mcpServers) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record NewSessionResult(String sessionId, SessionModelState models, List<ConfigOption> configOptions,
                            SessionModeState modes) {
    }

    record LoadSessionParams(String cwd, List<Object> mcpServers, String sessionId) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record LoadSessionResult(SessionModelState models, List<ConfigOption> configOptions, SessionModeState modes) {
    }

    record SetSessionModelParams(String sessionId, String modelId) {
    }

    record SetConfigOptionParams(String sessionId, String configId, String value) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record ConfigOption(String id, String currentValue, List<ConfigOptionChoice> options) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record ConfigOptionChoice(String value, String name, String description) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record SetSessionModelResult() {
    }

    record PromptParams(String sessionId, List<ContentBlock> prompt) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record PromptResult(String stopReason, JsonNode usage) {
    }

    record ContentBlock(String type, String text) {
        static ContentBlock text(String text) {
            return new ContentBlock("text", text);
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record SessionModelState(List<ModelInfo> availableModels, String currentModelId) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record ModelInfo(String modelId, String name, String description, @JsonProperty("_meta") JsonNode meta) {
        public ModelInfo(String modelId, String name, String description) {
            this(modelId, name, description, null);
        }

        /**
         * Контекстное окно модели из каталога агента ({@code _meta.contextLimit});
         * null, если каталог его не отдаёт.
         */
        public Long contextLimit() {
            if (meta == null) {
                return null;
            }
            JsonNode limit = meta.path("contextLimit");
            return limit.isMissingNode() || !limit.canConvertToLong() ? null : limit.asLong();
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record SessionUpdateNotification(String sessionId, SessionUpdate update) {
    }

    @JsonTypeInfo(use = JsonTypeInfo.Id.NAME, include = JsonTypeInfo.As.EXISTING_PROPERTY, property = "sessionUpdate", defaultImpl = SessionUpdate.Unknown.class)
    @JsonSubTypes({
            @JsonSubTypes.Type(value = SessionUpdate.AgentMessageChunk.class, name = "agent_message_chunk"),
            @JsonSubTypes.Type(value = SessionUpdate.AgentThoughtChunk.class, name = "agent_thought_chunk"),
            @JsonSubTypes.Type(value = SessionUpdate.ToolCall.class, name = "tool_call"),
            @JsonSubTypes.Type(value = SessionUpdate.ToolCallUpdate.class, name = "tool_call_update"),
            @JsonSubTypes.Type(value = SessionUpdate.TokenUsageUpdate.class, name = "token_usage"),
            @JsonSubTypes.Type(value = SessionUpdate.TokenUsageUpdate.class, name = "turn_usage")
    })
    sealed interface SessionUpdate {
        @JsonIgnoreProperties(ignoreUnknown = true)
        record AgentMessageChunk(ContentBlock content, @JsonProperty("_meta") JsonNode meta) implements SessionUpdate {
            JsonNode usageNode() {
                if (meta != null && meta.has("usage")) {
                    return meta.path("usage");
                }
                return null;
            }
        }

        @JsonIgnoreProperties(ignoreUnknown = true)
        record AgentThoughtChunk(ContentBlock content) implements SessionUpdate {
        }

        @JsonIgnoreProperties(ignoreUnknown = true)
        record ToolCall(String toolCallId, String title, String kind, String status) implements SessionUpdate {
        }

        @JsonIgnoreProperties(ignoreUnknown = true)
        record ToolCallUpdate(String toolCallId, String status) implements SessionUpdate {
        }

        @JsonIgnoreProperties(ignoreUnknown = true)
        record TokenUsageUpdate(JsonNode usage, JsonNode data) implements SessionUpdate {
            JsonNode usageNode() {
                if (usage != null && !usage.isMissingNode() && !usage.isNull()) {
                    return usage;
                }
                if (data != null && data.has("usage")) {
                    return data.path("usage");
                }
                return data;
            }
        }

        @JsonIgnoreProperties(ignoreUnknown = true)
        record Unknown() implements SessionUpdate {
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record RequestPermissionParams(String sessionId, JsonNode toolCall, List<PermissionOption> options) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record PermissionOption(String optionId, String name, String kind) {
    }

    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    record RequestPermissionResult(Outcome outcome, Map<String, String> answers) {
        record Outcome(String outcome, String optionId) {
        }

        static RequestPermissionResult selected(String optionId) {
            return new RequestPermissionResult(new Outcome("selected", optionId), null);
        }

        /** Ответ на ask_user_question: выбран вариант отправки, ответы по индексам вопросов. */
        static RequestPermissionResult answered(String optionId, Map<String, String> answers) {
            return new RequestPermissionResult(new Outcome("selected", optionId), Map.copyOf(answers));
        }

        static RequestPermissionResult cancelled() {
            return new RequestPermissionResult(new Outcome("cancelled", null), null);
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record ReadTextFileParams(String sessionId, String path, Integer line, Integer limit) {
    }

    record ReadTextFileResult(String content) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record WriteTextFileParams(String sessionId, String path, String content) {
    }

    record WriteTextFileResult() {
    }
}
