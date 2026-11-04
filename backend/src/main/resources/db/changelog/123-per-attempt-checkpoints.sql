-- liquibase formatted sql

-- changeset runtime:123-per-attempt-checkpoints
ALTER TABLE runs ADD COLUMN checkpoint_mode VARCHAR(32);
ALTER TABLE node_executions ADD COLUMN current_line BOOLEAN;
CREATE INDEX idx_node_executions_run_line_node_attempt
    ON node_executions(run_id, current_line, node_id, attempt_no);
