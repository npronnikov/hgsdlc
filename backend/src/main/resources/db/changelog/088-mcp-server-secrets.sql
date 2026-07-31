--liquibase formatted sql
-- changeset hgd:088-mcp-server-secrets

CREATE TABLE IF NOT EXISTS mcp_server_secrets (
    id UUID PRIMARY KEY,
    server_id UUID NOT NULL,
    binding_key VARCHAR(512) NOT NULL,
    secret_value TEXT NOT NULL,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    updated_at TIMESTAMP WITH TIME ZONE NOT NULL,
    CONSTRAINT fk_mcp_server_secrets_server
        FOREIGN KEY (server_id) REFERENCES mcp_server_settings (id)
        ON DELETE CASCADE
);

CREATE UNIQUE INDEX IF NOT EXISTS ux_mcp_server_secrets_server_binding
    ON mcp_server_secrets (server_id, binding_key);
