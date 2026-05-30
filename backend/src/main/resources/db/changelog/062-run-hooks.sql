--liquibase formatted sql

--changeset hgd:062-run-hooks
CREATE TABLE run_outbound_hook (
    id UUID PRIMARY KEY,
    run_id UUID NOT NULL,
    hook_id UUID NOT NULL,
    CONSTRAINT fk_run_outbound_hook_run FOREIGN KEY (run_id) REFERENCES runs(id) ON DELETE CASCADE,
    CONSTRAINT fk_run_outbound_hook_hook FOREIGN KEY (hook_id) REFERENCES outbound_hook(id) ON DELETE CASCADE
);

CREATE INDEX idx_run_outbound_hook_run ON run_outbound_hook(run_id);
CREATE INDEX idx_run_outbound_hook_hook ON run_outbound_hook(hook_id);

CREATE TABLE run_inbound_hook (
    id UUID PRIMARY KEY,
    run_id UUID NOT NULL,
    hook_id UUID NOT NULL,
    status VARCHAR(128),
    hook_value TEXT,
    payload_json TEXT,
    external_url VARCHAR(2048),
    finished_at TIMESTAMP,
    updated_at TIMESTAMP NOT NULL,
    CONSTRAINT fk_run_inbound_hook_run FOREIGN KEY (run_id) REFERENCES runs(id) ON DELETE CASCADE,
    CONSTRAINT fk_run_inbound_hook_hook FOREIGN KEY (hook_id) REFERENCES inbound_hook(id) ON DELETE CASCADE,
    CONSTRAINT uq_run_inbound_hook UNIQUE (run_id, hook_id)
);

CREATE INDEX idx_run_inbound_hook_run ON run_inbound_hook(run_id);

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

ALTER TABLE run_schedules ADD COLUMN outbound_hooks_json TEXT;
