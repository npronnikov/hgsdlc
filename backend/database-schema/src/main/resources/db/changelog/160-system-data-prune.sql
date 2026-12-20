--liquibase formatted sql

--changeset hgd:160-retire-system-data-prune-schedules dbms:postgresql,h2
DELETE FROM scheduled_tasks
WHERE task_name IN ('worker-metric-prune', 'idempotency-prune', 'scheduler-history-prune');

UPDATE scheduler_job_executions
SET advanced_at = CURRENT_TIMESTAMP
WHERE job_name IN ('worker-metric-prune', 'idempotency-prune', 'scheduler-history-prune')
    AND state IN ('SUCCEEDED', 'DEFERRED', 'FAILED') AND advanced_at IS NULL;

UPDATE scheduler_job_executions
SET state = 'DEFERRED', result_code = 'JOB_RETIRED',
    result_summary = '{"processed":0,"created":0,"skipped":0,"failed":0}',
    finished_at = CURRENT_TIMESTAMP, advanced_at = CURRENT_TIMESTAMP, lease_expires_at = NULL
WHERE job_name IN ('worker-metric-prune', 'idempotency-prune', 'scheduler-history-prune')
    AND state IN ('PENDING', 'RUNNING');
