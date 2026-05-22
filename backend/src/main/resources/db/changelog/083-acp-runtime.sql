--liquibase formatted sql

--changeset hgd:083-acp-runtime-runs
ALTER TABLE runs ADD COLUMN acp_process_status VARCHAR(32);
ALTER TABLE runs ADD COLUMN acp_process_started_at TIMESTAMP;
ALTER TABLE runs ADD COLUMN acp_process_last_seen_at TIMESTAMP;
ALTER TABLE runs ADD COLUMN acp_process_command TEXT;
ALTER TABLE runs ADD COLUMN acp_process_pid BIGINT;

--changeset hgd:083-acp-runtime-node-executions
ALTER TABLE node_executions ADD COLUMN effective_model VARCHAR(255);
ALTER TABLE node_executions ADD COLUMN requested_model VARCHAR(255);
