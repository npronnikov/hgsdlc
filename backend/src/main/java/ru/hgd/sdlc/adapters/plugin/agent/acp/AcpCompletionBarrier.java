package ru.hgd.sdlc.adapters.plugin.agent.acp;

import com.fasterxml.jackson.databind.JsonNode;
import ru.hgd.sdlc.application.execution.exception.AcpRuntimeException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Duration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/** Attempt-scoped activity, updated by the RPC reader; waiting happens on the caller. */
final class AcpCompletionBarrier {

    private static final Logger log = LoggerFactory.getLogger(AcpCompletionBarrier.class);

    /**
     * How long the parent agent has to consume the result of a helper that ended as
     * {@code failed} or {@code cancelled}. A killed background shell may never produce a
     * notification turn, so the wait for it cannot be open-ended.
     */
    static final long FAILED_RESULT_GRACE_MILLIS = 30_000;

    private final String root;
    private final long deadline;
    private final long failedResultGraceMillis;
    private final long failedResultGraceNanos;
    private final Map<String, String> parents = new HashMap<>();
    private final Map<String, JsonNode> states = new HashMap<>();
    private final Map<String, String> baselineTasks = new HashMap<>();
    private final Map<String, Long> processedTasks = new HashMap<>();
    private final Map<String, FailedResultGrace> failedResultGraces = new HashMap<>();
    /** id → последний наблюдённый запуск (fingerprint); id → запуск, прошедший проверки. */
    private final Map<String, String> observedTasks = new HashMap<>();
    private final Map<String, String> settledTasks = new HashMap<>();
    private String processingTask;
    private RuntimeException failure;
    private long workRevision;
    private long finalizedRevision;

    AcpCompletionBarrier(String root, Duration timeout) {
        this(root, timeout, FAILED_RESULT_GRACE_MILLIS);
    }

    AcpCompletionBarrier(String root, Duration timeout, long failedResultGraceMillis) {
        this.root = root;
        deadline = timeout == null ? Long.MAX_VALUE : System.nanoTime() + timeout.toNanos();
        this.failedResultGraceMillis = Math.max(0, failedResultGraceMillis);
        this.failedResultGraceNanos = java.util.concurrent.TimeUnit.MILLISECONDS.toNanos(this.failedResultGraceMillis);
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
            String fingerprint = fingerprint(task);
            if (fingerprint.equals(baselineTasks.get(id))) continue;
            observedTasks.put(id, fingerprint);
            String status = task.path("status").asText();
            if (!terminal(status)) {
                complete = false;
            } else if (!"completed".equals(status)) {
                // A failed or cancelled helper is finished work, not a failed attempt: the parent
                // agent receives its result and decides whether it matters (e.g. it stops its own
                // poller). As with a completed task the result must reach the parent, but a
                // notification is not guaranteed for a killed task, so that wait is bounded.
                settledTasks.put(id, fingerprint);
                if (requiresResultProcessing(task, id)) {
                    FailedResultGrace grace = failedResultGrace(task, id);
                    if (failedResultConsumed(grace)) {
                        // consumed: nothing to wait for
                    } else if (System.nanoTime() - grace.seenNanos >= failedResultGraceNanos) {
                        warnUnconsumed(grace, id, "grace of {}ms expired");
                    } else {
                        complete = false;
                    }
                }
            } else if (requiresResultProcessing(task, id) && !resultProcessed(task, id)) {
                complete = false;
            } else {
                settledTasks.put(id, fingerprint);
            }
        }
        // Qwen unregisters a finished task from the registry; only the launch that was last
        // observed — and already passed all checks — may vanish.
        for (Map.Entry<String, String> observed : observedTasks.entrySet()) {
            String id = observed.getKey();
            if (present.contains(id)) {
                continue;
            }
            if (!observed.getValue().equals(settledTasks.get(id))) {
                // the last observed launch never settled: a relaunched task vanished mid-flight
                throw error("OBSERVATION_LOST", "A tracked background task disappeared from the registry");
            }
            // a failed task unregistered before its grace window expired: the window closed
            // by unregistration, not by time — the trace must still be left, unless the
            // parent already consumed the result
            FailedResultGrace grace = failedResultGraces.get(id);
            if (grace != null && observed.getValue().equals(grace.fingerprint)
                    && !failedResultConsumed(grace)) {
                warnUnconsumed(grace, id, "unregistered before the {}ms grace expired");
            }
        }
        return complete;
    }

    private void warnUnconsumed(FailedResultGrace grace, String id, String reason) {
        if (grace.warned) {
            return;
        }
        grace.warned = true;
        log.warn("acp_failed_task_result_unconsumed sessionId={} taskId={}: " + reason
                        + ", completing without the parent consuming the failed result",
                root, id, failedResultGraceMillis);
    }

    /**
     * Only the root session's background notifications reach {@link #notificationEnd}:
     * a result routed to a child session is confirmed by that child's own completion.
     * A task belongs to a child when its registry record carries an explicit
     * {@code ownerAgentId} other than the task's own id.
     */
    private boolean requiresResultProcessing(JsonNode task, String id) {
        if (!(task.path("isBackgrounded").asBoolean() || !"agent".equals(task.path("kind").asText()))) {
            // Only agent-kind registry entries carry isBackgrounded (Qwen 0.21.1 serializer):
            // a synchronous subagent is consumed inline by the parent. Shell and monitor
            // entries are background work — their result arrives with a notification turn,
            // with or without the field — so only the owner check can exempt them.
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

    /**
     * The grace window of a failed result runs on the monotonic clock, like the overall
     * deadline: a backward wall-clock step (NTP correction, VM pause) must not extend it.
     * The window restarts when the same task id is relaunched — the relaunch identity is
     * the task fingerprint (startTime:endTime:status), the same notion the baseline uses,
     * so a repeated failure of a relaunched helper gets a full window again even when the
     * registry record omits endTime.
     */
    private FailedResultGrace failedResultGrace(JsonNode task, String id) {
        String fingerprint = fingerprint(task);
        FailedResultGrace grace = failedResultGraces.get(id);
        if (grace == null || !grace.fingerprint.equals(fingerprint)) {
            grace = new FailedResultGrace(fingerprint,
                    task.path("ownerAgentId").asText(id),
                    task.path("endTime").asLong(task.path("startTime").asLong()));
            failedResultGraces.put(id, grace);
        }
        return grace;
    }

    /** Результат этого сбоя потреблён родителем: владельцу доставлено не раньше конца задачи. */
    private boolean failedResultConsumed(FailedResultGrace grace) {
        return processedTasks.containsKey(grace.owner)
                && processedTasks.get(grace.owner) >= grace.endTime;
    }

    /** Grace-окно непотреблённого сбоя: запуск, владелец/конец и штамп старта. */
    private static final class FailedResultGrace {
        final String fingerprint;
        final String owner;
        final long endTime;
        final long seenNanos = System.nanoTime();
        boolean warned;

        FailedResultGrace(String fingerprint, String owner, long endTime) {
            this.fingerprint = fingerprint;
            this.owner = owner;
            this.endTime = endTime;
        }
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
