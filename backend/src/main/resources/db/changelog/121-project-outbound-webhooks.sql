--liquibase formatted sql
--changeset project:121-project-outbound-webhooks
-- Old global hooks and their delivery history have no project owner. Discard them.
DROP TABLE outbound_hook_record;
DROP TABLE run_outbound_hook;
DROP TABLE outbound_hook;
DELETE FROM system_settings WHERE setting_key = 'webhooks.outbound.enabled';

ALTER TABLE projects ADD COLUMN outbound_webhooks_enabled BOOLEAN NOT NULL DEFAULT FALSE;

CREATE TABLE outbound_hook (
    id UUID PRIMARY KEY,
    project_id UUID NOT NULL REFERENCES projects(id) ON DELETE CASCADE,
    name VARCHAR(128) NOT NULL,
    display_name VARCHAR(255) NOT NULL,
    url VARCHAR(2048) NOT NULL,
    method VARCHAR(16) NOT NULL,
    event VARCHAR(64) NOT NULL,
    header_name VARCHAR(128) NOT NULL DEFAULT 'Authorization',
    token VARCHAR(2048),
    created_at TIMESTAMP NOT NULL,
    CONSTRAINT uq_outbound_hook_project_name UNIQUE (project_id, name),
    CONSTRAINT chk_outbound_hook_method CHECK (method IN ('POST', 'GET', 'PUT'))
);
CREATE INDEX idx_outbound_hook_project_event ON outbound_hook(project_id, event);

-- Keep the legacy read path for launch parameters; new run bindings are not created.
CREATE TABLE run_outbound_hook (
    id UUID PRIMARY KEY,
    run_id UUID NOT NULL,
    hook_id UUID NOT NULL,
    CONSTRAINT fk_run_outbound_hook_run FOREIGN KEY (run_id) REFERENCES runs(id) ON DELETE CASCADE,
    CONSTRAINT fk_run_outbound_hook_hook FOREIGN KEY (hook_id) REFERENCES outbound_hook(id) ON DELETE CASCADE
);
CREATE INDEX idx_run_outbound_hook_run ON run_outbound_hook(run_id);
CREATE INDEX idx_run_outbound_hook_hook ON run_outbound_hook(hook_id);

CREATE TABLE outbound_hook_record (
    id UUID PRIMARY KEY,
    run_id UUID NOT NULL,
    hook_id UUID NOT NULL,
    event VARCHAR(64) NOT NULL,
    payload_json TEXT NOT NULL,
    http_status INT,
    error TEXT,
    fired_at TIMESTAMP NOT NULL,
    CONSTRAINT fk_outbound_hook_record_run FOREIGN KEY (run_id) REFERENCES runs(id) ON DELETE CASCADE,
    CONSTRAINT fk_outbound_hook_record_hook FOREIGN KEY (hook_id) REFERENCES outbound_hook(id) ON DELETE CASCADE
);
CREATE INDEX idx_outbound_hook_record_run_fired ON outbound_hook_record(run_id, fired_at DESC);
