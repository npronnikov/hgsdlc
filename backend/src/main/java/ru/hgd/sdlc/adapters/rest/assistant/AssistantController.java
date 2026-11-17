package ru.hgd.sdlc.adapters.rest.assistant;

import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;
import ru.hgd.sdlc.application.assistant.model.AssistantChatModels;
import ru.hgd.sdlc.application.assistant.model.AssistantScreen;
import ru.hgd.sdlc.application.assistant.model.ChatContext;
import ru.hgd.sdlc.application.assistant.model.TurnContext;
import ru.hgd.sdlc.application.assistant.port.out.AssistantAcpPort;
import ru.hgd.sdlc.application.assistant.service.AssistantChatService;
import ru.hgd.sdlc.application.assistant.service.BenchmarkAssistantArtifacts;
import ru.hgd.sdlc.application.assistant.service.AssistantChatService.Cursor;
import ru.hgd.sdlc.application.assistant.service.AssistantStreamHandler;
import ru.hgd.sdlc.application.assistant.service.ContextDedup;
import ru.hgd.sdlc.application.authz.AuthorizationService;
import ru.hgd.sdlc.application.execution.exception.AcpRuntimeException;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.NotFoundException;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

@Slf4j
@RestController
@RequestMapping("/api/assistant")
@RequiredArgsConstructor
public class AssistantController {
    private static final int IDEMPOTENCY_KEY_MAX_LENGTH = 120;
    private static final long RATE_LIMIT_RETRY_AFTER_SECONDS = 2L;

    private final AssistantAcpPort assistantAcpPort;
    private final AssistantChatService chatService;
    private final AssistantStreamHandler streamHandler;
    private final AuthorizationService authorizationService;
    private final BenchmarkAssistantArtifacts benchmarkArtifacts;

    // -------------------- conversation CRUD --------------------

    @GetMapping("/conversations")
    public ResponseEntity<List<ConversationListItem>> listConversations(
            @RequestParam(value = "limit", required = false) Integer limit,
            @RequestParam(value = "cursor", required = false) String cursor,
            @RequestParam(value = "contextKey", required = false) String contextKey,
            Authentication authentication) {
        User user = (User) authentication.getPrincipal();
        Cursor before = parseCursor(cursor);
        AssistantChatService.ConversationPage page =
                chatService.listConversations(user.getId(), limit, before, contextKey);
        List<ConversationListItem> items = page.rows().stream()
                .map(c -> new ConversationListItem(
                        c.getId().toString(),
                        c.getTitle(),
                        kindCode(c.getConversationKind()),
                        c.getContextKey(),
                        c.getUpdatedAt() == null ? null : c.getUpdatedAt().toString()))
                .toList();
        return cursorResponse(items, page.nextCursor());
    }

    @PostMapping("/conversations")
    public CreateConversationResponse createConversation(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @RequestBody(required = false) CreateConversationRequest request,
            Authentication authentication) {
        User user = (User) authentication.getPrincipal();
        var conv = chatService.createConversation(
                user.getId(), bearerToken(authorization), request == null ? null : request.contextKey());
        return new CreateConversationResponse(
                conv.getId().toString(),
                conv.getTitle(),
                kindCode(conv.getConversationKind()),
                conv.getContextKey(),
                conv.getCreatedAt() == null ? null : conv.getCreatedAt().toString(),
                conv.getUpdatedAt() == null ? null : conv.getUpdatedAt().toString());
    }

    @GetMapping("/conversations/{id}/messages")
    public ResponseEntity<List<ChatMessageResponse>> messages(
            @PathVariable UUID id,
            @RequestParam(value = "limit", required = false) Integer limit,
            @RequestParam(value = "cursor", required = false) String cursor,
            Authentication authentication) {
        User user = (User) authentication.getPrincipal();
        Cursor before = parseCursor(cursor);
        AssistantChatService.MessagePage page = chatService.getMessages(id, user.getId(), limit, before);
        List<ChatMessageResponse> items = page.rows().stream()
                .map(m -> new ChatMessageResponse(
                        m.getId().toString(),
                        m.getRole(),
                        m.getContent(),
                        m.getCreatedAt() == null ? null : m.getCreatedAt().toString()))
                .toList();
        return cursorResponse(items, page.nextCursor());
    }

    @DeleteMapping("/conversations/{id}")
    public ResponseEntity<Void> deleteConversation(@PathVariable UUID id, Authentication authentication) {
        User user = (User) authentication.getPrincipal();
        chatService.deleteConversation(id, user.getId());
        assistantAcpPort.evict(id.toString());
        return ResponseEntity.noContent().build();
    }

