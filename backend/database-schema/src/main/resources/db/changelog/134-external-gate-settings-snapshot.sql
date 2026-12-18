--liquibase formatted sql

--changeset codex:134-external-gate-settings-snapshot
ALTER TABLE run_external_gate_binding ADD COLUMN completion_mode VARCHAR(16);
ALTER TABLE run_external_gate_binding ADD COLUMN completion_timeout_seconds INTEGER;
ALTER TABLE run_external_gate_binding ADD COLUMN poll_interval_seconds INTEGER;
ALTER TABLE external_gate_execution ADD COLUMN poll_interval_seconds INTEGER;

--rollback ALTER TABLE external_gate_execution DROP COLUMN poll_interval_seconds;
--rollback ALTER TABLE run_external_gate_binding DROP COLUMN poll_interval_seconds;
--rollback ALTER TABLE run_external_gate_binding DROP COLUMN completion_timeout_seconds;
--rollback ALTER TABLE run_external_gate_binding DROP COLUMN completion_mode;
