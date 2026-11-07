--liquibase formatted sql
--changeset mcp:126-project-scope
ALTER TABLE mcp_server_settings ADD COLUMN project_id UUID REFERENCES projects(id) ON DELETE CASCADE;
DROP INDEX ux_mcp_server_settings_canonical_name;
CREATE UNIQUE INDEX ux_mcp_server_settings_project_name
    ON mcp_server_settings (project_id, canonical_name);
-- The global name is also checked in McpSettingsService. PostgreSQL additionally
-- enforces it for concurrent writers with the partial index below.
--changeset mcp:126-global-name dbms:postgresql
CREATE UNIQUE INDEX ux_mcp_server_settings_global_name
    ON mcp_server_settings (canonical_name) WHERE project_id IS NULL;
