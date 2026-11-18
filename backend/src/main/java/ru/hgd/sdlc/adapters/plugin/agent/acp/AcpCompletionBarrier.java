package ru.hgd.sdlc.adapters.plugin.agent.acp;

import com.fasterxml.jackson.databind.JsonNode;
import ru.hgd.sdlc.application.execution.exception.AcpRuntimeException;

import java.time.Duration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/** Attempt-scoped activity, updated by the RPC reader; waiting happens on the caller. */
final class AcpCompletionBarrier {
    private final String root;
    private final long deadline;
    private final Map<String, String> parents = new HashMap<>();
    private final Map<String, JsonNode> states = new HashMap<>();
    private final Map<String, String> baselineTasks = new HashMap<>();
    private final Map<String, Long> processedTasks = new HashMap<>();
    private final Set<String> observedTasks = new HashSet<>();
    private final Set<String> settledTasks = new HashSet<>();
    private String processingTask;
    private RuntimeException failure;
    private long workRevision;
    private long finalizedRevision;

    AcpCompletionBarrier(String root, Duration timeout) {
        this.root = root;
        deadline = timeout == null ? Long.MAX_VALUE : System.nanoTime() + timeout.toNanos();
    }

    synchronized void inherit(AcpCompletionBarrier previous) {
        if (previous == null) return;
        synchronized (previous) {
            parents.putAll(previous.parents);
            states.putAll(previous.states);
            workRevision = previous.workRevision;
            finalizedRevision = workRevision;
        }
    }

    synchronized boolean owns(String sessionId) {
        return root.equals(sessionId) || parents.containsKey(sessionId);
    }

    synchronized void update(String sessionId, JsonNode update) {
        if (!owns(sessionId)) return;
        if ("subagent_update".equals(update.path("sessionUpdate").asText())) {
            String child = update.path("sessionId").asText();
            if (child.isBlank() || child.equals(root)
                    || parents.containsKey(child) && !sessionId.equals(parents.get(child))) {
                fail(error("OBSERVATION_LOST", "Invalid child session association"));
                return;
            }
            JsonNode previous = states.get(child);
            if (!parents.containsKey(child) || update.has("state")
                    && "idle".equals(previous == null ? "" : previous.path("state").asText())
                    && !"idle".equals(update.path("state").path("state").asText())) workRevision++;
            parents.put(child, sessionId);
            if (update.has("state")) states.put(child, update.get("state"));
        }
        JsonNode meta = update.path("_meta");
        if (update.path("content").path("text").asText().startsWith("[notification error]")) {
            fail(error("CHILD_FAILED", "Provider failed to process a background notification"));
        }
        if ("background_notification".equals(meta.path("source").asText())) {
            processingTask = meta.path("backgroundTask").path("taskId").asText();
        }
        notifyAll();
    }

    synchronized void notificationEnd(JsonNode params) {
        if (!root.equals(params.path("sessionId").asText())
                || !"background_notification".equals(params.path("source").asText())) return;
        if (!"end_turn".equals(params.path("reason").asText())) {
            fail(error("STOPPED", "Background result processing did not finish successfully"));
        } else if (processingTask != null && !processingTask.isBlank()) {
            processedTasks.put(processingTask, System.currentTimeMillis());
        }
        processingTask = null;
        notifyAll();
    }

    synchronized boolean childrenComplete() {
        check();
        for (String child : parents.keySet()) {
            JsonNode snapshot = states.get(child);
            if (snapshot == null || snapshot.isNull()
                    || !"idle".equals(snapshot.path("state").asText())) {
                return false;
            }
            if (!"end_turn".equals(snapshot.path("stopReason").asText())) {
                throw error("CHILD_FAILED", "Child session did not finish successfully: " + child);
            }
        }
        return true;
    }

    synchronized boolean takeFinalizationRequired() {
        boolean result = workRevision != finalizedRevision;
        finalizedRevision = workRevision;
        return result;
    }

