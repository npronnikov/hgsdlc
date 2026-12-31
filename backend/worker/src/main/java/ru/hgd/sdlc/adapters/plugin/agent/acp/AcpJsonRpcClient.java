package ru.hgd.sdlc.adapters.plugin.agent.acp;

import com.fasterxml.jackson.core.io.JsonStringEncoder;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.core.JsonProcessingException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import ru.hgd.sdlc.application.execution.exception.AcpClientGoneException;
import ru.hgd.sdlc.application.execution.exception.AcpRuntimeException;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

public class AcpJsonRpcClient implements AutoCloseable {
    public interface RequestHandler {
        Object handle(JsonNode params);
    }

    public interface NotificationHandler {
        void handle(JsonNode params);
    }

    private static final Logger log = LoggerFactory.getLogger(AcpJsonRpcClient.class);
    private static final int STDERR_TAIL_MAX_CHARS = 64 * 1024;

    private final Process process;
    private final ObjectMapper objectMapper;
    private final BufferedWriter stdin;
    private final Object writeLock = new Object();
    private final AtomicLong idSequence = new AtomicLong(1);
    private final ConcurrentHashMap<Long, CompletableFuture<JsonNode>> pending = new ConcurrentHashMap<>();
    private final ArrayDeque<String> stderrTailLines = new ArrayDeque<>();
    private int stderrTailChars = 0;
    private final AtomicBoolean closed = new AtomicBoolean(false);
    private final AtomicBoolean streamsAtEof = new AtomicBoolean(false);
    private final CompletableFuture<Throwable> failureSignal = new CompletableFuture<>();
    private final Map<String, RequestHandler> requestHandlers;
    private final Map<String, NotificationHandler> notificationHandlers;
    private final boolean diagnostic;
    private final Thread stdoutThread;
    private final Thread stderrThread;
    private volatile List<String> protectedValues = List.of();

    public AcpJsonRpcClient(
            Process process,
            ObjectMapper objectMapper,
            Map<String, RequestHandler> requestHandlers,
            Map<String, NotificationHandler> notificationHandlers,
            boolean diagnostic
    ) {
        this(process, objectMapper, requestHandlers, notificationHandlers, diagnostic, List.of());
    }

    AcpJsonRpcClient(Process process, ObjectMapper objectMapper, Map<String, RequestHandler> requestHandlers,
            Map<String, NotificationHandler> notificationHandlers, boolean diagnostic, List<String> protectedValues) {
        // Some CLIs print configuration errors immediately after spawn, before initialize.
        if (!protectedValues.isEmpty()) protectValues(protectedValues);
        this.diagnostic = diagnostic;
        this.process = process;
        this.objectMapper = objectMapper;
        this.requestHandlers = requestHandlers == null ? Map.of() : requestHandlers;
        this.notificationHandlers = notificationHandlers == null ? Map.of() : notificationHandlers;
        this.stdin = new BufferedWriter(new OutputStreamWriter(process.getOutputStream(), StandardCharsets.UTF_8));
        this.stdoutThread = new Thread(this::readStdout, "hgsdlc-acp-stdout-" + process.pid());
        this.stdoutThread.setDaemon(true);
        this.stdoutThread.start();
        this.stderrThread = new Thread(this::drainStderr, "hgsdlc-acp-stderr-" + process.pid());
        this.stderrThread.setDaemon(true);
        this.stderrThread.start();
    }

    public <T> CompletableFuture<T> call(String method, Object params, Class<T> resultType) {
        return call(method, params, resultType, null);
    }

    // One ACP process can emit late errors from earlier sessions. Register values before sending them.
    synchronized void protectValues(List<String> values) {
        var all = new ArrayList<>(protectedValues);
        for (String value : values) {
            if (value == null || value.isEmpty()) continue;
            all.add(value);
            all.add(new String(JsonStringEncoder.getInstance().quoteAsString(value)));
            value.lines().filter(line -> !line.isEmpty()).forEach(all::add);
        }
        protectedValues = all.stream().distinct().sorted(Comparator.comparingInt(String::length).reversed()).toList();
    }

    String redact(String text) {
        if (text == null) return null;
        for (String value : protectedValues) text = text.replace(value, "[REDACTED]");
        return text;
    }

    // Jackson and callback exceptions can carry entire frames in their message or nested causes.
    private RuntimeException safeFailure(RuntimeException failure) {
        if (protectedValues.isEmpty() || failure instanceof AcpClientGoneException) return failure;
        String code = failure instanceof AcpRuntimeException acp ? acp.getErrorCode() : "ACP_CALL_FAILED";
        return new AcpRuntimeException(code, redact(failure.getMessage()));
    }

