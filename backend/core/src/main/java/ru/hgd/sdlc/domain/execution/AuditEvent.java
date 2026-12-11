package ru.hgd.sdlc.domain.execution;

public final class AuditEvent {
    public static final String RUN_STARTED = "run_started";
    public static final String RUN_QUEUED = "run_queued";
    public static final String RUN_RESUMED = "run_resumed";
    public static final String RUN_STOP_REQUESTED = "run_stop_requested";
    public static final String RUN_CANCELLED = "run_cancelled";
    public static final String RUN_FAILED = "run_failed";
    public static final String RUN_CRASHED = "run_crashed";
    public static final String RUN_CRASH_RECOVERY_REQUESTED = "run_crash_recovery_requested";
    public static final String RUN_COMPLETED = "run_completed";
    public static final String RUN_RECOVERED = "run_recovered";
    public static final String NODE_VALIDATION_FAILED = "node_validation_failed";
    public static final String NODE_VALIDATION_IGNORED = "node_validation_ignored";
    public static final String NODE_EXECUTION_FAILED = "node_execution_failed";
    public static final String NODE_AUTO_RETRY_EXHAUSTED = "node_auto_retry_exhausted";
    public static final String NODE_AUTO_RETRY_SCHEDULED = "node_auto_retry_scheduled";
    public static final String GATE_INPUT_SUBMITTED = "gate_input_submitted";
    public static final String GATE_APPROVED = "gate_approved";
    public static final String GATE_REWORK_REQUESTED = "gate_rework_requested";
    public static final String HUMAN_TAKEOVER_STARTED = "human_takeover_started";
    public static final String HUMAN_TAKEOVER_CONTINUE_REQUESTED = "human_takeover_continue_requested";
    public static final String HUMAN_TAKEOVER_COMPLETED = "human_takeover_completed";
    public static final String HUMAN_TAKEOVER_VALIDATION_FAILED = "human_takeover_validation_failed";
    public static final String HUMAN_TAKEOVER_FETCH_FAILED = "human_takeover_fetch_failed";

    private AuditEvent() {}
}
