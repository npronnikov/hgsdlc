package ru.hgd.sdlc.application.assistant.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PreDestroy;
import lombok.AllArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.assistant.model.AssistantScreen;
import ru.hgd.sdlc.application.execution.acp.AcpTurnListener;
import ru.hgd.sdlc.application.execution.acp.AcpTurnPolicy;
import ru.hgd.sdlc.application.execution.exception.AcpClientGoneException;
import ru.hgd.sdlc.application.execution.exception.AcpRuntimeException;
import ru.hgd.sdlc.domain.shared.util.TextUtil;

import java.io.IOException;
import java.io.OutputStream;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

// Orchestrates the streaming turn; takes the ACP call as a TurnRunner lambda so this handler has no ACP-adapter dependency.
@Slf4j
@Component
public class AssistantStreamHandler {

    /** Heartbeat interval: bounds worst-case disconnect detection to ~1s. */
    static final long HEARTBEAT_INTERVAL_MILLIS = 750L;

    /** Heartbeat pool sized so a couple of slow clients cannot globally starve disconnect detection. max(processors*2, 8). */
    static final int HEARTBEAT_POOL_SIZE = Math.max(Runtime.getRuntime().availableProcessors() * 2, 8);

    /** Marker appended to a partial reply persisted after the client vanished. */
    public static final String INTERRUPTED_NOTE = "_[ответ прерван отключением клиента]_";

    // Client-facing message derived ONLY from this map (never the raw exception — may carry secrets).
    // Keep an entry for EVERY thrown AcpRuntimeException code; AssistantStreamHandlerTest pins the union
    // against the source so a new code cannot silently fall through to the generic "Assistant error.".
    private static final Map<String, String> ERROR_MESSAGES = Map.ofEntries(
            Map.entry("ACP_ASSISTANT_FAILED", "Assistant failed to respond. Please try again."),
            Map.entry("ACP_ASSISTANT_BUSY", "Assistant is busy. Please retry shortly."),
            Map.entry("ACP_TURN_ALREADY_ACTIVE", "A response is already being generated for this conversation."),
            Map.entry("ACP_SESSION_MISSING", "Assistant session expired. Please retry."),
            Map.entry("ACP_ASK_SESSION_MISSING", "Assistant session is not available. Please retry."),
            Map.entry("ACP_TIMEOUT", "Assistant call timed out. Please retry."),
            Map.entry("ACP_CALL_FAILED", "Assistant call failed. Please retry."),
            Map.entry("ACP_CLIENT_GONE", "Assistant connection was lost."),
            Map.entry("ACP_CALLBACK_WITHOUT_TURN", "Assistant call failed. Please retry."),
            Map.entry("ACP_FILE_READ_FAILED", "Assistant call failed. Please retry."),
            Map.entry("ACP_FILE_WRITE_FAILED", "Assistant call failed. Please retry."),
            Map.entry("ACP_IO_FAILED", "Assistant call failed. Please retry."),
            Map.entry("ACP_PATH_DENIED", "Assistant call failed. Please retry."),
            Map.entry("ACP_PROCESS_START_FAILED", "Assistant failed to start. Please retry."),
            Map.entry("ACP_PROMPT_READ_FAILED", "Assistant call failed. Please retry."),
            Map.entry("ACP_WRITE_DENIED", "Assistant call failed. Please retry."),
            Map.entry("ACP_PROCESS_TERMINATED", "Assistant process ended unexpectedly. Please retry."),
            Map.entry("ACP_REQUEST_FAILED", "Assistant call failed. Please retry."),
            Map.entry("RUN_MODEL_UNAVAILABLE", "Selected coding agent model is no longer available."),
            Map.entry("ACP_PROCESS_LIMIT_REACHED", "Server is at capacity. Please retry shortly."),
            Map.entry("ACP_CAPACITY_UNAVAILABLE", "Server is at capacity. Please retry shortly.")
    );

    private final ObjectMapper objectMapper;
    private final AssistantChatService chatService;
    private final ScheduledExecutorService heartbeatExecutor;

    public AssistantStreamHandler(ObjectMapper objectMapper, AssistantChatService chatService) {
        this.objectMapper = objectMapper;
        this.chatService = chatService;
        this.heartbeatExecutor = Executors.newScheduledThreadPool(HEARTBEAT_POOL_SIZE, runnable -> {
            Thread t = new Thread(runnable, "assistant-heartbeat");
            t.setDaemon(true);
            return t;
        });
    }

    @PreDestroy
    void shutdown() {
        heartbeatExecutor.shutdownNow();
    }

    /** Seam supplied by the controller (adapter layer) to run the ACP turn. */
    @FunctionalInterface
    public interface TurnRunner {
        String run(String sessionKey, String composedPrompt, AcpTurnListener listener);
    }

    /** Seam supplied by the controller to cancel an in-flight turn (dead socket). */
    @FunctionalInterface
    public interface CancelRunner {
        void cancel(String sessionKey);
    }