    /**
     * timeout == null -> no deadline (bounded only by response or process death).
     * With a deadline the orTimeout timer is armed on the SOURCE future registered
     * in {@link #pending} — not on the derived future returned to the caller — so a
     * timed-out call both completes exceptionally and evicts itself from the map.
     * A late response for the evicted id is then a harmless no-op in
     * {@link #handleResponse} (unknown ids are ignored).
     */
    public <T> CompletableFuture<T> call(String method, Object params, Class<T> resultType, Duration timeout) {
        long id = idSequence.getAndIncrement();
        CompletableFuture<JsonNode> future = new CompletableFuture<>();
        pending.put(id, future);
        // eviction hook is attached AFTER registration: orTimeout may complete the
        // future at once for a zero/negative duration, and whenComplete on an
        // already-completed future runs immediately
        if (timeout != null) {
            future.orTimeout(timeout.toMillis(), TimeUnit.MILLISECONDS);
        }
        future.whenComplete((result, error) -> pending.remove(id, future));
        ObjectNode envelope = objectMapper.createObjectNode();
        envelope.put("jsonrpc", "2.0");
        envelope.put("id", id);
        envelope.put("method", method);
        try {
            envelope.set("params", objectMapper.valueToTree(params == null ? Map.of() : params));
            writeLine(envelope);
        } catch (RuntimeException ex) {
            // never leave an undeliverable request registered in pending
            var failure = safeFailure(ex);
            future.completeExceptionally(failure);
            throw failure;
        }
        return future.thenApply(node -> {
            try {
                return objectMapper.convertValue(node, resultType);
            } catch (RuntimeException ex) {
                throw safeFailure(ex);
            }
        });
    }

    public void notify(String method, Object params) {
        ObjectNode envelope = objectMapper.createObjectNode();
        envelope.put("jsonrpc", "2.0");
        envelope.put("method", method);
        envelope.set("params", objectMapper.valueToTree(params == null ? Map.of() : params));
        writeLine(envelope);
    }

    public boolean isAlive() {
        return process.isAlive();
    }

    private void writeLine(ObjectNode envelope) {
        synchronized (writeLock) {
            if (closed.get()) {
                throw transportClosed();
            }
            try {
                stdin.write(objectMapper.writeValueAsString(envelope));
                stdin.write('\n');
                stdin.flush();
            } catch (IOException ex) {
                throw new AcpRuntimeException("ACP_IO_FAILED", "Failed to write ACP request: " + redact(ex.getMessage()));
            }
        }
    }

    private String readFrame(BufferedReader reader) throws IOException {
        if (!diagnostic) return reader.readLine();
        var line = new StringBuilder();
        int next;
        while ((next = reader.read()) != -1 && next != '\n') {
            if (line.length() >= 4 * 1024 * 1024) throw new IOException("Agent response exceeded the size limit");
            line.append((char) next);
        }
        return next == -1 && line.isEmpty() ? null : line.toString();
    }

