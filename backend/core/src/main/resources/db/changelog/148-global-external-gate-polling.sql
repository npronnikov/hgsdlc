--liquibase formatted sql

--changeset hgd:148-global-external-gate-polling
UPDATE external_gate_execution
SET next_poll_at = CURRENT_TIMESTAMP
WHERE status = 'WAITING' AND completion_mode = 'POLLING'
  AND next_poll_at > CURRENT_TIMESTAMP;

ALTER TABLE external_gate_execution DROP COLUMN IF EXISTS poll_interval_seconds;
ALTER TABLE run_external_gate_binding DROP COLUMN IF EXISTS poll_interval_seconds;
ALTER TABLE external_adapter_config DROP COLUMN IF EXISTS poll_interval_seconds;
