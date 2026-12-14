--liquibase formatted sql
--changeset hgd:050-runtime-debug-runs-index
CREATE INDEX IF NOT EXISTS idx_runs_flow_debug_created_at
    ON runs(flow_canonical_name, debug_mode, created_at DESC);
