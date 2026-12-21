package ru.hgd.sdlc.application.scheduling;

import java.util.Arrays;
import java.util.EnumSet;

/** Stable job identifiers and ownership, shared by Scheduler and invocation receivers. */
public enum SchedulerJobName {
    RUN_SCHEDULE_DISPATCH("run-schedule-dispatch", Scope.GLOBAL),
    PR_QUEUE("pr-queue", Scope.WORKER),
    CATALOG_PR_QUEUE("catalog-pr-queue", Scope.GLOBAL),
    BENCHMARK_DISPATCH("benchmark-dispatch", Scope.WORKER),
    BENCHMARK_EVIDENCE("benchmark-evidence", Scope.WORKER),
    BENCHMARK_JUDGE("benchmark-judge", Scope.WORKER),
    BENCHMARK_REPORT("benchmark-report", Scope.GLOBAL),
    WORKER_EXTERNAL_GATE_POLL("worker-external-gate-poll", Scope.WORKER),
    ASSISTANT_CHAT_EXPIRY("assistant-chat-expiry", Scope.GLOBAL),
    WORKER_METRIC_PRUNE("worker-metric-prune", Scope.GLOBAL, false),
    IDEMPOTENCY_PRUNE("idempotency-prune", Scope.GLOBAL, false),
    SYSTEM_DATA_PRUNE("system-data-prune", Scope.GLOBAL),
    USER_ACTIVITY_CLEANUP("user-activity-cleanup", Scope.GLOBAL),
    USER_ACTIVITY_INTEGRITY_CHECK("user-activity-integrity-check", Scope.GLOBAL),
    RUN_RETENTION_PURGE("run-retention-purge", Scope.GLOBAL),
    NOTIFICATION_DELIVERY("notification-delivery", Scope.GLOBAL),
    SCHEDULER_WORKER_SYNC("scheduler-worker-sync", Scope.GLOBAL),
    SCHEDULER_HISTORY_PRUNE("scheduler-history-prune", Scope.GLOBAL, false);

    public static final String GLOBAL_INSTANCE = "global";
    public static final String WORKER_PREFIX = "worker:";

    private final String id;
    private final Scope scope;
    private final boolean schedulable;

    SchedulerJobName(String id, Scope scope) {
        this(id, scope, true);
    }

    SchedulerJobName(String id, Scope scope, boolean schedulable) {
        this.id = id;
        this.scope = scope;
        this.schedulable = schedulable;
    }

    public boolean schedulable() {
        return schedulable;
    }

    public static EnumSet<SchedulerJobName> schedulableJobs() {
        var jobs = EnumSet.allOf(SchedulerJobName.class);
        jobs.removeIf(job -> !job.schedulable());
        return jobs;
    }

    public String id() {
        return id;
    }

    public Scope scope() {
        return scope;
    }

    public static SchedulerJobName of(String id) {
        return Arrays.stream(values()).filter(job -> job.id.equals(id)).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Unknown scheduled job: " + id));
    }

    public String instanceId(String workerId) {
        if (scope == Scope.GLOBAL) {
            if (workerId != null) {
                throw new IllegalArgumentException("Global job must not have a worker target");
            }
            return GLOBAL_INSTANCE;
        }
        if (workerId == null || workerId.isBlank() || workerId.length() > 160) {
            throw new IllegalArgumentException("Worker job requires a valid worker ID");
        }
        return WORKER_PREFIX + workerId;
    }

    public enum Scope { GLOBAL, WORKER }
}
