-- liquibase formatted sql

-- changeset runtime:123-per-attempt-checkpoints
ALTER TABLE runs ADD COLUMN checkpoint_mode VARCHAR(32);
ALTER TABLE node_executions ADD COLUMN current_line BOOLEAN;
CREATE INDEX idx_node_executions_run_line_node_attempt
    ON node_executions(run_id, current_line, node_id, attempt_no);

-- changeset runtime:123-attempt-artifact-provenance
ALTER TABLE artifact_versions ADD COLUMN node_execution_id UUID;
ALTER TABLE artifact_versions ADD COLUMN identity_key VARCHAR(36) NOT NULL DEFAULT 'legacy';
ALTER TABLE artifact_versions DROP CONSTRAINT uq_artifact_versions_run_node_key;
ALTER TABLE artifact_versions ADD CONSTRAINT uq_artifact_versions_run_node_identity_key
    UNIQUE (run_id, node_id, artifact_key, identity_key);
CREATE INDEX idx_artifact_versions_run_execution
    ON artifact_versions(run_id, node_execution_id);