    /** Everything {@link #streamTurn} needs to drive one turn. */
    @AllArgsConstructor
    public static class StreamTurnRequest {
        private final OutputStream out;
        private final String sessionKey;
        private final String composedPrompt;
        private final UUID conversationId;
        private final String userMessage;
        private final UUID userId;
        private final AssistantScreen screen;
        private final List<?> entityIds;
        private final long startedNanos;
        private final String idempotencyKey;
        private final TurnRunner turnRunner;
        private final CancelRunner cancelRunner;
    }

    /** Drive one streaming turn end-to-end. */
    public void streamTurn(StreamTurnRequest req) {
        OutputStream out = req.out;
        // StringBuffer + synchronized(out): append and snapshot share one monitor.
        StringBuffer collected = new StringBuffer();
        AtomicBoolean persisted = new AtomicBoolean(false);
        AtomicBoolean clientGone = new AtomicBoolean(false);
        // Set before the terminal line and checked inside the out monitor so no ping can be written after done/error.
        AtomicBoolean terminated = new AtomicBoolean(false);

        AcpTurnListener listener = new AcpTurnListener() {
            @Override
            public AcpTurnPolicy turnPolicy() {
                return AcpTurnPolicy.ASK_AGENT;
            }

            @Override
            public void onMessage(String chunk) {
                String safe = chunk == null ? "" : chunk;
                synchronized (out) {
                    collected.append(safe);
                }
                try {
                    writeNdjsonLine(out, messageEvent(safe));
                } catch (IOException ex) {
                    // client gone — surface so the cancel bridge fires.
                    throw new AcpClientGoneException(ex);
                }
            }
        };

        AtomicReference<ScheduledFuture<?>> heartbeatRef = new AtomicReference<>();
        ScheduledFuture<?> heartbeat = heartbeatExecutor.scheduleAtFixedRate(() -> {
            if (terminated.get()) {
                return;
            }
            try {
                // Re-check terminated INSIDE the out monitor so the terminal line always wins.
                synchronized (out) {
                    if (terminated.get()) {
                        return;
                    }
                    out.write(objectMapper.writeValueAsBytes(pingEvent()));
                    out.write('\n');
                    out.flush();
                }
            } catch (IOException ex) {
                log.debug("assistant stream heartbeat: write failed (client gone), aborting turn");
                clientGone.set(true);
                req.cancelRunner.cancel(req.sessionKey);
                ScheduledFuture<?> self = heartbeatRef.get();
                if (self != null) {
                    self.cancel(false);
                }
            }
        }, HEARTBEAT_INTERVAL_MILLIS, HEARTBEAT_INTERVAL_MILLIS, TimeUnit.MILLISECONDS);
        heartbeatRef.set(heartbeat);

        try {
            String stopReason = req.turnRunner.run(req.sessionKey, req.composedPrompt, listener);
            String reply = snapshot(out, collected);
            boolean persistOk = persistOnce(persisted,
                    () -> chatService.saveAgentReply(req.conversationId, trimOrEmpty(reply), false, req.idempotencyKey));
            logTurnEvent("ok", req.userId, req.conversationId, req.screen,
                    req.entityIds == null ? 0 : req.entityIds.size(),
                    req.userMessage == null ? 0 : req.userMessage.length(),
                    reply == null ? 0 : reply.length(),
                    (System.nanoTime() - req.startedNanos) / 1_000_000L, stopReason, null);
            // persist_failed emitted BEFORE done so a client stopping at done still sees the not-saved signal.
            terminated.set(true);
            if (!persistOk) {
                writeQuiet(out, persistFailedEvent());
            }
            writeNdjsonLine(out, doneEvent(stopReason));
        } catch (Exception ex) {
            log.warn("assistant stream turn failed: {}", ex.toString());
            boolean gone = clientGone.get() || isClientGone(ex);
            String reply = snapshot(out, collected);
            // gone -> partial reply tagged interrupted (real text, cacheable); else a safe error note (error-flagged, not cached).
            boolean errorFlag = !gone;
            String note = gone ? INTERRUPTED_NOTE : safeErrorMessage(ex);
            String agentContent = joinPartial(reply, note);
            boolean persistOk = persistOnce(persisted,
                    () -> chatService.saveAgentReply(req.conversationId, agentContent, errorFlag, req.idempotencyKey));
            logRootCause(ex);
            logTurnEvent(gone ? "aborted" : "error", req.userId, req.conversationId, req.screen,
                    req.entityIds == null ? 0 : req.entityIds.size(),
                    req.userMessage == null ? 0 : req.userMessage.length(),
                    reply == null ? 0 : reply.length(),
                    (System.nanoTime() - req.startedNanos) / 1_000_000L, null, errorCode(ex));
            // DO NOT rethrow — a JSON error over the stream would corrupt it.
            terminated.set(true);
            if (!gone) {
                if (!persistOk) {
                    writeQuiet(out, persistFailedEvent());
                }
                writeQuiet(out, errorEvent(errorCode(ex), safeErrorMessage(ex)));
            }
        } finally {
            terminated.set(true);
            heartbeat.cancel(false);
        }
    }

