--liquibase formatted sql

--changeset project:114-failure-snapshots
CREATE TABLE failure_snapshot_operations (
    id UUID PRIMARY KEY,
    run_id UUID NOT NULL REFERENCES runs(id) ON DELETE CASCADE,
    request_key VARCHAR(128) NOT NULL,
    branch_name VARCHAR(255) NOT NULL,
    requested_by VARCHAR(255) NOT NULL,
    status VARCHAR(24) NOT NULL,
    repository_states_json TEXT NOT NULL,
    has_unresolved_local_snapshot BOOLEAN NOT NULL DEFAULT TRUE,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    updated_at TIMESTAMP WITH TIME ZONE NOT NULL,
    resource_version BIGINT NOT NULL DEFAULT 0,
    CONSTRAINT uq_failure_snapshot_operations_run_request UNIQUE (run_id, request_key)
);

CREATE INDEX idx_failure_snapshot_operations_run_created
    ON failure_snapshot_operations (run_id, created_at DESC);
CREATE INDEX idx_failure_snapshot_operations_run_unresolved
    ON failure_snapshot_operations (run_id, has_unresolved_local_snapshot);
