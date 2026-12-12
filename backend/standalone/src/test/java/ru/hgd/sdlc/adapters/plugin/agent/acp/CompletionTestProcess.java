package ru.hgd.sdlc.adapters.plugin.agent.acp;

import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.*;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.CountDownLatch;

/** Wire-level fake with a live reader after the first prompt response. */
final class CompletionTestProcess extends Process {
    private final ObjectMapper mapper = new ObjectMapper();
    private final PipedOutputStream requests = new PipedOutputStream();
    private final PipedInputStream requestInput = new PipedInputStream(requests);
    private final PipedOutputStream responses = new PipedOutputStream();
    private final PipedInputStream responseInput = new PipedInputStream(responses);
    private final Thread worker;
    private volatile boolean alive = true;
    final CountDownLatch parentResponded = new CountDownLatch(1);
    final CountDownLatch promptReceived = new CountDownLatch(1);
    volatile int promptCount;

    CompletionTestProcess(String mode, Path workspace) throws IOException {
        worker = new Thread(() -> serve(mode, workspace), "completion-fixture");
        worker.setDaemon(true);
        worker.start();
    }

    private void send(Object value) throws IOException {
        responses.write((mapper.writeValueAsString(value) + "\n").getBytes(java.nio.charset.StandardCharsets.UTF_8));
        responses.flush();
    }

    private void update(String session, Object value) throws IOException {
        send(Map.of("jsonrpc", "2.0", "method", "session/update", "params", Map.of("sessionId", session, "update", value)));
    }

    private void child(String parent, String child, String state) throws IOException {
        update(parent, Map.of("sessionUpdate", "subagent_update", "sessionId", child,
                "state", "idle".equals(state) ? Map.of("state", state, "stopReason", "end_turn") : Map.of("state", state)));
    }

    private void openCodeChild(String parent, String child, String status) throws IOException {
        send(Map.of("jsonrpc", "2.0", "method", "opencode/session/child_update", "params",
                Map.of("rootSessionId", "root", "parentSessionId", parent, "childSessionId", child,
                        "depth", "root".equals(parent) ? 1 : 2, "type", "status", "status", status)));
    }

