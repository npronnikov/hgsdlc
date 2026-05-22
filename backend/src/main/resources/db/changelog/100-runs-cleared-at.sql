--liquibase formatted sql
--changeset hgd:100-runs-cleared-at
CREATE INDEX idx_run_workspace_cleanup_log_run_id ON run_workspace_cleanup_log (run_id);

ALTER TABLE runs ADD COLUMN cleared_at TIMESTAMP WITH TIME ZONE;

UPDATE runs SET cleared_at = (
    SELECT MAX(l.cleaned_at) FROM run_workspace_cleanup_log l WHERE l.run_id = runs.id
) WHERE EXISTS (SELECT 1 FROM run_workspace_cleanup_log l WHERE l.run_id = runs.id);
