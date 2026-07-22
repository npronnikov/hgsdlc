--liquibase formatted sql
--changeset hgd:086-runs-queued-order-index
CREATE INDEX IF NOT EXISTS idx_runs_status_created_at_id
    ON runs(status, created_at, id);