    // Owner-checked rename. Allowed for any kind (an owner may relabel a gate chat too).
    @PostMapping("/conversations/{id}/rename")
    public ConversationListItem renameConversation(
            @PathVariable UUID id,
            @RequestBody RenameConversationRequest request,
            Authentication authentication) {
        User user = (User) authentication.getPrincipal();
        String title = request == null ? null : request.title();
        var conv = chatService.renameConversation(id, user.getId(), title);
        return new ConversationListItem(
                conv.getId().toString(),
                conv.getTitle(),
                kindCode(conv.getConversationKind()),
                conv.getContextKey(),
                conv.getUpdatedAt() == null ? null : conv.getUpdatedAt().toString());
    }

    // -------------------- chat (non-stream fallback) --------------------

    @PostMapping("/conversations/{id}/chat")
    public ChatResponse chat(
            @PathVariable UUID id,
            @RequestBody ChatContext context,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            Authentication authentication) {
        User user = (User) authentication.getPrincipal();
        chatService.requireAssistantKind(id, user.getId());
        AssistantChatService.validateTurnInput(context);
        String message = context.message();
        String idemKey = normalizeKey(idempotencyKey);

        Optional<String> replayed = chatService.findIdempotentReply(id, idemKey);
        if (replayed.isPresent()) {
            return new ChatResponse(replayed.get(), Instant.now().toString());
        }

        if (!assistantAcpPort.tryAcquireUserTurn(user.getId().toString())) {
            throw new AcpRuntimeException(
                    "ACP_ASSISTANT_BUSY",
                    "A turn is already in progress; please retry shortly.",
                    Map.of("retry_after_seconds", RATE_LIMIT_RETRY_AFTER_SECONDS));
        }

        Optional<String> raced = chatService.persistUserMessage(id, message, idemKey);
        if (raced.isPresent()) {
            assistantAcpPort.releaseUserTurn(user.getId().toString());
            return new ChatResponse(raced.get(), Instant.now().toString());
        }

        long started = System.nanoTime();
        AssistantScreen screen = screenOf(context);
        try {
            Warmth warmth = resolveWarmth(id.toString(), user);
            refreshAdminArtifacts(user, id.toString());
            assistantAcpPort.replaceBenchmarkArtifacts(id.toString(), benchmarkArtifacts.files(context, user));
            String composed = chatService.buildPromptWithHistory(id, user, context, warmth.includeHistory(), warmth.dedup());
            String reply = assistantAcpPort.ask(id.toString(), composed, context.model());
            String persisted = chatService.saveAgentReply(id, reply, idemKey);
            AssistantStreamHandler.logTurnEvent("ok", user.getId(), id, screen,
                    entityCount(context), message.length(), reply == null ? 0 : reply.length(),
                    (System.nanoTime() - started) / 1_000_000L, "end_turn", null);
            return new ChatResponse(persisted, Instant.now().toString());
        } catch (RuntimeException ex) {
            // Flag the error reply so idempotency excludes it — same-key retry re-runs the agent.
            chatService.saveAgentReply(id, AssistantStreamHandler.safeErrorMessage(ex), true, idemKey);
            AssistantStreamHandler.logTurnEvent("error", user.getId(), id, screen,
                    entityCount(context), message.length(), 0,
                    (System.nanoTime() - started) / 1_000_000L, null, AssistantStreamHandler.errorCode(ex));
            if (ex instanceof AcpRuntimeException) {
                throw AssistantStreamHandler.rewrapForClient(ex);
            }
            throw ex;
        } finally {
            assistantAcpPort.releaseUserTurn(user.getId().toString());
        }
    }

    // -------------------- chat models (selector data) --------------------

    // Models of the conversation's agent session — the /model-style list for the chat
    // selector. Empty until the session spawns (it spawns lazily on the first turn).
    @GetMapping("/conversations/{id}/chat/models")
    public ChatModelsResponse chatModels(
            @PathVariable UUID id,
            Authentication authentication) {
        User user = (User) authentication.getPrincipal();
        chatService.requireAssistantKind(id, user.getId());
        AssistantChatModels models = assistantAcpPort.chatModels(id.toString());
        return toChatModelsResponse(models);
    }

    // Shared agent catalog (same source as the settings page): preloads the selector at
    // chat open — before a conversation is selected or its agent session has spawned.
    @GetMapping("/chat/models")
    public ChatModelsResponse chatModelCatalog() {
        return toChatModelsResponse(assistantAcpPort.chatModelCatalog());
    }

