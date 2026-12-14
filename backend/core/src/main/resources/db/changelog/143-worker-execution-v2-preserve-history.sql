--liquibase formatted sql

--changeset hgd:143-worker-execution-v2-preserve-history dbms:postgresql,h2 context:@worker-v2-schema
--preconditions onFail:MARK_RAN onError:HALT
--precondition-sql-check expectedResult:0 SELECT COUNT(*) FROM system_settings WHERE setting_key = '_internal.worker_execution_v2_cutover'
-- Old execution workspaces and processes have no registered owner. Close in-flight work and retain its records.
INSERT INTO audit_events (id, run_id, event_type, event_time, actor_type, payload_json)
SELECT gen_random_uuid(), id, 'run_cancelled', CURRENT_TIMESTAMP, 'SYSTEM',
    '{"from_status":"' || lower(status) || '","reason":"worker_v2_upgrade"}'
FROM runs
WHERE worker_id = '_internal.worker_v1_history'
    AND status IN ('CREATED', 'RUNNING', 'QUEUED', 'WAITING_GATE', 'HUMAN_TAKEOVER', 'WAITING_PUBLISH',
        'PUBLISH_FAILED', 'AWAITING_MERGE', 'WAITING_EXTERNAL_GATE', 'STOPPING');

UPDATE node_executions
SET status = 'CANCELLED', finished_at = CURRENT_TIMESTAMP, resource_version = resource_version + 1
WHERE status IN ('CREATED', 'RUNNING', 'WAITING_GATE', 'WAITING_EXTERNAL_GATE')
    AND run_id IN (SELECT id FROM runs WHERE worker_id = '_internal.worker_v1_history');

UPDATE gate_instances
SET status = 'CANCELLED', closed_at = CURRENT_TIMESTAMP, resource_version = resource_version + 1
WHERE closed_at IS NULL
    AND status IN ('AWAITING_INPUT', 'SUBMITTED', 'AWAITING_DECISION', 'AWAITING_ASSIGNEE_DECISION', 'REVIEW_IN_PROGRESS',
        'AWAITING_FINAL_ASSIGNEE_DECISION', 'TAKEOVER_IN_PROGRESS', 'FAILED_VALIDATION')
    AND run_id IN (SELECT id FROM runs WHERE worker_id = '_internal.worker_v1_history');

UPDATE external_gate_execution
SET status = 'CANCELLED', finished_at = CURRENT_TIMESTAMP, updated_at = CURRENT_TIMESTAMP,
    next_dispatch_at = NULL, next_poll_at = NULL, resource_version = resource_version + 1
WHERE status IN ('DISPATCH_PENDING', 'DISPATCHING', 'WAITING', 'RESOLVING', 'DELIVERY_UNKNOWN')
    AND run_id IN (SELECT id FROM runs WHERE worker_id = '_internal.worker_v1_history');

UPDATE run_schedules
SET last_run_status = 'cancelled'
WHERE last_run_id IN (SELECT id FROM runs WHERE worker_id = '_internal.worker_v1_history'
    AND status IN ('CREATED', 'RUNNING', 'QUEUED', 'WAITING_GATE', 'HUMAN_TAKEOVER', 'WAITING_PUBLISH',
        'PUBLISH_FAILED', 'AWAITING_MERGE', 'WAITING_EXTERNAL_GATE', 'STOPPING'));

UPDATE runs
SET status = 'CANCELLED', finished_at = CURRENT_TIMESTAMP, publish_status = 'SKIPPED',
    queued_at = NULL, queued_reason = NULL, queued_gate_id = NULL, resource_version = resource_version + 1
WHERE worker_id = '_internal.worker_v1_history'
    AND status IN ('CREATED', 'RUNNING', 'QUEUED', 'WAITING_GATE', 'HUMAN_TAKEOVER', 'WAITING_PUBLISH',
        'PUBLISH_FAILED', 'AWAITING_MERGE', 'WAITING_EXTERNAL_GATE', 'STOPPING');

UPDATE runs SET external_gate_retry_reserved_at = NULL, resource_version = resource_version + 1
WHERE worker_id = '_internal.worker_v1_history' AND external_gate_retry_reserved_at IS NOT NULL;

UPDATE benchmark_evaluations
SET status = 'INTERRUPTED', finished_at = CURRENT_TIMESTAMP
WHERE status = 'RUNNING' AND run_case_id IN (
    SELECT id FROM benchmark_run_cases WHERE worker_id = '_internal.worker_v1_history');

UPDATE benchmark_run_cases
SET status = 'CANCELLED', finished_at = CURRENT_TIMESTAMP, dispatch_token = NULL, dispatch_lease_until = NULL,
    error_code = 'WORKER_V2_UPGRADE', resource_version = resource_version + 1
WHERE worker_id = '_internal.worker_v1_history'
    AND status IN ('PENDING', 'PREPARING', 'RUNNING', 'ASSISTANCE_REQUIRED', 'EVIDENCE_PENDING', 'EVIDENCE_COLLECTING', 'JUDGING');

UPDATE benchmark_runs
SET status = 'CANCELLED', finished_at = CURRENT_TIMESTAMP, resource_version = resource_version + 1
WHERE status IN ('DRAFT', 'RUNNING') AND id IN (
    SELECT benchmark_run_id FROM benchmark_run_cases WHERE worker_id = '_internal.worker_v1_history');

-- Retain schedule definitions and their last-run links. Resume recomputes the next occurrence.
UPDATE run_schedules
SET status = 'PAUSED', queue_one_pending = FALSE, next_fire_at = NULL, pending_fire_at = NULL,
    updated_at = CURRENT_TIMESTAMP, resource_version = resource_version + 1
WHERE status = 'ACTIVE' OR queue_one_pending OR pending_fire_at IS NOT NULL;

UPDATE idempotency_keys SET response_status = 201
WHERE response_status IS NULL AND response_json IS NOT NULL
    AND scope IN ('runs.create', 'runs.project.create', 'runs.external.launch', 'runs.product-owner-profile.create');

-- Protect the retained history if the old maintenance command is invoked after this upgrade.
INSERT INTO system_settings (setting_key, setting_value, updated_at, updated_by)
VALUES ('_internal.worker_execution_v2_cutover', '1', CURRENT_TIMESTAMP, 'liquibase');
