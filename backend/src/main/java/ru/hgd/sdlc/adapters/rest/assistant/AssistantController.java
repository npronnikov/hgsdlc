package ru.hgd.sdlc.adapters.rest.assistant;

import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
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
import ru.hgd.sdlc.adapters.internal.worker.WorkerAssistantConversationClient;
import ru.hgd.sdlc.application.assistant.model.AssistantChatModels;
import ru.hgd.sdlc.application.assistant.model.ChatContext;
import ru.hgd.sdlc.application.assistant.port.out.AssistantAcpPort;
import ru.hgd.sdlc.application.assistant.service.AssistantChatService;
import ru.hgd.sdlc.application.assistant.service.AssistantConversationOwnership;
import ru.hgd.sdlc.application.assistant.service.AssistantTurnExecution;
import ru.hgd.sdlc.application.assistant.service.AssistantChatService.Cursor;
import ru.hgd.sdlc.application.assistant.service.AssistantStreamHandler;
import ru.hgd.sdlc.application.auth.exception.AuthException;
import ru.hgd.sdlc.application.execution.exception.RunWorkerUnavailableException;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

@Slf4j
@RestController
@RequestMapping("/api/assistant")
@RequiredArgsConstructor
public class AssistantController {
    private final AssistantAcpPort assistantAcpPort;
    private final AssistantChatService chatService;
    private final AssistantStreamHandler streamHandler;
    private final AssistantTurnExecution turns;
    @Autowired(required = false)
    private AssistantConversationOwnership ownership;
    @Autowired(required = false)
    private WorkerAssistantConversationClient workerClient;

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
        if (ownership == null) {
            assistantAcpPort.evict(id.toString());
        } else {
            ownership.ownerForEviction(id, user).ifPresent(owner -> {
                try {
                    if (workerClient != null) {
                        workerClient.evict(owner, id);
                    } else if (ownership.canEvictDeleted(id, user, owner.identity())) {
                        assistantAcpPort.evict(id.toString());
                    }
                } catch (RunWorkerUnavailableException | AuthException | AccessDeniedException failure) {
                    log.debug("Assistant session eviction deferred after deleting conversation {}", id);
                }
            });
        }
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
        AssistantTurnExecution.Reply result;
        if (ownership == null) {
            result = turns.chat(id, context, idempotencyKey, user);
        } else {
            AssistantChatService.validateTurnInput(context);
            var owner = ownership.bind(id, user, context);
            if (workerClient != null) {
                result = workerClient.chat(owner, id, context, idempotencyKey);
            } else {
                ownership.requireLocal(id, user, owner.identity(), context);
                result = turns.chat(id, context, idempotencyKey, user);
            }
        }
        return new ChatResponse(result.reply(), result.createdAt());
    }

    // -------------------- chat models (selector data) --------------------

    // Models of the conversation's agent session — the /model-style list for the chat
    // selector. Empty until the session spawns (it spawns lazily on the first turn).
    @GetMapping("/conversations/{id}/chat/models")
    public ChatModelsResponse chatModels(
            @PathVariable UUID id,
            Authentication authentication) {
        User user = (User) authentication.getPrincipal();
        if (ownership == null) {
            chatService.requireAssistantKind(id, user.getId());
            return toChatModelsResponse(assistantAcpPort.chatModels(id.toString()));
        }
        var owner = ownership.ownerForModels(id, user);
        if (owner.isEmpty()) {
            return toChatModelsResponse(AssistantChatModels.empty());
        }
        if (workerClient != null) {
            return toChatModelsResponse(workerClient.models(owner.get(), id));
        }
        ownership.requireLocal(id, user, owner.get().identity(), null);
        return toChatModelsResponse(assistantAcpPort.chatModels(id.toString()));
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

        if (ownership != null) {
            try {
                AssistantChatService.validateTurnInput(context);
            } catch (ValidationException ex) {
                return ndjsonBody(out -> streamHandler.writeError(out, "validation_error", ex.getMessage()));
            }
            var owner = ownership.bind(id, user, context);
            if (workerClient != null) {
                return ndjsonBody(workerClient.stream(owner, id, context, idempotencyKey));
            }
            ownership.requireLocal(id, user, owner.identity(), context);
            var stream = turns.stream(id, context, idempotencyKey, user);
            return ndjsonBody(out -> {
                ownership.requireLocal(id, user, owner.identity(), context);
                stream.write(out);
            });
        }
        var stream = turns.stream(id, context, idempotencyKey, user);
        return ndjsonBody(stream::write);
    }

    // -------------------- helpers --------------------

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

    // Stable wire token for the frontend (icon selection); never null — a legacy/missing kind reads as ASSISTANT.
    private static String kindCode(ru.hgd.sdlc.domain.assistant.ConversationKind kind) {
        return kind == ru.hgd.sdlc.domain.assistant.ConversationKind.GATE ? "GATE" : "ASSISTANT";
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
