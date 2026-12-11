--liquibase formatted sql
-- changeset hgd:087-mcp-settings

CREATE TABLE IF NOT EXISTS mcp_server_settings (
    id UUID PRIMARY KEY,
    canonical_name VARCHAR(255) NOT NULL,
    description TEXT,
    enabled BOOLEAN NOT NULL DEFAULT TRUE,
    transport VARCHAR(16) NOT NULL,
    config_json TEXT NOT NULL,
    required_env_json TEXT NOT NULL,
    created_by VARCHAR(255),
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    updated_by VARCHAR(255),
    updated_at TIMESTAMP WITH TIME ZONE NOT NULL,
    resource_version BIGINT NOT NULL DEFAULT 0
);

CREATE UNIQUE INDEX IF NOT EXISTS ux_mcp_server_settings_canonical_name
    ON mcp_server_settings (canonical_name);

ALTER TABLE runs
    ADD COLUMN IF NOT EXISTS mcp_snapshot_json TEXT;
