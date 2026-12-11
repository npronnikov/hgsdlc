--liquibase formatted sql
--changeset hgd:131-run-purge-audit
CREATE TABLE run_purge_audit (
    id UUID PRIMARY KEY,
    actor VARCHAR(128) NOT NULL,
    included_benchmark_runs BOOLEAN NOT NULL,
    run_uuids_json TEXT NOT NULL,
    purged_at TIMESTAMP WITH TIME ZONE NOT NULL
);
CREATE INDEX idx_run_purge_audit_at ON run_purge_audit(purged_at);
