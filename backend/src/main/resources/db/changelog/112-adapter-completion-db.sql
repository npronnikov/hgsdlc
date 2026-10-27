--liquibase formatted sql

--changeset project:112-adapter-completion-db
-- Completion-параметры адаптера переезжают из YAML в БД: это механизм
-- внешних гейтов (нужен ли результат и каким образом), а не специфика
-- Jenkins/GitLab. Режим по умолчанию polling; таймаут/интервал — секунды.
ALTER TABLE external_adapter_config ADD COLUMN completion_mode VARCHAR(16) NOT NULL DEFAULT 'POLLING';
ALTER TABLE external_adapter_config ADD COLUMN completion_timeout_seconds INT NOT NULL DEFAULT 2700;
ALTER TABLE external_adapter_config ADD COLUMN poll_interval_seconds INT NOT NULL DEFAULT 10;
ALTER TABLE external_adapter_config ADD CONSTRAINT ck_external_adapter_completion_mode
    CHECK (completion_mode IN ('POLLING', 'CALLBACK'));

-- Журнал результатов generic-колбеков внешних систем: POST
-- /api/external-gates/callback/{runId}/{gateId} c {status, details}.
ALTER TABLE external_gate_execution ADD COLUMN callback_url VARCHAR(512);

CREATE TABLE external_gate_callback (
    id UUID PRIMARY KEY,
    run_id UUID NOT NULL REFERENCES runs(id) ON DELETE CASCADE,
    execution_id UUID NOT NULL REFERENCES external_gate_execution(id) ON DELETE CASCADE,
    status VARCHAR(64) NOT NULL,
    details_json TEXT,
    dedupe_key VARCHAR(200),
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    CONSTRAINT uq_external_gate_callback_dedupe UNIQUE (execution_id, dedupe_key)
);
CREATE INDEX idx_external_gate_callback_run ON external_gate_callback (run_id);