    private void serve(String mode, Path workspace) {
        boolean started = false;
        int polls = 0;
        com.fasterxml.jackson.databind.JsonNode pendingPromptId = null;
        try (var reader = new BufferedReader(new InputStreamReader(requestInput))) {
            for (String line; (line = reader.readLine()) != null;) {
                var request = mapper.readTree(line);
                if (!request.has("method")) continue;
                String method = request.path("method").asText();
                Object result = Map.of();
                if ("session/cancel".equals(method) && pendingPromptId != null) {
                    var promptId = pendingPromptId;
                    pendingPromptId = null;
                    send(Map.of("jsonrpc", "2.0", "id", promptId, "result", Map.of("stopReason", "cancelled")));
                    parentResponded.countDown();
                    continue;
                }
                if ("session/prompt".equals(method) && "client-cancel".equals(mode)) {
                    started = true;
                    promptCount++;
                    update("root", Map.of("sessionUpdate", "agent_message_chunk", "content",
                            Map.of("type", "text", "text", "initial")));
                    pendingPromptId = request.get("id");
                    promptReceived.countDown();
                    continue;
                }
                if ("initialize".equals(method)) {
                    result = Map.of("protocolVersion", 1, "agentInfo", "opencode".equals(mode)
                            ? Map.of("name", "OpenCode", "version", "2.3.0") : "claude".equals(mode)
                            ? Map.of("name", "claude-agent-acp", "version", "0.107.0")
                            : Map.of("name", "codex-acp", "version", "2.6.0"),
                            "agentCapabilities", "opencode".equals(mode)
                                    ? Map.of("_meta", Map.of("opencode/child-session-updates", true)) : Map.of());
                    if ("opencode".equals(mode) && !request.path("params").path("clientCapabilities")
                            .path("_meta").path("opencode/child-session-updates").asBoolean()) {
                        throw new IOException("Client did not negotiate OpenCode child updates");
                    }
                    if ("claude".equals(mode) && request.path("params").path("clientCapabilities")
                            .path("_meta").has("jetbrains")) {
                        throw new IOException("Client must preserve Claude synchronous completion");
                    }
                } else if ("session/load".equals(method) && "codex-replay".equals(mode)) {
                    child("root", "historical", "idle");
                } else if ("session/prompt".equals(method)) {
                    started = true;
                    promptCount++;
                    if ("claude".equals(mode)) {
                        // A v1 bridge holds the response through child work and parent processing.
                        Thread.sleep(100);
                    }
                    if ("codex".equals(mode) && promptCount == 1) {
                        child("root", "a", "running");
                        child("a", "b", "running");
                    }
                    if ("opencode".equals(mode) && promptCount == 1) {
                        openCodeChild("root", "a", "created");
                        openCodeChild("a", "b", "running");
                    }
                    update("root", Map.of("sessionUpdate", "agent_message_chunk", "content",
                            Map.of("type", "text", "text", promptCount == 1 ? "initial" : "finalized")));
                    result = Map.of("stopReason", "end_turn");
                } else if ("qwen/status/session/tasks".equals(method)) {
                    if (started) polls++;
                    var tasks = new ArrayList<Map<String, Object>>();
                    if (started) {
                        for (int i = 0; i < 2; i++) {
                            String id = i == 0 ? "a" : "b";
                            int threshold = (i + 1) * 2;
                            tasks.add(Map.of("id", id, "kind", "agent", "startTime", 1,
                                    "status", polls >= threshold ? "completed" : "running", "isBackgrounded", true));
                            if (polls == threshold) {
                                update("root", Map.of("sessionUpdate", "agent_message_chunk", "content", Map.of("type", "text", "text", id),
                                        "_meta", Map.of("source", "background_notification", "backgroundTask", Map.of("taskId", id))));
                                send(Map.of("jsonrpc", "2.0", "id", "write-" + id, "method", "fs/write_text_file", "params",
                                        Map.of("sessionId", "root", "path", workspace.resolve(id + ".txt").toString(), "content", id)));
                                send(Map.of("jsonrpc", "2.0", "method", "_qwencode/end_turn", "params",
                                        Map.of("sessionId", "root", "source", "background_notification", "reason", "end_turn")));
                            }
                        }
                    }
                    if ("timeout".equals(mode) && started) {
                        tasks.clear();
                        tasks.add(Map.of("id", "never", "kind", "agent", "status", "running", "isBackgrounded", true));
                    }
                    if ("qwen-foreground".equals(mode) && started) {
                        // Qwen lifecycle: a foreground (synchronous) task completes and is
                        // then unregistered; a child-owned monitor stays completed in the
                        // registry, and neither result reaches the root as a background
                        // notification.
                        tasks.clear();
                        if (polls == 1) {
                            tasks.add(Map.of("id", "fg", "kind", "agent", "startTime", 1,
                                    "status", "running", "isBackgrounded", false));
                        } else if (polls == 2) {
                            tasks.add(Map.of("id", "fg", "kind", "agent", "startTime", 1,
                                    "endTime", 2, "status", "completed", "isBackgrounded", false));
                        } else {
                            tasks.add(Map.of("id", "bg", "kind", "monitor", "startTime", 1,
                                    "endTime", 2, "status", "completed", "isBackgrounded", true,
                                    "ownerAgentId", "child-1"));
                        }
                    }
                    result = Map.of("v", 1, "sessionId", "root", "tasks", tasks);
                }
                if (request.has("id")) send(Map.of("jsonrpc", "2.0", "id", request.get("id"), "result", result));
                if ("session/prompt".equals(method)) parentResponded.countDown();
                if ("session/prompt".equals(method) && "eof".equals(mode)) return;
                if ("session/prompt".equals(method) && "codex".equals(mode) && promptCount == 1) {
                    Thread.sleep(100);
                    child("root", "a", "idle");
                    Thread.sleep(100);
                    child("a", "b", "idle");
                }
                if ("session/prompt".equals(method) && "opencode".equals(mode) && promptCount == 1) {
                    Thread.sleep(100);
                    openCodeChild("root", "a", "completed");
                    Thread.sleep(100);
                    send(Map.of("jsonrpc", "2.0", "id", "child-write", "method", "fs/write_text_file", "params",
                            Map.of("sessionId", "b", "path", workspace.resolve("b.txt").toString(), "content", "child result")));
                    openCodeChild("a", "b", "completed");
                }
            }
        } catch (IOException | InterruptedException ignored) {
            // Teardown closes both sides of the pipe.
        } finally {
            alive = false;
            try { responses.close(); } catch (IOException ignored) { }
        }
    }

    @Override public OutputStream getOutputStream() { return requests; }
    @Override public InputStream getInputStream() { return responseInput; }
    @Override public InputStream getErrorStream() { return InputStream.nullInputStream(); }
    @Override public long pid() { return 4444; }
    @Override public boolean isAlive() { return alive; }
    @Override public int waitFor() throws InterruptedException { worker.join(); return 0; }
    @Override public boolean waitFor(long timeout, TimeUnit unit) throws InterruptedException { worker.join(unit.toMillis(timeout)); return !alive; }
    @Override public int exitValue() { if (alive) throw new IllegalThreadStateException(); return 0; }
    @Override public void destroy() {
        alive = false;
        worker.interrupt();
        try { requests.close(); } catch (IOException ignored) { }
        try { responses.close(); } catch (IOException ignored) { }
    }
}
