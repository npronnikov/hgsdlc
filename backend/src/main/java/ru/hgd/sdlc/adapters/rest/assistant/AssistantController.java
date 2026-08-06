package ru.hgd.sdlc.adapters.rest.assistant;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PreDestroy;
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
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;
import ru.hgd.sdlc.adapters.plugin.assistant.AssistantAcpAdapter;
import ru.hgd.sdlc.application.assistant.model.ChatContext;
import ru.hgd.sdlc.application.assistant.service.AssistantChatService;
import ru.hgd.sdlc.application.assistant.service.ContextDedup;
import ru.hgd.sdlc.application.execution.acp.AcpTurnListener;
import ru.hgd.sdlc.application.execution.acp.AcpTurnPolicy;
import ru.hgd.sdlc.application.execution.exception.AcpClientGoneException;
import ru.hgd.sdlc.application.execution.exception.AcpRuntimeException;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.shared.util.TextUtil;

import java.io.IOException;
import java.io.OutputStream;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * In-UI AI-assistant chat endpoints.
 *
 * <p>Phase 4: conversations are persisted (multi-thread, per-conversation ACP
 * session). The ACP session key is now the {@code conversationId} (not the user
 * id) so each conversation keeps its own multi-turn ACP process, bounded by the
 * store's LRU. All reads/writes are owner-checked via {@link AssistantChatService}.
 *
 * <p>Streaming contract is unchanged NDJSON
 * ({@code application/x-ndjson}) — one JSON object per line, flushed per line:
 * <pre>
 *   {"type":"message","text":"&lt;chunk&gt;"}                  // incremental agent text
 *   {"type":"ping"}                                            // heartbeat / dead-socket probe
 *   {"type":"done","stopReason":"end_turn"}                    // exactly once at the end
 *   {"type":"error","code":"&lt;code&gt;","message":"&lt;msg&gt;"}     // instead of done, on failure
 * </pre>
 * Errors are emitted IN-BAND as an {@code error} line: once any stream byte is
 * flushed a servlet-level JSON error (e.g. from {@code GlobalExceptionHandler})
 * would corrupt the stream, so {@link AcpRuntimeException} is caught here and
 * serialized as a line rather than rethrown.
 *
 * <p>Exactly-once persist: a one-shot {@link AtomicBoolean} guarantees the user
 * message + agent message are written exactly once across the success / error /
 * client-disconnect races (the heartbeat thread can {@code cancel()} the turn
 * concurrently with the listener detecting a dead socket).
 *
 * <p>Non-stream errors: {@link ValidationException} → 400,
 * {@link AcpRuntimeException} → 503 (mapped in {@code GlobalExceptionHandler}).
 */
@Slf4j
@RestController
@RequestMapping("/api/assistant")
@RequiredArgsConstructor
public class AssistantController {

    private final AssistantAcpAdapter assistantAcpAdapter;
    private final AssistantChatService chatService;
    private final ObjectMapper objectMapper;

    /**
     * Shared daemon scheduler for stream heartbeats. Two threads is plenty for
     * the assistant's bounded session cache ({@code MAX_SESSIONS = 8}); each
     * active turn schedules at most one periodic ping. Daemon threads so they
     * never block JVM shutdown.
     */
    private final ScheduledExecutorService heartbeatExecutor = Executors.newScheduledThreadPool(
            2,
            runnable -> {
                Thread t = new Thread(runnable, "assistant-heartbeat");
                t.setDaemon(true);
                return t;
            }
    );

    /** Heartbeat interval: bounds worst-case disconnect detection to ~1s. */
    private static final long HEARTBEAT_INTERVAL_MILLIS = 750L;
    private static final String CODING_AGENT = "claude";

    @PreDestroy
    void shutdownHeartbeat() {
        heartbeatExecutor.shutdownNow();
    }

    // -------------------- conversation CRUD --------------------

    @GetMapping("/conversations")
    public List<ConversationListItem> listConversations(Authentication authentication) {
        User user = (User) authentication.getPrincipal();
        return chatService.listConversations(user.getId()).stream()
                .map(c -> new ConversationListItem(
                        c.id().toString(),
                        c.title(),
                        c.updatedAt() == null ? null : c.updatedAt().toString()))
                .toList();
    }

    @PostMapping("/conversations")
    public CreateConversationResponse createConversation(Authentication authentication) {
        User user = (User) authentication.getPrincipal();
        UUID id = chatService.createConversation(user.getId());
        return new CreateConversationResponse(id.toString());
    }

