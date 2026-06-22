package ru.hgd.sdlc.domain.execution;

public final class AuditEvent {
    public static final String RUN_STARTED = "run_started";
    public static final String RUN_CANCELLED = "run_cancelled";
    public static final String RUN_FAILED = "run_failed";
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

    private AuditEvent() {}
}
