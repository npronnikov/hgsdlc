-- liquibase formatted sql

-- changeset runtime:053-revisit-checkpoint-fields
ALTER TABLE node_executions
    DROP COLUMN IF EXISTS checkpoint_enabled;

ALTER TABLE node_executions
    RENAME COLUMN checkpoint_commit_sha TO pre_attempt_sha;

ALTER TABLE node_executions
    RENAME COLUMN checkpoint_created_at TO pre_attempt_created_at;