    @GetMapping("/conversations/{id}/messages")
    public List<ChatMessageResponse> messages(@PathVariable UUID id, Authentication authentication) {
        User user = (User) authentication.getPrincipal();
        return chatService.getMessages(id, user.getId()).stream()
                .map(m -> new ChatMessageResponse(
                        m.getRole(),
                        m.getContent(),
                        m.getCreatedAt() == null ? null : m.getCreatedAt().toString()))
                .toList();
    }

    @DeleteMapping("/conversations/{id}")
    public ResponseEntity<Void> deleteConversation(@PathVariable UUID id, Authentication authentication) {
        User user = (User) authentication.getPrincipal();
        chatService.deleteConversation(id, user.getId());
        // Close + drop the cached ACP process for this conversation.
        assistantAcpAdapter.evict(id.toString());
        return ResponseEntity.noContent().build();
    }

    // -------------------- chat (non-stream fallback) --------------------

    @PostMapping("/conversations/{id}/chat")
    public ChatResponse chat(@PathVariable UUID id, @RequestBody ChatContext context, Authentication authentication) {
        if (context == null || context.message() == null || context.message().isBlank()) {
            throw new ValidationException("message is required");
        }
        User user = (User) authentication.getPrincipal();
        String message = context.message();
        String sessionKey = id.toString();
        // Re-feed persisted history ONLY when the ACP session is cold — a warm
        // session already holds the full thread in its server-side sessionId.
        boolean cold = !assistantAcpAdapter.hasAliveSession(sessionKey);
        boolean includeHistory = cold;
        // Cold (fresh/missing/evicted) session -> reset the per-session dedup
        // set so every page_data block re-injects. Warm -> reuse the live set
        // so unchanged blocks are skipped.
        if (cold) {
            assistantAcpAdapter.resetDedup(sessionKey);
        }
        ContextDedup dedup = assistantAcpAdapter.dedupFor(sessionKey);
        // Owner-check + compose prompt (throws NotFoundException -> 404 if not owned).
        String composed = chatService.buildPromptWithHistory(id, user, context, includeHistory, dedup);
        String reply;
        try {
            reply = assistantAcpAdapter.ask(sessionKey, CODING_AGENT, composed);
        } catch (RuntimeException ex) {
            // Persist the user's question + error note so the turn isn't lost, then rethrow
            // (GlobalExceptionHandler maps AcpRuntimeException -> 503).
            persistTurn(id, message, null, errorMessage(ex));
            throw ex;
        }
        persistTurn(id, message, reply, null);
        return new ChatResponse(reply == null ? "" : reply, Instant.now().toString());
    }

    // -------------------- chat (stream) --------------------

