-- liquibase formatted sql

-- changeset hgd:056-api-key-allowed-projects
TRUNCATE TABLE api_key_allowed_flows;

ALTER TABLE api_key_allowed_flows RENAME TO api_key_allowed_projects;

ALTER TABLE api_key_allowed_projects RENAME COLUMN flow_id TO project_id;
