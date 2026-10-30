--liquibase formatted sql

--changeset project:115-external-adapter-project-scope
-- Предрелизные данные не имеют однозначного проекта в команде.
DELETE FROM external_gate_execution;
DELETE FROM run_external_gate_binding;
DELETE FROM external_adapter_config;
DELETE FROM external_gate_secrets;

DROP INDEX idx_external_adapter_team_type;
ALTER TABLE external_adapter_config DROP CONSTRAINT uq_external_adapter_name;
ALTER TABLE external_adapter_config ADD COLUMN project_id UUID NOT NULL REFERENCES projects(id);
ALTER TABLE external_adapter_config DROP COLUMN team_id;
ALTER TABLE external_adapter_config ADD CONSTRAINT uq_external_adapter_name
    UNIQUE (project_id, provider_type, display_name);
CREATE INDEX idx_external_adapter_project_type
    ON external_adapter_config (project_id, provider_type, status);

ALTER TABLE run_schedules ADD COLUMN external_gate_bindings_json TEXT;
ALTER TABLE run_schedules ADD COLUMN last_launch_error_code VARCHAR(64);