    /**
     * Streaming chat: same cached per-conversation ACP session as {@link #chat},
     * but the agent's reply is streamed incrementally as NDJSON {@code message}
     * lines (one per {@code agent_message_chunk}), terminated by a single
     * {@code done} line (or an {@code error} line on failure).
     */
    @PostMapping(value = "/conversations/{id}/chat/stream", produces = "application/x-ndjson")
    public ResponseEntity<StreamingResponseBody> chatStream(
            @PathVariable UUID id,
            @RequestBody ChatContext context,
            Authentication authentication) {
        User user = (User) authentication.getPrincipal();
        String message = context == null || context.message() == null ? null : context.message();

        // Blank message: no bytes flushed yet, but to keep the client parser
        // uniform (always NDJSON), emit a single in-band error line and return.
        if (message == null || message.isBlank()) {
            return ResponseEntity.ok()
                    .contentType(MediaType.APPLICATION_NDJSON)
                    .body((StreamingResponseBody) out ->
                            writeNdjsonLine(out, errorEvent("validation_error", "message is required")));
        }

        // Owner-check + compose prompt BEFORE any stream byte is flushed: a
        // missing/not-owned conversation throws NotFoundException (-> 404 JSON
        // via GlobalExceptionHandler), and a per-entity RBAC denial inside the
        // builder throws ForbiddenException (-> 403) — both on a clean response
        // before any NDJSON byte is written. History is re-fed ONLY when the
        // ACP session is cold; a warm session already holds the full thread.
        String sessionKey = id.toString();
        boolean cold = !assistantAcpAdapter.hasAliveSession(sessionKey);
        boolean includeHistory = cold;
        // Cold session -> reset dedup so every block re-injects; warm -> reuse.
        if (cold) {
            assistantAcpAdapter.resetDedup(sessionKey);
        }
        ContextDedup dedup = assistantAcpAdapter.dedupFor(sessionKey);
        String composed = chatService.buildPromptWithHistory(id, user, context, includeHistory, dedup);

        return ResponseEntity.ok().contentType(MediaType.APPLICATION_NDJSON).body((StreamingResponseBody) out -> {
            // Collected agent text so we can persist the full/partial reply.
            StringBuilder collected = new StringBuilder();
            // One-shot guard: user+agent are written exactly once across the
            // success / caught-exception / client-disconnect races (the separate
            // heartbeat thread can cancel() the turn concurrently).
            AtomicBoolean persisted = new AtomicBoolean(false);
            // Set by the heartbeat when its write fails (dead socket) so the
            // catch block treats the resulting abort as a client disconnect.
            AtomicBoolean clientGone = new AtomicBoolean(false);

            // onMessage fires on the ACP notification thread while prompt()
            // blocks below; all writes are synchronized on `out` so chunks, pings
            // and the terminal done/error line never interleave.
            AcpTurnListener listener = new AcpTurnListener() {
                @Override
                public AcpTurnPolicy turnPolicy() {
                    return AcpTurnPolicy.ASK_AGENT;
                }

                @Override
                public void onMessage(String chunk) {
                    String safe = chunk == null ? "" : chunk;
                    collected.append(safe);
                    try {
                        writeNdjsonLine(out, messageEvent(safe));
                    } catch (IOException ex) {
                        // client gone / disconnect — surface so the cancel bridge
                        // fires. The marker lets AcpJsonRpcClient log this at DEBUG
                        // (one per late chunk during teardown) instead of WARN.
                        throw new AcpClientGoneException(ex);
                    }
                }
            };

            // Heartbeat: probe the socket every HEARTBEAT_INTERVAL_MILLIS so a
            // client disconnect is detected within ~1s EVEN mid-generation-pause
            // (when no chunk is being written and the dead socket would otherwise
            // go unnoticed until the next chunk). The ping rides the SAME
            // synchronized writeNdjsonLine path as chunks, so a failed write both
            // detects the dead socket and serializes cleanly with in-flight chunks.
            AtomicReference<ScheduledFuture<?>> heartbeatRef = new AtomicReference<>();
            ScheduledFuture<?> heartbeat = heartbeatExecutor.scheduleAtFixedRate(() -> {
                try {
                    writeNdjsonLine(out, pingEvent());
                } catch (IOException ex) {
                    // Socket dead -> abort the ACP turn. This completes the pending
                    // session/prompt future exceptionally; prompt()'s catch then
                    // sends session/cancel and its finally clears activeTurn, so
                    // askStreaming below unblocks and the slot frees. Self-cancel
                    // so we don't keep probing during the teardown window.
                    log.debug("assistant stream heartbeat: write failed (client gone), aborting turn");
                    clientGone.set(true);
                    assistantAcpAdapter.cancel(sessionKey);
                    ScheduledFuture<?> self = heartbeatRef.get();
                    if (self != null) {
                        self.cancel(false);
                    }
                }
            }, HEARTBEAT_INTERVAL_MILLIS, HEARTBEAT_INTERVAL_MILLIS, TimeUnit.MILLISECONDS);
            heartbeatRef.set(heartbeat);

            try {
                String stopReason = assistantAcpAdapter.askStreaming(sessionKey, CODING_AGENT, composed, listener);
                // success: persist user + full agent text exactly once
                if (persisted.compareAndSet(false, true)) {
                    persistTurnQuiet(id, message, collected.toString(), null);
                }
                writeNdjsonLine(out, doneEvent(stopReason));
            } catch (Exception ex) {
                log.warn("assistant stream turn failed: {}", ex.toString());
                boolean gone = clientGone.get() || isClientGone(ex);
                // caught exception / client-disconnect: persist user + (partial | error note) exactly once
                if (persisted.compareAndSet(false, true)) {
                    if (gone) {
                        persistTurnQuiet(id, message, collected.toString(), null);
                    } else {
                        persistTurnQuiet(id, message, collected.toString(), errorMessage(ex));
                    }
                }
                // DO NOT rethrow — GlobalExceptionHandler would emit JSON over the stream.
                if (!gone) {
                    try {
                        writeNdjsonLine(out, errorEvent(errorCode(ex), errorMessage(ex)));
                    } catch (IOException ioEx) {
                        log.debug("assistant stream: failed to write error line (client gone?)", ioEx);
                    }
                }
            } finally {
                heartbeat.cancel(false);
            }
        });
    }

