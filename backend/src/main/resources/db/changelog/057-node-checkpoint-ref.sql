-- liquibase formatted sql

-- changeset runtime:057-node-checkpoint-ref
ALTER TABLE node_executions
    ADD COLUMN IF NOT EXISTS checkpoint_ref VARCHAR(512);