    synchronized void baseline(JsonNode snapshot) {
        validateSnapshot(snapshot);
        for (JsonNode task : snapshot.path("tasks")) {
            String status = task.path("status").asText();
            if (!terminal(status)) throw error("RESIDUAL_WORK", "Session has unfinished work before this attempt");
            baselineTasks.put(task.path("id").asText(), fingerprint(task));
        }
    }

    synchronized boolean tasksComplete(JsonNode snapshot) {
        check();
        validateSnapshot(snapshot);
        boolean complete = processingTask == null;
        Set<String> present = new HashSet<>();
        for (JsonNode task : snapshot.path("tasks")) {
            String id = task.path("id").asText();
            present.add(id);
            if (fingerprint(task).equals(baselineTasks.get(id))) continue;
            observedTasks.add(id);
            String status = task.path("status").asText();
            if (!terminal(status)) {
                complete = false;
            } else if (!"completed".equals(status)) {
                throw error("CHILD_FAILED", "Background task did not finish successfully: " + id);
            } else if (requiresResultProcessing(task, id) && !resultProcessed(task, id)) {
                complete = false;
            } else {
                settledTasks.add(id);
            }
        }
        // Qwen unregisters a finished foreground (synchronous) task from the
        // registry; only a task that already passed all checks may vanish.
        for (String observed : observedTasks) {
            if (!present.contains(observed) && !settledTasks.contains(observed)) {
                throw error("OBSERVATION_LOST", "A tracked background task disappeared from the registry");
            }
        }
        return complete;
    }

    /**
     * Only the root session's background notifications reach {@link #notificationEnd}:
     * a result routed to a child session is confirmed by that child's own completion.
     * A task belongs to a child when its registry record carries an explicit
     * {@code ownerAgentId} other than the task's own id.
     */
    private boolean requiresResultProcessing(JsonNode task, String id) {
        if (!(task.path("isBackgrounded").asBoolean() || !"agent".equals(task.path("kind").asText()))) {
            return false;
        }
        String owner = task.path("ownerAgentId").asText("");
        return owner.isBlank() || owner.equals(id);
    }

    private boolean resultProcessed(JsonNode task, String id) {
        String owner = task.path("ownerAgentId").asText(id);
        return processedTasks.containsKey(owner)
                && processedTasks.get(owner) >= task.path("endTime").asLong(task.path("startTime").asLong());
    }

    private void validateSnapshot(JsonNode snapshot) {
        if (!root.equals(snapshot.path("sessionId").asText()) || !snapshot.path("tasks").isArray()
                || snapshot.path("v").asInt() != 1) {
            throw error("OBSERVATION_LOST", "Invalid background task snapshot");
        }
        for (JsonNode task : snapshot.path("tasks")) {
            if (task.path("id").asText().isBlank() || task.path("status").asText().isBlank()) {
                throw error("OBSERVATION_LOST", "Incomplete background task snapshot");
            }
        }
    }

    private static String fingerprint(JsonNode task) {
        return task.path("startTime").asText() + ":" + task.path("endTime").asText() + ":" + task.path("status").asText();
    }

    private static boolean terminal(String status) {
        return Set.of("completed", "failed", "cancelled").contains(status);
    }

    synchronized void fail(RuntimeException error) {
        if (failure == null) failure = error;
        notifyAll();
    }

    synchronized void check() {
        if (failure != null) throw failure;
        if (System.nanoTime() >= deadline) throw error("TIMEOUT", "AI completion deadline exceeded");
    }

    synchronized Duration remaining() {
        check();
        return deadline == Long.MAX_VALUE ? null : Duration.ofNanos(deadline - System.nanoTime());
    }

    synchronized void awaitChange() {
        check();
        try {
            wait(Math.max(1, Math.min(200, deadline == Long.MAX_VALUE ? 200 : remaining().toMillis())));
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw error("CANCELLED", "AI completion wait interrupted");
        }
        check();
    }

    static AcpRuntimeException error(String suffix, String message) {
        String code = "ACP_COMPLETION_" + suffix;
        return new AcpRuntimeException(code, message);
    }
}
