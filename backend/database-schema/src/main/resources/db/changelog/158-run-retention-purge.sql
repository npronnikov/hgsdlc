--liquibase formatted sql
--changeset hgd:158-run-retention-purge dbms:postgresql,h2 context:!legacy-fixture
ALTER TABLE run_purge_audit ADD COLUMN scheduler_invocation_id UUID;
CREATE INDEX idx_run_purge_audit_invocation ON run_purge_audit(scheduler_invocation_id);

ALTER TABLE run_workspace_cleanup_log ADD COLUMN worker_id VARCHAR(160);
UPDATE run_workspace_cleanup_log SET worker_id = (
    SELECT runs.worker_id FROM runs WHERE runs.id = run_workspace_cleanup_log.run_id
);

ALTER TABLE workspace_cleanup_jobs ADD COLUMN enqueued_at TIMESTAMP WITH TIME ZONE;
ALTER TABLE workspace_cleanup_jobs ALTER COLUMN enqueued_at SET DEFAULT CURRENT_TIMESTAMP;