    private void readStdout() {
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = readFrame(reader)) != null) {
                if (line.isBlank()) {
                    continue;
                }
                try {
                    dispatch(objectMapper.readTree(line));
                } catch (JsonProcessingException ex) {
                    log.warn("Invalid ACP JSON-RPC frame ({})", ex.getClass().getSimpleName());
                } catch (RuntimeException ex) {
                    // AcpClientGoneException = the streaming HTTP client disconnected
                    // and a chunk write failed. This is expected during teardown, so
                    // downgrade the per-chunk log to DEBUG; the cancel bridge below
                    // still runs unconditionally to free the turn slot.
                    if (ex instanceof AcpClientGoneException) {
                        log.debug("ACP client gone; completing pending turn");
                    } else {
                        log.warn("ACP JSON-RPC handler failed ({})", ex.getClass().getSimpleName());
                    }
                    completePendingExceptionally(safeFailure(ex));
                }
            }
        } catch (IOException ex) {
            log.warn("ACP stdout closed: {}", redact(ex.getMessage()));
        } finally {
            streamsAtEof.set(true);
            completePendingExceptionally(transportClosed());
        }
    }

    private void completePendingExceptionally(Throwable ex) {
        failureSignal.complete(ex);
        pending.values().forEach(future -> future.completeExceptionally(ex));
        pending.clear();
    }

    public CompletableFuture<Throwable> failureSignal() {
        return failureSignal;
    }

    /**
     * Completes the in-flight request future (if any) exceptionally. Used by the
     * abort path (heartbeat detecting a gone HTTP client mid-generation-pause) to
     * unblock a {@code prompt()} that is otherwise stuck on {@code .join()}.
     * During an active turn {@link #pending} holds exactly the one
     * {@code session/prompt} future, so this frees the slot: {@code prompt()}
     * then throws, fires a single {@code session/cancel} notify in its catch,
     * and clears {@code activeTurn} in its finally. Idempotent and safe to call
     * when nothing is pending.
     */
    public void abortPending(Throwable ex) {
        completePendingExceptionally(ex);
    }

    private void drainStderr() {
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(process.getErrorStream(), StandardCharsets.UTF_8))) {
            if (diagnostic) {
                // A diagnostic may contain unsaved credentials. Never retain or log stderr.
                reader.transferTo(java.io.Writer.nullWriter());
                return;
            }
            String line;
            while ((line = reader.readLine()) != null) {
                String safeLine = redact(line);
                log.debug("[acp stderr] {}", safeLine);
                recordStderrLine(safeLine);
            }
        } catch (IOException ignored) {
        } finally {
            streamsAtEof.set(true);
        }
    }

    // Tail-kept ring buffer: the last stderr lines are the usual post-mortem for a failed agent.
    private void recordStderrLine(String line) {
        String kept = line.length() > STDERR_TAIL_MAX_CHARS
                ? line.substring(line.length() - STDERR_TAIL_MAX_CHARS)
                : line;
        synchronized (stderrTailLines) {
            stderrTailLines.addLast(kept);
            stderrTailChars += kept.length() + 1;
            while (stderrTailChars > STDERR_TAIL_MAX_CHARS && stderrTailLines.size() > 1) {
                stderrTailChars -= stderrTailLines.pollFirst().length() + 1;
            }
        }
    }

    /**
     * Drains and returns the buffered stderr tail (empty string when nothing was
     * captured), clearing the buffer — each caller's dump covers its own turn
     * window. A dead process's final stderr lines may still be unread when the
     * caller unblocks, so wait briefly for the drain thread; EOF is guaranteed
     * once the process has exited. The EOF latch closes the reap-lag window:
     * Process.isAlive() flips only when the JVM reaper runs, which can trail the
     * stdout EOF that actually unblocked the caller.
     */
    public String takeStderrTail() {
        if (streamsAtEof.get() || !process.isAlive()) {
            try {
                stderrThread.join(500);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
        }
        synchronized (stderrTailLines) {
            String tail = String.join("\n", stderrTailLines);
            stderrTailLines.clear();
            stderrTailChars = 0;
            return tail;
        }
    }

    private void dispatch(JsonNode node) {
        JsonNode id = node.get("id");
        String method = node.path("method").isMissingNode() || node.path("method").isNull()
                ? null
                : node.path("method").asText();
        if (method != null && id != null) {
            handleIncomingRequest(id, method, node.get("params"));
            return;
        }
        if (method != null) {
            NotificationHandler handler = notificationHandlers.get(method);
            if (handler != null) {
                handler.handle(node.get("params"));
            }
            return;
        }
        if (id != null) {
            handleResponse(id, node);
        }
    }

    private void handleIncomingRequest(JsonNode id, String method, JsonNode params) {
        ObjectNode response = objectMapper.createObjectNode();
        response.put("jsonrpc", "2.0");
        response.set("id", id);
        RequestHandler handler = requestHandlers.get(method);
        if (handler == null) {
            ObjectNode error = objectMapper.createObjectNode();
            error.put("code", -32601);
            error.put("message", "Method not found: " + redact(method));
            response.set("error", error);
        } else {
            try {
                response.set("result", objectMapper.valueToTree(handler.handle(params)));
            } catch (Exception ex) {
                ObjectNode error = objectMapper.createObjectNode();
                error.put("code", -32603);
                error.put("message", redact(ex.getMessage()));
                response.set("error", error);
            }
        }
        writeLine(response);
    }

    private void handleResponse(JsonNode id, JsonNode node) {
        CompletableFuture<JsonNode> future = pending.remove(id.asLong());
        if (future == null) {
            return;
        }
        if (node.has("error")) {
            JsonNode error = node.path("error");
            int agentErrorCode = error.path("code").asInt();
            String agentErrorMessage = redact(error.path("message").asText(""));
            // Agent-originated error fields travel as structured details: safe to surface
            // to clients (assistant UI shows them under the whitelisted message), unlike
            // the exception message which for other codes may embed launch command / paths.
            Map<String, Object> details = new java.util.HashMap<>();
            details.put("agent_error_code", agentErrorCode);
            details.put("agent_error_message", agentErrorMessage);
            JsonNode errorData = error.path("data");
            if (errorData != null && !errorData.isNull() && !errorData.isMissingNode()) {
                details.put("agent_error_data", redact(errorData.toString()));
            }
            future.completeExceptionally(new AcpRuntimeException(
                    "ACP_REQUEST_FAILED",
                    "ACP agent error " + agentErrorCode + ": " + agentErrorMessage,
                    details
            ));
        } else {
            future.complete(node.get("result"));
        }
    }

    @Override
    public void close() {
        close(true);
    }

    void closeTransport() {
        close(false);
    }

    private void close(boolean destroyProcess) {
        if (!closed.compareAndSet(false, true)) {
            return;
        }
        try {
            stdin.close();
        } catch (IOException ignored) {
        }
        try {
            if (destroyProcess) {
                process.destroy();
            } else {
                closeOutputStreams();
            }
        } finally {
            stdoutThread.interrupt();
            stderrThread.interrupt();
            completePendingExceptionally(transportClosed());
        }
    }

    private void closeOutputStreams() {
        try (var stdout = process.getInputStream(); var stderr = process.getErrorStream()) {
            // The owner has already confirmed exit.
        } catch (IOException ignored) {
        }
    }

    private AcpRuntimeException transportClosed() {
        return new AcpRuntimeException("ACP_PROCESS_TERMINATED", "ACP process terminated before responding");
    }
}