    // -------------------- chat (stream) --------------------

    @PostMapping(value = "/conversations/{id}/chat/stream", produces = "application/x-ndjson")
    public ResponseEntity<StreamingResponseBody> chatStream(
            @PathVariable UUID id,
            @RequestBody ChatContext context,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            Authentication authentication) {
        User user = (User) authentication.getPrincipal();

        chatService.requireAssistantKind(id, user.getId());
        try {
            AssistantChatService.validateTurnInput(context);
        } catch (ValidationException ex) {
            return ndjsonBody(out -> streamHandler.writeError(out, "validation_error", ex.getMessage()));
        }
        String message = context.message();
        String idemKey = normalizeKey(idempotencyKey);

        Optional<String> replayed = chatService.findIdempotentReply(id, idemKey);
        if (replayed.isPresent()) {
            return ndjsonBody(out -> streamHandler.emitCachedReply(out, replayed.get()));
        }

        AssistantScreen screen = screenOf(context);
        String sessionKey = id.toString();
        long started = System.nanoTime();
        // Acquire/release deferred into the async body so the per-user turn permit is held in one context (no pinned permit if Spring never dispatches the body).
        return ResponseEntity.ok().contentType(MediaType.APPLICATION_NDJSON).body((StreamingResponseBody) out -> {
            if (!assistantAcpPort.tryAcquireUserTurn(user.getId().toString())) {
                streamHandler.writeError(out, "ACP_ASSISTANT_BUSY", "A turn is already in progress; please retry shortly.");
                return;
            }
            try {
                Optional<String> raced = chatService.persistUserMessage(id, message, idemKey);
                if (raced.isPresent()) {
                    streamHandler.emitCachedReply(out, raced.get());
                    return;
                }
                Warmth warmth = resolveWarmth(sessionKey, user);
                refreshAdminArtifacts(user, sessionKey);
                assistantAcpPort.replaceBenchmarkArtifacts(sessionKey, benchmarkArtifacts.files(context, user));
                String composed = chatService.buildPromptWithHistory(id, user, context, warmth.includeHistory(), warmth.dedup());
                // streamTurn owns its terminal line and never rethrows; only the pre-stream phases above
                // need the catch below to preserve exactly-one-terminal over the committed 200/NDJSON.
                streamHandler.streamTurn(new AssistantStreamHandler.StreamTurnRequest(
                        out,
                        sessionKey,
                        composed,
                        id,
                        message,
                        user.getId(),
                        screen,
                        context.entityIds(),
                        started,
                        idemKey,
                        (key, prompt, listener) -> assistantAcpPort.askStreaming(key, prompt, context.model(), listener),
                        key -> assistantAcpPort.cancel(key)));
            } catch (Exception ex) {
                // 200 + NDJSON is already committed, so GlobalExceptionHandler cannot intercept this; emit
                // exactly one in-band terminal so the client never hangs on EOF with no done/error event.
                String code;
                String msg;
                if (ex instanceof AcpRuntimeException acp) {
                    code = acp.getErrorCode() != null ? acp.getErrorCode() : "acp_error";
                    msg = AssistantStreamHandler.safeErrorMessage(acp);
                } else if (ex instanceof ConflictException) {
                    code = "ACP_TURN_ALREADY_ACTIVE";
                    msg = AssistantStreamHandler.safeMessageForCode(code);
                } else if (ex instanceof NotFoundException) {
                    code = "not_found";
                    msg = "Conversation not found.";
                } else {
                    code = "acp_error";
                    msg = AssistantStreamHandler.safeErrorMessage(ex);
                }
                streamHandler.writeError(out, code, msg);
            } finally {
                assistantAcpPort.releaseUserTurn(user.getId().toString());
            }
        });
    }

    // -------------------- helpers --------------------

    // Warmth is derived from the same acquire() that resolves the session, narrowing the TOCTOU to the acquire→ask window (#6).
    private Warmth resolveWarmth(String sessionKey, User user) {
        TurnContext turnContext = assistantAcpPort.acquire(sessionKey);
        return new Warmth(turnContext.freshlyCreated(), turnContext.dedup());
    }

