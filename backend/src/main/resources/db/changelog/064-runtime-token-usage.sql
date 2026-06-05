-- liquibase formatted sql

-- changeset runtime:064
ALTER TABLE node_executions ADD COLUMN token_usage_json TEXT;

-- changeset runtime:065
ALTER TABLE runs ADD COLUMN token_usage_json TEXT;
