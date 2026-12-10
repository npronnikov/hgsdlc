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
import java.util.regex.Matcher;
import java.util.regex.Pattern;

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

    /** Sliding tail kept un-emitted so a secret split across chunk boundaries is stitched before redaction. */
    static final int HOLDBACK_CHARS = 128;

    private static final String PEM_BEGIN = "-----BEGIN";
    private static final String PEM_END = "-----END";

    // Value-form secret introducer at the emission cut (Bearer <tok>, token: value, KEY=value):
    // the \S+ value has not arrived yet (or is still held back).
    private static final Pattern DANGLING_SECRET_INTRODUCER =
            Pattern.compile("(?i)(?:bearer|[A-Za-z][A-Za-z0-9_-]{1,40}\\s*[:=])\\s*$");

    // Separator + value still held RIGHT of the cut ("key : value"): the key word ending at the cut must stay held too.
    private static final Pattern SEPARATOR_AHEAD = Pattern.compile("\\s*[:=]");

    // Client-facing message derived ONLY from this map (never the raw exception — may carry secrets).
    // Keep an entry for EVERY thrown AcpRuntimeException code; AssistantStreamHandlerTest pins the union
    // against the source so a new code cannot silently fall through to the generic "Assistant error.".
    private static final Map<String, String> ERROR_MESSAGES = Map.ofEntries(
            Map.entry("ACP_ASSISTANT_FAILED", "Assistant failed to respond. Please try again."),
            Map.entry("ACP_ASSISTANT_BUSY", "Assistant is busy. Please retry shortly."),
            Map.entry("ACP_TURN_ALREADY_ACTIVE", "A response is already being generated for this conversation."),
            Map.entry("ACP_SESSION_MISSING", "Assistant session expired. Please retry."),
            Map.entry("ACP_SESSION_MISMATCH", "The agent returned a different session than requested."),
            Map.entry("ACP_SESSION_RESUME_INTERRUPTED", "Assistant session resume was interrupted. Please retry."),
            Map.entry("ACP_ASK_SESSION_MISSING", "Assistant session is not available. Please retry."),
            Map.entry("ACP_TIMEOUT", "Assistant call timed out. Please retry."),
            Map.entry("ACP_CALL_FAILED", "Assistant call failed. Please retry."),
            Map.entry("ACP_CLIENT_GONE", "Assistant connection was lost."),
            Map.entry("RUN_CANCELLED", "The run was cancelled."),
            Map.entry("ACP_CALLBACK_WITHOUT_TURN", "Assistant call failed. Please retry."),
            Map.entry("ACP_FILE_READ_FAILED", "Assistant call failed. Please retry."),
            Map.entry("ACP_FILE_WRITE_FAILED", "Assistant call failed. Please retry."),
            Map.entry("ACP_IO_FAILED", "Assistant call failed. Please retry."),
            Map.entry("ACP_PATH_DENIED", "Assistant call failed. Please retry."),
            Map.entry("ACP_PROCESS_START_FAILED", "Assistant failed to start. Please retry."),
            Map.entry("ACP_PREPARED_PROCESS_REVOKED", "Assistant process changed. Please retry."),
            Map.entry("ACP_PREPARED_TURN_CONSUMED", "The prepared assistant request is no longer available. Please retry."),
            Map.entry("ACP_SECTION_CONFIGURATION_CHANGED", "Assistant configuration changed. Please retry."),
            Map.entry("ACP_COMPLETION_STOP_UNCONFIRMED", "Assistant process could not be stopped. Check the agent runtime before retrying."),
            Map.entry("ACP_COMPLETION_UNSUPPORTED", "This ACP bridge does not support verified task completion."),
            Map.entry("ACP_COMPLETION_OBSERVATION_LOST", "Agent activity could not be verified. Check the agent runtime."),
            Map.entry("ACP_COMPLETION_CHILD_FAILED", "A child task or its result processing failed."),
            Map.entry("ACP_COMPLETION_RESIDUAL_WORK", "The agent session still has unfinished work."),
            Map.entry("ACP_COMPLETION_UNKNOWN_SESSION", "The agent sent a callback from an unknown session."),
            Map.entry("ACP_COMPLETION_TIMEOUT", "Waiting for agent completion timed out."),
            Map.entry("ACP_COMPLETION_CANCELLED", "Waiting for agent completion was cancelled."),
            Map.entry("ACP_COMPLETION_STOPPED", "The agent did not finish successfully."),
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
    private final AssistantProposalService proposalService;
    private final ScheduledExecutorService heartbeatExecutor;

    public AssistantStreamHandler(
            ObjectMapper objectMapper,
            AssistantChatService chatService,
            AssistantProposalService proposalService
    ) {
        this.objectMapper = objectMapper;
        this.chatService = chatService;
        this.proposalService = proposalService;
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
        // Emission tail: only text that cannot be part of an unfinished secret drains out of here (SEC-3).
        StringBuffer holdback = new StringBuffer();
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
                String emit;
                synchronized (out) {
                    collected.append(safe);
                    holdback.append(safe);
                    emit = drainEmit(holdback);
                }
                if (emit == null) {
                    return;
                }
                try {
                    writeNdjsonLine(out, messageEvent(emit));
                } catch (IOException ex) {
                    cancelDisconnectedTurn(clientGone, req);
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
                cancelDisconnectedTurn(clientGone, req);
                ScheduledFuture<?> self = heartbeatRef.get();
                if (self != null) {
                    self.cancel(false);
                }
            }
        }, HEARTBEAT_INTERVAL_MILLIS, HEARTBEAT_INTERVAL_MILLIS, TimeUnit.MILLISECONDS);
        heartbeatRef.set(heartbeat);

        try {
            String stopReason = req.turnRunner.run(req.sessionKey, req.composedPrompt, listener);
            // Full flush BEFORE the terminal line so no reply text is stranded in the holdback.
            flushHeldBeforeTerminal(out, holdback);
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
            // Как в рантайме рана (error_code + error_message в аудите): код и редлагированный
            // корневой диагноз — на WARN, полный стек — на DEBUG.
            log.warn("assistant stream turn failed code={} rootCause={}", errorCode(ex), rootCauseSummary(ex));
            log.debug("assistant stream turn failed: stack", ex);
            boolean gone = clientGone.get() || isClientGone(ex);
            if (gone) {
                cancelDisconnectedTurn(clientGone, req);
            }
            String reply = snapshot(out, collected);
            // gone -> partial reply tagged interrupted (real text, cacheable); else a safe error note (error-flagged, not cached).
            boolean errorFlag = !gone;
            String note = gone ? INTERRUPTED_NOTE : safeErrorMessage(ex);
            String agentContent = joinPartial(reply, note);
            boolean persistOk = persistOnce(persisted,
                    () -> chatService.saveAgentReply(req.conversationId, agentContent, errorFlag, req.idempotencyKey));
            logTurnEvent(gone ? "aborted" : "error", req.userId, req.conversationId, req.screen,
                    req.entityIds == null ? 0 : req.entityIds.size(),
                    req.userMessage == null ? 0 : req.userMessage.length(),
                    reply == null ? 0 : reply.length(),
                    (System.nanoTime() - req.startedNanos) / 1_000_000L, null, errorCode(ex));
            // DO NOT rethrow — a JSON error over the stream would corrupt it.
            terminated.set(true);
            emitHeldTailQuiet(out, holdback, !errorFlag);
            if (!gone) {
                if (!persistOk) {
                    writeQuiet(out, persistFailedEvent());
                }
                writeQuiet(out, errorEvent(errorCode(ex), safeErrorMessage(ex), safeErrorDetail(ex)));
            }
        } finally {
            terminated.set(true);
            heartbeat.cancel(false);
        }
    }

    private static void cancelDisconnectedTurn(AtomicBoolean clientGone, StreamTurnRequest request) {
        if (clientGone.compareAndSet(false, true)) {
            try {
                request.cancelRunner.cancel(request.sessionKey);
            } catch (RuntimeException failure) {
                log.debug("Assistant cancel after disconnect failed", failure);
            }
        }
    }

    /** Pre-stream validation: emit a single in-band error line. */
    public void writeError(OutputStream out, String code, String message) throws IOException {
        writeNdjsonLine(out, errorEvent(code, message, ""));
    }

    /** Idempotent replay over the stream: replay the cached reply (redacted) then terminate. */
    public void emitCachedReply(OutputStream out, String reply) throws IOException {
        writeNdjsonLine(out, messageEvent(SecretRedactor.redact(reply == null ? "" : reply)));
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

    /**
     * Client-safe technical detail shown UNDER the whitelisted message, mirroring the run
     * runtime's error_message. Derived ONLY from structured AcpRuntimeException details
     * (agent-produced JSON-RPC fields, redacted) — never from the raw exception message,
     * which for other codes may embed launch command / workspace / OS text. Blank when the
     * code carries no agent-side diagnosis.
     */
    public static String safeErrorDetail(Throwable ex) {
        if (!(ex instanceof AcpRuntimeException acp) || acp.getDetails().isEmpty()) {
            return "";
        }
        Object code = acp.getDetails().get("agent_error_code");
        Object message = acp.getDetails().get("agent_error_message");
        if (code == null || message == null) {
            return "";
        }
        StringBuilder detail = new StringBuilder("ACP agent error ").append(code).append(": ")
                .append(SecretRedactor.redact(String.valueOf(message)));
        Object data = acp.getDetails().get("agent_error_data");
        if (data != null) {
            String redactedData = SecretRedactor.redact(String.valueOf(data));
            if (redactedData.length() > 512) {
                redactedData = redactedData.substring(0, 512) + "…";
            }
            detail.append(" (data: ").append(redactedData).append(')');
        }
        return detail.toString();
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

    /** Redacted root-cause message (server logs only; may still carry paths/commands). */
    private static String rootCauseSummary(Throwable ex) {
        Throwable cause = ex;
        while (cause.getCause() != null && cause.getCause() != cause) {
            cause = cause.getCause();
        }
        String raw = cause.getMessage() == null ? ex.getMessage() : cause.getMessage();
        if (raw == null) {
            raw = ex.getClass().getSimpleName();
        }
        return SecretRedactor.redact(raw);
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

    // ---- SEC-3: redacted NDJSON emission with a sliding holdback ----

    /**
     * Drains everything past a {@link #HOLDBACK_CHARS}-wide tail, with the cut moved left so no
     * secret-shaped region is ever split: a secret straddling the cut would be redacted partially
     * (prefix sentinel'd, body leaked raw on the next drain). Emitted text always passes redact().
     */
    private static String drainEmit(StringBuffer holdback) {
        if (holdback.length() <= HOLDBACK_CHARS) {
            return null;
        }
        int cut = holdback.length() - HOLDBACK_CHARS;
        int prev;
        do {
            prev = cut;
            cut = pemGate(holdback, cut);
            cut = proposalGate(holdback, cut);
            cut = introducerGate(holdback, cut);
            cut = tokenSafeCut(holdback, cut);
            cut = separatorAheadGate(holdback, cut);
        } while (cut > 0 && cut != prev);
        if (cut <= 0) {
            return null;
        }
        String head = holdback.substring(0, cut);
        holdback.delete(0, cut);
        return SecretRedactor.redact(head);
    }

    /** Terminal flush: everything still held goes out redacted before done/error. */
    private String flushHoldback(OutputStream out, StringBuffer holdback, boolean stripProposals) {
        synchronized (out) {
            if (holdback.length() == 0) {
                return null;
            }
            String tail = holdback.toString();
            holdback.setLength(0);
            String redacted = SecretRedactor.redact(tail);
            // Strip valid blocks only when the persist path does (errorFlag rows keep them inline): flushed text == stored row.
            return stripProposals ? proposalService.stripValidBlocks(redacted) : redacted;
        }
    }

    /** Success-path flush: a failed write means the client vanished mid-flush — surface as client-gone. */
    private void flushHeldBeforeTerminal(OutputStream out, StringBuffer holdback) {
        String tail = flushHoldback(out, holdback, true);
        if (tail != null) {
            try {
                writeNdjsonLine(out, messageEvent(tail));
            } catch (IOException ex) {
                throw new AcpClientGoneException(ex);
            }
        }
    }

    private void emitHeldTailQuiet(OutputStream out, StringBuffer holdback, boolean stripProposals) {
        String tail = flushHoldback(out, holdback, stripProposals);
        if (tail != null) {
            writeQuiet(out, messageEvent(tail));
        }
    }

    // A PEM block spans newlines so the token gate cannot hold it as one unit: hold from an unclosed BEGIN.
    private static int pemGate(StringBuffer buf, int cut) {
        int from = 0;
        while (true) {
            int begin = buf.indexOf(PEM_BEGIN, from);
            if (begin < 0 || begin >= cut) {
                return cut;
            }
            int end = buf.indexOf(PEM_END, begin);
            int close = end < 0 ? -1 : buf.indexOf("-----", end + PEM_END.length());
            int eol = end < 0 ? -1 : buf.indexOf("\n", end);
            // complete only once the END line (closing dashes + newline) sits inside the emitted part
            if (close < 0 || eol < 0 || close > eol || eol >= cut) {
                return begin;
            }
            from = eol;
        }
    }

    // A ```assistant-proposal fence must never stream out raw (F12): hold from its opener, so the
    // whole block (plus any tail after it) waits for the terminal flush, which mirrors the persist
    // path — the live display then matches the persisted row.
    private static int proposalGate(StringBuffer buf, int cut) {
        int open = buf.indexOf(AssistantProposalService.PROPOSAL_FENCE_OPEN);
        if (open < 0 || open >= cut) {
            return cut;
        }
        return open;
    }

    // "Bearer" / "token:" / "KEY=" at the cut: the \S+ value has not arrived (or is still held) — hold the introducer too.
    private static int introducerGate(StringBuffer buf, int cut) {
        while (cut > 0) {
            Matcher m = DANGLING_SECRET_INTRODUCER.matcher(buf.substring(0, cut));
            if (!m.find()) {
                return cut;
            }
            cut = m.start();
        }
        return 0;
    }

    // Never split a whitespace-free run: scalar secrets (sk-…, ghp_…, JWT, base64) are single runs of any length.
    private static int tokenSafeCut(StringBuffer buf, int cut) {
        while (cut > 0 && cut < buf.length()
                && !Character.isWhitespace(buf.charAt(cut - 1))
                && !Character.isWhitespace(buf.charAt(cut))) {
            cut--;
        }
        return cut;
    }

    // Cut in the whitespace BEFORE a separator ("password : value"): the introducer gate only looks left of the
    // cut, so the key would emit alone and the next slice would start at ": value" with no key word to redact on.
    private static int separatorAheadGate(StringBuffer buf, int cut) {
        if (cut <= 0 || cut >= buf.length() || !SEPARATOR_AHEAD.matcher(buf.substring(cut)).lookingAt()) {
            return cut;
        }
        while (cut > 0 && Character.isWhitespace(buf.charAt(cut - 1))) {
            cut--;
        }
        while (cut > 0 && !Character.isWhitespace(buf.charAt(cut - 1))) {
            cut--;
        }
        return cut;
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

    private static Map<String, Object> errorEvent(String code, String message, String detail) {
        Map<String, Object> event = new LinkedHashMap<>();
        event.put("type", "error");
        event.put("code", code);
        event.put("message", message == null ? "" : message);
        // Agent-side diagnosis (e.g. "ACP agent error -32603: Internal error") shown under
        // the whitelisted message; blank for codes without an agent-originated cause.
        if (detail != null && !detail.isBlank()) {
            event.put("detail", detail);
        }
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
