package ru.hgd.sdlc.adapters.rest.assistant;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PreDestroy;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;
import ru.hgd.sdlc.adapters.plugin.assistant.AssistantAcpAdapter;
import ru.hgd.sdlc.application.execution.acp.AcpTurnListener;
import ru.hgd.sdlc.application.execution.acp.AcpTurnPolicy;
import ru.hgd.sdlc.application.execution.exception.AcpClientGoneException;
import ru.hgd.sdlc.application.execution.exception.AcpRuntimeException;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.io.IOException;
import java.io.OutputStream;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/**
 * In-UI AI-assistant chat endpoint.
 *
 * <p>Phase 2: each authenticated user gets its OWN cached ACP process+session
 * (keyed by user id) so the conversation has multi-turn memory and there is no
 * ~10s cold-spawn per turn. The non-streaming contract is unchanged
 * ({@code {message}} → {@code {reply, created_at}}) and kept as a fallback.
 *
 * <p>Phase 3: adds {@code POST /api/assistant/chat/stream}, an NDJSON stream
 * ({@code application/x-ndjson}) — one JSON object per line, flushed per line:
 * <pre>
 *   {"type":"message","text":"&lt;chunk&gt;"}                  // incremental agent text
 *   {"type":"done","stopReason":"end_turn"}                    // exactly once at the end
 *   {"type":"error","code":"&lt;code&gt;","message":"&lt;msg&gt;"}     // instead of done, on failure
 * </pre>
 * Errors are emitted IN-BAND as an {@code error} line: once any stream byte is
 * flushed a servlet-level JSON error (e.g. from {@code GlobalExceptionHandler})
 * would corrupt the stream, so {@link AcpRuntimeException} is caught here and
 * serialized as a line rather than rethrown.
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

    @PreDestroy
    void shutdownHeartbeat() {
        heartbeatExecutor.shutdownNow();
    }

    @PostMapping("/chat")
    public ChatResponse chat(@RequestBody ChatRequest request, Authentication authentication) {
        if (request == null || request.message() == null || request.message().isBlank()) {
            throw new ValidationException("message is required");
        }
        User user = (User) authentication.getPrincipal();
        String sessionKey = user.getId().toString();
        String reply = assistantAcpAdapter.ask(sessionKey, "claude", request.message());
        return new ChatResponse(reply, java.time.Instant.now().toString());
    }

    /**
     * Streaming chat: same cached per-user ACP session as {@link #chat}, but
     * the agent's reply is streamed incrementally as NDJSON {@code message}
     * lines (one per {@code agent_message_chunk}), terminated by a single
     * {@code done} line (or an {@code error} line on failure).
     */
    @PostMapping(value = "/chat/stream", produces = "application/x-ndjson")
    public ResponseEntity<StreamingResponseBody> chatStream(@RequestBody ChatRequest request, Authentication authentication) {
        User user = (User) authentication.getPrincipal();
        String sessionKey = user.getId().toString();
        String message = request == null || request.message() == null ? null : request.message();

        // Blank message: no bytes flushed yet, but to keep the client parser
        // uniform (always NDJSON), emit a single in-band error line and return.
        if (message == null || message.isBlank()) {
            return ResponseEntity.ok()
                    .contentType(MediaType.APPLICATION_NDJSON)
                    .body((StreamingResponseBody) out ->
                            writeNdjsonLine(out, errorEvent("validation_error", "message is required")));
        }

        return ResponseEntity.ok().contentType(MediaType.APPLICATION_NDJSON).body((StreamingResponseBody) out -> {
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
                    try {
                        writeNdjsonLine(out, messageEvent(chunk));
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
                    assistantAcpAdapter.cancel(sessionKey);
                    ScheduledFuture<?> self = heartbeatRef.get();
                    if (self != null) {
                        self.cancel(false);
                    }
                }
            }, HEARTBEAT_INTERVAL_MILLIS, HEARTBEAT_INTERVAL_MILLIS, TimeUnit.MILLISECONDS);
            heartbeatRef.set(heartbeat);

            try {
                String stopReason = assistantAcpAdapter.askStreaming(sessionKey, "claude", message, listener);
                writeNdjsonLine(out, doneEvent(stopReason));
            } catch (Exception ex) {
                log.warn("assistant stream turn failed: {}", ex.toString());
                // DO NOT rethrow — GlobalExceptionHandler would emit JSON over the stream.
                try {
                    writeNdjsonLine(out, errorEvent(errorCode(ex), errorMessage(ex)));
                } catch (IOException ioEx) {
                    log.debug("assistant stream: failed to write error line (client gone?)", ioEx);
                }
            } finally {
                heartbeat.cancel(false);
            }
        });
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

    // ---- Request / Response records (inline, per project convention) ----

    public record ChatRequest(
            @JsonProperty("message") String message
    ) {}

    public record ChatResponse(
            @JsonProperty("reply") String reply,
            @JsonProperty("created_at") String createdAt
    ) {}
}
