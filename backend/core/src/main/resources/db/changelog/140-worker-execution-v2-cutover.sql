--liquibase formatted sql

--changeset hgd:140-worker-execution-v2-cutover-postgresql dbms:postgresql context:@worker-v2-cutover runInTransaction:true splitStatements:false
DO $cutover$
BEGIN
    LOCK TABLE "system_settings" IN SHARE ROW EXCLUSIVE MODE;
    IF EXISTS (SELECT 1 FROM "system_settings" WHERE setting_key = '_internal.worker_execution_v2_cutover') THEN
        RETURN;
    END IF;

    UPDATE "run_schedules"
    SET status = 'PAUSED',
        queue_one_pending = FALSE,
        last_run_id = NULL,
        last_run_status = NULL,
        last_fire_at = NULL,
        next_fire_at = NULL,
        last_launch_error_code = NULL,
        last_launch_error_message = NULL;

    UPDATE "projects" SET last_run_id = NULL WHERE last_run_id IS NOT NULL;

    TRUNCATE TABLE
        "artifact_versions",
        "assistant_chat_messages",
        "assistant_conversations",
        "assistant_proposals",
        "audit_events",
        "benchmark_basket_cases",
        "benchmark_case_evidence",
        "benchmark_comparison_snapshots",
        "benchmark_evaluations",
        "benchmark_judge_configs",
        "benchmark_process_metrics",
        "benchmark_recommendations",
        "benchmark_run_cases",
        "benchmark_runs",
        "benchmark_user_decisions",
        "debug_continuations",
        "external_gate_callback",
        "external_gate_exchange",
        "external_gate_execution",
        "failure_snapshot_operations",
        "gate_conversation_link",
        "gate_instances",
        "gate_review_comments",
        "gate_review_cycles",
        "gate_review_replies",
        "gate_review_slots",
        "idempotency_keys",
        "node_executions",
        "outbound_hook_record",
        "run_external_gate_binding",
        "run_outbound_hook",
        "run_purge_audit",
        "run_repositories",
        "run_workspace_cleanup_log",
        "runs",
        "server_metric_samples"
    RESTRICT;

    INSERT INTO "system_settings" (setting_key, setting_value, updated_at, updated_by)
    VALUES ('_internal.worker_execution_v2_cutover', '1', CURRENT_TIMESTAMP, 'liquibase');
END;
$cutover$;

--changeset hgd:140-worker-execution-v2-cutover-h2 dbms:h2 context:@worker-v2-cutover runInTransaction:true
--preconditions onFail:MARK_RAN onError:HALT
--precondition-sql-check expectedResult:0 SELECT COUNT(*) FROM "SYSTEM_SETTINGS" WHERE setting_key = '_internal.worker_execution_v2_cutover'
UPDATE "RUN_SCHEDULES"
SET status = 'PAUSED',
    queue_one_pending = FALSE,
    last_run_id = NULL,
    last_run_status = NULL,
    last_fire_at = NULL,
    next_fire_at = NULL,
    last_launch_error_code = NULL,
    last_launch_error_message = NULL;

UPDATE "PROJECTS" SET last_run_id = NULL WHERE last_run_id IS NOT NULL;

-- Break the two nullable FK cycles before deleting dependants.
UPDATE "BENCHMARK_RUNS" SET judge_config_id = NULL;
UPDATE "EXTERNAL_GATE_EXECUTION" SET terminal_exchange_id = NULL;

DELETE FROM "ARTIFACT_VERSIONS";
DELETE FROM "ASSISTANT_CHAT_MESSAGES";
DELETE FROM "ASSISTANT_PROPOSALS";
DELETE FROM "ASSISTANT_CONVERSATIONS";
DELETE FROM "AUDIT_EVENTS";
DELETE FROM "BENCHMARK_BASKET_CASES";
DELETE FROM "BENCHMARK_CASE_EVIDENCE";
DELETE FROM "BENCHMARK_EVALUATIONS";
DELETE FROM "BENCHMARK_JUDGE_CONFIGS";
DELETE FROM "BENCHMARK_PROCESS_METRICS";
DELETE FROM "BENCHMARK_RUN_CASES";
DELETE FROM "BENCHMARK_USER_DECISIONS";
DELETE FROM "BENCHMARK_RECOMMENDATIONS";
DELETE FROM "BENCHMARK_COMPARISON_SNAPSHOTS";
DELETE FROM "BENCHMARK_RUNS";
DELETE FROM "DEBUG_CONTINUATIONS";
DELETE FROM "EXTERNAL_GATE_CALLBACK";
DELETE FROM "EXTERNAL_GATE_EXCHANGE";
DELETE FROM "EXTERNAL_GATE_EXECUTION";
DELETE FROM "FAILURE_SNAPSHOT_OPERATIONS";
DELETE FROM "GATE_CONVERSATION_LINK";
DELETE FROM "GATE_REVIEW_REPLIES";
DELETE FROM "GATE_REVIEW_COMMENTS";
DELETE FROM "GATE_REVIEW_SLOTS";
DELETE FROM "GATE_REVIEW_CYCLES";
DELETE FROM "GATE_INSTANCES";
DELETE FROM "IDEMPOTENCY_KEYS";
DELETE FROM "NODE_EXECUTIONS";
DELETE FROM "OUTBOUND_HOOK_RECORD";
DELETE FROM "RUN_EXTERNAL_GATE_BINDING";
DELETE FROM "RUN_OUTBOUND_HOOK";
DELETE FROM "RUN_PURGE_AUDIT";
DELETE FROM "RUN_REPOSITORIES";
DELETE FROM "RUN_WORKSPACE_CLEANUP_LOG";
DELETE FROM "RUNS";
DELETE FROM "SERVER_METRIC_SAMPLES";

INSERT INTO "SYSTEM_SETTINGS" (setting_key, setting_value, updated_at, updated_by)
VALUES ('_internal.worker_execution_v2_cutover', '1', CURRENT_TIMESTAMP, 'liquibase');
