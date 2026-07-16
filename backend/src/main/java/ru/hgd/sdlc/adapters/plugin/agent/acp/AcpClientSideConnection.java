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
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;

public class AcpClientSideConnection implements AutoCloseable {
    private static final int PROTOCOL_VERSION = 1;

    private final ObjectMapper objectMapper;
    private final Path workspaceRoot;
    private final AcpJsonRpcClient client;
    private final AtomicReference<TurnScope> activeTurn = new AtomicReference<>();

    public AcpClientSideConnection(Process process, Path workspaceRoot, ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
        this.workspaceRoot = workspaceRoot.toAbsolutePath().normalize();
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

    public void initialize() {
        await(client.call("initialize", new InitializeParams(
                PROTOCOL_VERSION,
                new ClientCapabilities(new FsCapability(true, true), false),
                new ClientInfo("hgsdlc-backend", "0.1.0")
        ), InitializeResult.class));
    }

    public SessionResult newSession(Path cwd) {
        NewSessionResult result = await(client.call(
                "session/new",
                new NewSessionParams(cwd.toAbsolutePath().normalize().toString(), List.of()),
                NewSessionResult.class
        ));
        return new SessionResult(result.sessionId(), result.models());
    }

    public SessionResult loadSession(Path cwd, String sessionId) {
        LoadSessionResult result = await(client.call(
                "session/load",
                new LoadSessionParams(cwd.toAbsolutePath().normalize().toString(), List.of(), sessionId),
                LoadSessionResult.class
        ));
        return new SessionResult(sessionId, result.models());
    }

    public void setModel(String sessionId, String modelId) {
        await(client.call("session/set_model", new SetSessionModelParams(sessionId, modelId), SetSessionModelResult.class));
    }

    public PromptTurnResult prompt(
            String sessionId,
            String text,
            AcpTurnPolicy turnPolicy,
            AcpTurnListener listener,
            Duration timeout
    ) {
        TurnScope scope = new TurnScope(sessionId, turnPolicy, listener);
        if (!activeTurn.compareAndSet(null, scope)) {
            throw new AcpRuntimeException("ACP_TURN_ALREADY_ACTIVE", "Another ACP turn is already active");
        }
        try {
            PromptResult result = await(client.call(
                    "session/prompt",
                    new PromptParams(sessionId, List.of(ContentBlock.text(text))),
                    PromptResult.class
            ).orTimeout(timeout.toMillis(), TimeUnit.MILLISECONDS));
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

    public boolean isAlive() {
        return client.isAlive();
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
        boolean askAgent = scope.turnPolicy() == AcpTurnPolicy.ASK_AGENT;
        if (askAgent) {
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
        Path path = guardedPath(request.path());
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
        Path path = guardedPath(request.path());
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

    private Path guardedPath(String rawPath) {
        Path path = Path.of(rawPath == null ? "" : rawPath).toAbsolutePath().normalize();
        if (!path.startsWith(workspaceRoot)) {
            throw new AcpRuntimeException("ACP_PATH_DENIED", "ACP file path escapes run workspace");
        }
        return path;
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
        TokenUsage openAiUsage = TokenUsageParserSupport.parseOpenAiUsage(usageNode);
        if (openAiUsage.known()) {
            return openAiUsage;
        }
        if (usageNode == null || usageNode.isMissingNode() || usageNode.isNull()) {
            return TokenUsage.unknown();
        }
        boolean hasAny = hasAnyField(
                usageNode,
                "inputTokens",
                "outputTokens",
                "totalTokens",
                "thoughtTokens",
                "cachedReadTokens"
        );
        if (!hasAny) {
            return TokenUsage.unknown();
        }
        long input = longValue(usageNode, "inputTokens");
        long output = longValue(usageNode, "outputTokens");
        long total = usageNode.hasNonNull("totalTokens") ? usageNode.path("totalTokens").asLong() : input + output;
        return new TokenUsage(
                input,
                output,
                0,
                0,
                longValue(usageNode, "cachedReadTokens"),
                longValue(usageNode, "thoughtTokens"),
                total,
                true,
                1,
                0,
                Map.of()
        );
    }

    private boolean hasAnyField(JsonNode node, String... fieldNames) {
        for (String fieldName : fieldNames) {
            if (node.has(fieldName) && !node.path(fieldName).isNull()) {
                return true;
            }
        }
        return false;
    }

    private long longValue(JsonNode node, String fieldName) {
        return node.hasNonNull(fieldName) ? node.path(fieldName).asLong() : 0L;
    }

    @Override
    public void close() {
        client.close();
    }

    private record TurnScope(
            String sessionId,
            AcpTurnPolicy turnPolicy,
            AcpTurnListener listener,
            StringBuilder message
    ) {
        TurnScope(String sessionId, AcpTurnPolicy turnPolicy, AcpTurnListener listener) {
            this(sessionId, turnPolicy, listener == null ? new AcpTurnListener() {
                @Override
                public AcpTurnPolicy turnPolicy() {
                    return turnPolicy;
                }
            } : listener, new StringBuilder());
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
    record NewSessionResult(String sessionId, SessionModelState models) {
    }

    record LoadSessionParams(String cwd, List<Object> mcpServers, String sessionId) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record LoadSessionResult(SessionModelState models) {
    }

    record SetSessionModelParams(String sessionId, String modelId) {
    }

    record SetSessionModelResult() {
    }

    record PromptParams(String sessionId, List<ContentBlock> prompt) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record PromptResult(String stopReason) {
    }

    record ContentBlock(String type, String text) {
        static ContentBlock text(String text) {
            return new ContentBlock("text", text);
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record SessionModelState(List<ModelInfo> availableModels, String currentModelId) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record ModelInfo(String modelId, String name, String description) {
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
