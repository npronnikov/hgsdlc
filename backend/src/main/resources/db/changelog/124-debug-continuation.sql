-- liquibase formatted sql

-- changeset runtime:124-debug-flow-baseline
ALTER TABLE runs ADD COLUMN debug_flow_baseline_json TEXT;

-- changeset runtime:124-debug-continuation-epoch
ALTER TABLE runs ADD COLUMN debug_continuation_epoch BIGINT NOT NULL DEFAULT 0;
ALTER TABLE runs ADD COLUMN debug_new_session_pending BOOLEAN NOT NULL DEFAULT FALSE;

-- changeset runtime:124-debug-continuation-intents
CREATE TABLE debug_continuations (
    id UUID PRIMARY KEY,
    run_id UUID NOT NULL REFERENCES runs(id) ON DELETE CASCADE,
    request_key VARCHAR(128) NOT NULL,
    checkpoint_node_execution_id UUID NOT NULL,
    draft_resource_version BIGINT NOT NULL,
    frozen_payload_json TEXT NOT NULL,
    failure_code VARCHAR(64),
    status VARCHAR(24) NOT NULL,
    created_at TIMESTAMP NOT NULL,
    updated_at TIMESTAMP NOT NULL,
    resource_version BIGINT NOT NULL DEFAULT 0,
    CONSTRAINT uq_debug_continuations_run_key UNIQUE (run_id, request_key),
    CONSTRAINT ck_debug_continuations_status CHECK (status IN ('PREPARED', 'RESTORING', 'NEEDS_RESTORE', 'COMMITTED'))
);
CREATE INDEX idx_debug_continuations_run_created ON debug_continuations(run_id, created_at);

-- changeset runtime:124-external-gate-continuation-epoch
ALTER TABLE external_gate_execution ADD COLUMN debug_continuation_epoch BIGINT NOT NULL DEFAULT 0;