    /** Pre-stream validation: emit a single in-band error line. */
    public void writeError(OutputStream out, String code, String message) throws IOException {
        writeNdjsonLine(out, errorEvent(code, message));
    }

    /** Idempotent replay over the stream: replay the cached reply then terminate. */
    public void emitCachedReply(OutputStream out, String reply) throws IOException {
        writeNdjsonLine(out, messageEvent(reply == null ? "" : reply));
        writeNdjsonLine(out, doneEvent("end_turn"));
    }

    // ---- error mapping (#5: no raw leak) ----

    public static String errorCode(Throwable ex) {
        return ex instanceof AcpRuntimeException acp && acp.getErrorCode() != null
                ? acp.getErrorCode()
                : "acp_error";
    }

    /** Human-readable message derived ONLY from the whitelisted code. */
    public static String safeErrorMessage(Throwable ex) {
        return ERROR_MESSAGES.getOrDefault(errorCode(ex), "Assistant error.");
    }

    /** Safe message for a known code; the single source for client-facing text (never the raw cause). */
    public static String safeMessageForCode(String code) {
        return ERROR_MESSAGES.getOrDefault(code, "Assistant error.");
    }

    /** Every code that has a whitelisted client message. */
    public static Set<String> safeErrorCodes() {
        return ERROR_MESSAGES.keySet();
    }

    /**
     * Rewrap an arbitrary RuntimeException as a sanitized AcpRuntimeException for client responses.
     * The code/message come from the whitelist (never the raw cause, which may carry the launch
     * command / temp workspace path / OS text); the cause chain is preserved for server-side logs
     * but is never echoed to clients (GlobalExceptionHandler reads only getMessage()/getDetails()).
     */
    public static AcpRuntimeException rewrapForClient(RuntimeException ex) {
        Map<String, Object> details = ex instanceof AcpRuntimeException acp ? acp.getDetails() : Map.of();
        AcpRuntimeException safe = new AcpRuntimeException(errorCode(ex), safeErrorMessage(ex), details);
        safe.initCause(ex);
        return safe;
    }

    // ---- metric (#17: assistant_turn_event) ----

    // Structured product metric per assistant turn (run-scoped audit table doesn't fit conversation turns).
    public static void logTurnEvent(
            String outcome, UUID userId, UUID conversationId, Object screen,
            int entityCount, int messageLength, int replyLength, long latencyMs,
            String stopReason, String errorCode) {
        log.info(
                "assistant_turn_event outcome={} user={} conv={} screen={} entities={} msgLen={} replyLen={} latencyMs={} stop={} err={}",
                outcome,
                userId,
                conversationId,
                screen,
                entityCount,
                messageLength,
                replyLength,
                latencyMs,
                stopReason == null ? "-" : stopReason,
                errorCode == null ? "-" : errorCode);
    }

    private static void logRootCause(Throwable ex) {
        Throwable cause = ex;
        while (cause.getCause() != null && cause.getCause() != cause) {
            cause = cause.getCause();
        }
        String raw = cause.getMessage() == null ? ex.getMessage() : cause.getMessage();
        if (raw == null) {
            raw = ex.getClass().getSimpleName();
        }
        // Root cause only at DEBUG, and only after secret-redaction.
        log.debug("assistant turn root cause: {}", SecretRedactor.redact(raw));
    }

    // ---- internals ----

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

    private static String snapshot(OutputStream out, StringBuffer collected) {
        synchronized (out) {
            return collected.toString();
        }
    }

    private static String trimOrEmpty(String s) {
        String t = TextUtil.trimToNull(s);
        return t == null ? "" : t;
    }

    private static String joinPartial(String partial, String note) {
        String t = TextUtil.trimToNull(partial);
        return t == null ? note : t + "\n\n" + note;
    }

    /** Run the persist action exactly once; swallow+log failure as a signal. */
    private static boolean persistOnce(AtomicBoolean guard, Runnable action) {
        if (!guard.compareAndSet(false, true)) {
            return false;
        }
        try {
            action.run();
            return true;
        } catch (RuntimeException ex) {
            log.warn("assistant stream: failed to persist turn", ex);
            return false;
        }
    }

    private void writeNdjsonLine(OutputStream out, Object event) throws IOException {
        synchronized (out) {
            out.write(objectMapper.writeValueAsBytes(event));
            out.write('\n');
            out.flush();
        }
    }

    private void writeQuiet(OutputStream out, Object event) {
        try {
            writeNdjsonLine(out, event);
        } catch (IOException ex) {
            log.debug("assistant stream: failed to write terminal line (client gone?)", ex);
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

    private static Map<String, Object> pingEvent() {
        Map<String, Object> event = new LinkedHashMap<>();
        event.put("type", "ping");
        return event;
    }

    // Emitted BEFORE the terminal line so a client stopping at done/error still sees it; on receipt retry idempotently (no success reply cached for the key).
    private static Map<String, Object> persistFailedEvent() {
        Map<String, Object> event = new LinkedHashMap<>();
        event.put("type", "persist_failed");
        return event;
    }
}
