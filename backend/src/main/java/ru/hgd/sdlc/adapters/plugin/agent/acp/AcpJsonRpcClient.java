package ru.hgd.sdlc.adapters.plugin.agent.acp;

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
    private final AtomicBoolean streamsAtEof = new AtomicBoolean(false);
    private final CompletableFuture<Throwable> failureSignal = new CompletableFuture<>();
    private final Map<String, RequestHandler> requestHandlers;
    private final Map<String, NotificationHandler> notificationHandlers;
    private final Thread stdoutThread;
    private final Thread stderrThread;

    public AcpJsonRpcClient(
            Process process,
            ObjectMapper objectMapper,
            Map<String, RequestHandler> requestHandlers,
            Map<String, NotificationHandler> notificationHandlers
    ) {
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
        envelope.set("params", objectMapper.valueToTree(params == null ? Map.of() : params));
        try {
            writeLine(envelope);
        } catch (RuntimeException ex) {
            // never leave an undeliverable request registered in pending
            future.completeExceptionally(ex);
            throw ex;
        }
        return future.thenApply(node -> objectMapper.convertValue(node, resultType));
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
            try {
                stdin.write(objectMapper.writeValueAsString(envelope));
                stdin.write('\n');
                stdin.flush();
            } catch (IOException ex) {
                throw new AcpRuntimeException("ACP_IO_FAILED", "Failed to write ACP request: " + ex.getMessage());
            }
        }
    }

    private void readStdout() {
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (line.isBlank()) {
                    continue;
                }
                try {
                    dispatch(objectMapper.readTree(line));
                } catch (JsonProcessingException ex) {
                    log.warn("Failed to dispatch ACP JSON-RPC line: {}", line, ex);
                } catch (RuntimeException ex) {
                    // AcpClientGoneException = the streaming HTTP client disconnected
                    // and a chunk write failed. This is expected during teardown, so
                    // downgrade the per-chunk log to DEBUG; the cancel bridge below
                    // still runs unconditionally to free the turn slot.
                    if (ex instanceof AcpClientGoneException) {
                        log.debug("ACP client gone; completing pending turn");
                    } else {
                        log.warn("ACP JSON-RPC handler failed: {}", line, ex);
                    }
                    completePendingExceptionally(ex);
                }
            }
        } catch (IOException ex) {
            log.warn("ACP stdout closed: {}", ex.getMessage());
        } finally {
            streamsAtEof.set(true);
            AcpRuntimeException closed = new AcpRuntimeException(
                    "ACP_PROCESS_TERMINATED",
                    "ACP process terminated before responding"
            );
            completePendingExceptionally(closed);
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
            String line;
            while ((line = reader.readLine()) != null) {
                log.debug("[acp stderr] {}", line);
                recordStderrLine(line);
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
            error.put("message", "Method not found: " + method);
            response.set("error", error);
        } else {
            try {
                Object result = handler.handle(params);
                if (result instanceof java.util.concurrent.CompletionStage<?> stage) {
                    // асинхронный ответ (например, вопрос человеку): поток чтения stdout не блокируется
                    stage.whenComplete((value, failure) -> writeAsyncResponse(response, value, failure));
                    return;
                }
                response.set("result", objectMapper.valueToTree(result));
            } catch (Exception ex) {
                setError(response, ex.getMessage());
            }
        }
        writeLine(response);
    }

    private void writeAsyncResponse(ObjectNode response, Object value, Throwable failure) {
        if (failure != null) {
            Throwable cause = failure instanceof java.util.concurrent.CompletionException && failure.getCause() != null
                    ? failure.getCause() : failure;
            setError(response, cause.getMessage());
        } else {
            response.set("result", objectMapper.valueToTree(value));
        }
        try {
            writeLine(response);
        } catch (RuntimeException ex) {
            log.debug("ACP async response not delivered: {}", ex.getMessage());
        }
    }

    private void setError(ObjectNode response, String message) {
        ObjectNode error = objectMapper.createObjectNode();
        error.put("code", -32603);
        error.put("message", message);
        response.set("error", error);
    }

    private void handleResponse(JsonNode id, JsonNode node) {
        CompletableFuture<JsonNode> future = pending.remove(id.asLong());
        if (future == null) {
            return;
        }
        if (node.has("error")) {
            JsonNode error = node.path("error");
            int agentErrorCode = error.path("code").asInt();
            String agentErrorMessage = error.path("message").asText("");
            // Agent-originated error fields travel as structured details: safe to surface
            // to clients (assistant UI shows them under the whitelisted message), unlike
            // the exception message which for other codes may embed launch command / paths.
            Map<String, Object> details = new java.util.HashMap<>();
            details.put("agent_error_code", agentErrorCode);
            details.put("agent_error_message", agentErrorMessage);
            JsonNode errorData = error.path("data");
            if (errorData != null && !errorData.isNull() && !errorData.isMissingNode()) {
                details.put("agent_error_data", errorData.toString());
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
        try {
            stdin.close();
        } catch (IOException ignored) {
        }
        process.destroy();
        stdoutThread.interrupt();
        stderrThread.interrupt();
    }
}
