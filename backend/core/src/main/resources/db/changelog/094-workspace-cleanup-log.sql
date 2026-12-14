--liquibase formatted sql
--changeset runtime:094-workspace-cleanup-log
CREATE TABLE run_workspace_cleanup_log (
    id UUID NOT NULL PRIMARY KEY,
    cleaned_at TIMESTAMP WITH TIME ZONE NOT NULL,
    run_id UUID NOT NULL,
    run_status VARCHAR(32) NOT NULL,
    size_bytes BIGINT NOT NULL,
    reason VARCHAR(16) NOT NULL,
    triggered_by VARCHAR(128) NOT NULL
);
CREATE INDEX idx_run_workspace_cleanup_log_cleaned_at ON run_workspace_cleanup_log (cleaned_at);