    // ---- persist helpers ----

    /** Non-stream path: persist user + agent; on error use {@code errorNote} as the agent content. */
    private void persistTurn(UUID conversationId, String message, String agentReply, String errorNote) {
        chatService.saveMessage(conversationId, "user", message);
        if (errorNote != null) {
            chatService.saveMessage(conversationId, "agent", errorNote);
        } else {
            String reply = TextUtil.trimToNull(agentReply);
            chatService.saveMessage(conversationId, "agent", reply == null ? "" : reply);
        }
    }

    /**
     * Stream-path persist (best-effort, swallow): user message + agent message
     * built clone-of-persistAskError style — if {@code errorNote} is non-null
     * the agent row is {@code partial + "\n\n" + errorNote} (or just the note
     * when nothing was collected); otherwise the agent row is the trimmed reply
     * (or empty).
     */
    private void persistTurnQuiet(UUID conversationId, String message, String collectedReply, String errorNote) {
        try {
            chatService.saveMessage(conversationId, "user", message);
            String partial = TextUtil.trimToNull(collectedReply);
            String agentContent;
            if (errorNote != null) {
                agentContent = partial == null ? errorNote : partial + "\n\n" + errorNote;
            } else {
                agentContent = partial == null ? "" : partial;
            }
            chatService.saveMessage(conversationId, "agent", agentContent);
        } catch (RuntimeException persistEx) {
            log.warn("assistant stream: failed to persist turn", persistEx);
        }
    }

    private static boolean isClientGone(Throwable ex) {
        Throwable current = ex;
        while (current != null) {
            if (current instanceof AcpClientGoneException) {
                return true;
            }
            current = current.getCause();
        }
        return false;
    }

    // ---- NDJSON helpers ----

    private void writeNdjsonLine(OutputStream out, Object event) throws IOException {
        synchronized (out) {
            out.write(objectMapper.writeValueAsBytes(event));
            out.write('\n');
            out.flush();
        }
    }

    private static Map<String, Object> messageEvent(String chunk) {
        Map<String, Object> event = new LinkedHashMap<>();
        event.put("type", "message");
        event.put("text", chunk == null ? "" : chunk);
        return event;
    }

    private static Map<String, Object> doneEvent(String stopReason) {
        Map<String, Object> event = new LinkedHashMap<>();
        event.put("type", "done");
        event.put("stopReason", stopReason == null ? "end_turn" : stopReason);
        return event;
    }

    private static Map<String, Object> errorEvent(String code, String message) {
        Map<String, Object> event = new LinkedHashMap<>();
        event.put("type", "error");
        event.put("code", code);
        event.put("message", message == null ? "" : message);
        return event;
    }

    /**
     * Heartbeat probe line. Unknown to the frontend parser (which acts only on
     * {@code message}/{@code error} and ignores every other event type), so it
     * doubles as a keep-alive and a dead-socket detector without client changes.
     */
    private static Map<String, Object> pingEvent() {
        Map<String, Object> event = new LinkedHashMap<>();
        event.put("type", "ping");
        return event;
    }

    private static String errorCode(Throwable ex) {
        return ex instanceof AcpRuntimeException acp && acp.getErrorCode() != null
                ? acp.getErrorCode()
                : "acp_error";
    }

    private static String errorMessage(Throwable ex) {
        Throwable cause = ex;
        while (cause.getCause() != null && cause.getCause() != cause) {
            cause = cause.getCause();
        }
        String msg = cause.getMessage() == null ? ex.getMessage() : cause.getMessage();
        return msg == null ? ex.getClass().getSimpleName() : msg;
    }

    // ---- Response records (inline, per project convention) ----

    public record ChatResponse(
            @JsonProperty("reply") String reply,
            @JsonProperty("created_at") String createdAt
    ) {}

    public record CreateConversationResponse(
            @JsonProperty("id") String id
    ) {}

    public record ConversationListItem(
            @JsonProperty("id") String id,
            @JsonProperty("title") String title,
            @JsonProperty("updated_at") String updatedAt
    ) {}

    public record ChatMessageResponse(
            @JsonProperty("role") String role,
            @JsonProperty("content") String content,
            @JsonProperty("created_at") String createdAt
    ) {}
}