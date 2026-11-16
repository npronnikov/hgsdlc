package ru.hgd.sdlc.adapters.plugin.agent.acp;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonSubTypes;
import com.fasterxml.jackson.annotation.JsonTypeInfo;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import ru.hgd.sdlc.application.execution.acp.AcpTurnListener;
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

    private final ObjectMapper objectMapper;
    private final Path workspaceRoot;
    private final Process process;
    private final AcpJsonRpcClient client;
    private final AtomicReference<TurnScope> activeTurn = new AtomicReference<>();
    // Agent capability detected at session/new: newer bridges (e.g. claude-agent-acp >= 0.69)
    // report models as the "model" configOption and dropped session/set_model.
    private volatile boolean modelViaConfigOption = false;

    public AcpClientSideConnection(Process process, Path workspaceRoot, ObjectMapper objectMapper) {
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
                Map.of("session/update", this::handleSessionUpdate)
        );
    }

    // timeout == null -> unbounded wait; every run-path caller passes a deadline.
    public void initialize(Duration timeout) {
        await(client.call("initialize", new InitializeParams(
                PROTOCOL_VERSION,
                new ClientCapabilities(new FsCapability(true, true), false),
                new ClientInfo("hgsdlc-backend", "0.1.0")
        ), InitializeResult.class, timeout));
    }

    // timeout == null -> unbounded wait; every run-path caller passes a deadline.
    public SessionResult newSession(Path cwd, Duration timeout) {
        NewSessionResult result = await(client.call(
                "session/new",
                new NewSessionParams(cwd.toAbsolutePath().normalize().toString(), List.of()),
                NewSessionResult.class,
                timeout
        ));
        return new SessionResult(result.sessionId(), modelsOf(result.models(), result.configOptions()));
    }

    // timeout == null -> unbounded wait; every run-path caller passes a deadline.
    public SessionResult loadSession(Path cwd, String sessionId, Duration timeout) {
        LoadSessionResult result = await(client.call(
                "session/load",
                new LoadSessionParams(cwd.toAbsolutePath().normalize().toString(), List.of(), sessionId),
                LoadSessionResult.class,
                timeout
        ));
        return new SessionResult(sessionId, modelsOf(result.models(), result.configOptions()));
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
        TurnScope scope = new TurnScope(sessionId, turnPolicy, listener,
                readOnlyRoots.stream().map(AcpClientSideConnection::resolvedPath).toList());
        if (!activeTurn.compareAndSet(null, scope)) {
            throw new AcpRuntimeException("ACP_TURN_ALREADY_ACTIVE", "Another ACP turn is already active");
        }
        try {
            PromptResult result = await(client.call(
                    "session/prompt",
                    new PromptParams(sessionId, List.of(ContentBlock.text(text))),
                    PromptResult.class,
                    timeout
            ));
            TokenUsage usage = parseAcpUsage(result.usage());
            if (usage.known()) {
                scope.listener().onUsage(usage, "acp:session/prompt.usage");
            }
            return new PromptTurnResult(result.stopReason(), scope.message().toString());
        } catch (RuntimeException ex) {
            client.notify("session/cancel", Map.of("sessionId", sessionId));
            throw ex;
        } finally {
            activeTurn.compareAndSet(scope, null);
        }
    }

    public void cancel(String sessionId) {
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
        RequestPermissionParams request = objectMapper.convertValue(params, RequestPermissionParams.class);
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

    private Object handleReadTextFile(JsonNode params) {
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
        if (scope.turnPolicy() == AcpTurnPolicy.ASK_AGENT) {
            throw new AcpRuntimeException("ACP_WRITE_DENIED", "Ask-agent turns cannot write files");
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
        if (!path.startsWith(workspaceRoot)) {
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
        SessionUpdateNotification notification = objectMapper.convertValue(params, SessionUpdateNotification.class);
        TurnScope scope = activeTurn.get();
        if (scope == null || !scope.sessionId().equals(notification.sessionId())) {
            return;
        }
        SessionUpdate update = notification.update();
        if (update instanceof SessionUpdate.AgentMessageChunk chunk && chunk.content() != null) {
            String text = chunk.content().text();
            scope.message().append(text == null ? "" : text);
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

    private TokenUsage parseAcpUsage(JsonNode usageNode) {
        return TokenUsageParserSupport.parseAcpUsage(usageNode);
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
            List<Path> readOnlyRoots
    ) {
        TurnScope(String sessionId, AcpTurnPolicy turnPolicy, AcpTurnListener listener, List<Path> readOnlyRoots) {
            this(sessionId, turnPolicy, listener == null ? new AcpTurnListener() {
                @Override
                public AcpTurnPolicy turnPolicy() {
                    return turnPolicy;
                }
            } : listener, new StringBuilder(), List.copyOf(readOnlyRoots));
        }
    }

    public record SessionResult(String sessionId, SessionModelState models) {
    }

    public record PromptTurnResult(String stopReason, String text) {
    }

    record InitializeParams(int protocolVersion, ClientCapabilities clientCapabilities, ClientInfo clientInfo) {
    }

    record ClientInfo(String name, String version) {
    }

    record ClientCapabilities(FsCapability fs, boolean terminal) {
    }

    record FsCapability(boolean readTextFile, boolean writeTextFile) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record InitializeResult(int protocolVersion) {
    }

    record NewSessionParams(String cwd, List<Object> mcpServers) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record NewSessionResult(String sessionId, SessionModelState models, List<ConfigOption> configOptions) {
    }

    record LoadSessionParams(String cwd, List<Object> mcpServers, String sessionId) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record LoadSessionResult(SessionModelState models, List<ConfigOption> configOptions) {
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

        record Unknown() implements SessionUpdate {
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record RequestPermissionParams(String sessionId, JsonNode toolCall, List<PermissionOption> options) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record PermissionOption(String optionId, String name, String kind) {
    }

    record RequestPermissionResult(Outcome outcome) {
        record Outcome(String outcome, String optionId) {
        }

        static RequestPermissionResult selected(String optionId) {
            return new RequestPermissionResult(new Outcome("selected", optionId));
        }

        static RequestPermissionResult cancelled() {
            return new RequestPermissionResult(new Outcome("cancelled", null));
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