    // Свежесть лог-артефактов в воркспейсе ассистента (срез лога + закрытый скилл):
    // обновляется перед каждым user-turn, строго под гейтом canViewAppLogs — иначе
    // пользователь без operator-прав получит логи платформы через ассистента.
    // Ошибки глушатся в SessionStore.
    private void refreshAdminArtifacts(User user, String sessionKey) {
        if (authorizationService.canViewAppLogs(user)) {
            assistantAcpPort.refreshAdminArtifacts(sessionKey);
        }
    }

    private static String normalizeKey(String raw) {
        if (raw == null) {
            return null;
        }
        String trimmed = raw.trim();
        if (trimmed.isEmpty()) {
            return null;
        }
        return trimmed.length() > IDEMPOTENCY_KEY_MAX_LENGTH
                ? trimmed.substring(0, IDEMPOTENCY_KEY_MAX_LENGTH)
                : trimmed;
    }

    private static ChatModelsResponse toChatModelsResponse(AssistantChatModels models) {
        return new ChatModelsResponse(
                models.availableModels().stream()
                        .map(m -> new ModelResponse(m.modelId(), m.name(), m.description()))
                        .toList(),
                models.currentModelId());
    }

    private static String bearerToken(String authorization) {
        if (authorization == null || !authorization.startsWith("Bearer ")) {
            return null;
        }
        return authorization.substring("Bearer ".length());
    }

    private static AssistantScreen screenOf(ChatContext context) {
        return context.ui() != null ? context.ui().screen() : null;
    }

    // Stable wire token for the frontend (icon selection); never null — a legacy/missing kind reads as ASSISTANT.
    private static String kindCode(ru.hgd.sdlc.domain.assistant.ConversationKind kind) {
        return kind == ru.hgd.sdlc.domain.assistant.ConversationKind.GATE ? "GATE" : "ASSISTANT";
    }

    private static int entityCount(ChatContext context) {
        return context.entityIds() == null ? 0 : context.entityIds().size();
    }

    // Cursor format: "<isoInstant>|<uuid>"; malformed -> no cursor.
    private static Cursor parseCursor(String cursor) {
        if (cursor == null || cursor.isBlank()) {
            return null;
        }
        int idx = cursor.indexOf('|');
        if (idx <= 0 || idx >= cursor.length() - 1) {
            return null;
        }
        try {
            return new Cursor(Instant.parse(cursor.substring(0, idx)), UUID.fromString(cursor.substring(idx + 1)));
        } catch (RuntimeException ex) {
            return null;
        }
    }

    private static String formatCursor(Cursor cursor) {
        return cursor == null ? null : cursor.at().toString() + "|" + cursor.id();
    }

    private static <T> ResponseEntity<List<T>> cursorResponse(List<T> items, Cursor next) {
        String token = formatCursor(next);
        var builder = ResponseEntity.ok();
        if (token != null) {
            builder.header("X-Next-Cursor", token);
        }
        return builder.body(items);
    }

    private ResponseEntity<StreamingResponseBody> ndjsonBody(StreamingResponseBody body) {
        return ResponseEntity.ok().contentType(MediaType.APPLICATION_NDJSON).body(body);
    }

    private record Warmth(boolean includeHistory, ContextDedup dedup) {}

    // ---- Response records (inline, per project convention) ----

    public record ChatResponse(
            @JsonProperty("reply") String reply,
            @JsonProperty("created_at") String createdAt
    ) {}

    public record CreateConversationRequest(
            @JsonProperty("context_key") String contextKey
    ) {}

    public record CreateConversationResponse(
            @JsonProperty("id") String id,
            @JsonProperty("title") String title,
            @JsonProperty("kind") String kind,
            @JsonProperty("context_key") String contextKey,
            @JsonProperty("created_at") String createdAt,
            @JsonProperty("updated_at") String updatedAt
    ) {}

    public record ConversationListItem(
            @JsonProperty("id") String id,
            @JsonProperty("title") String title,
            @JsonProperty("kind") String kind,
            @JsonProperty("context_key") String contextKey,
            @JsonProperty("updated_at") String updatedAt
    ) {}

    public record RenameConversationRequest(@JsonProperty("title") String title) {}

    public record ChatModelsResponse(
            @JsonProperty("available_models") List<ModelResponse> availableModels,
            @JsonProperty("current_model_id") String currentModelId
    ) {}

    public record ModelResponse(
            @JsonProperty("model_id") String modelId,
            @JsonProperty("name") String name,
            @JsonProperty("description") String description
    ) {}

    public record ChatMessageResponse(
            @JsonProperty("id") String id,
            @JsonProperty("role") String role,
            @JsonProperty("content") String content,
            @JsonProperty("created_at") String createdAt
    ) {}
}
