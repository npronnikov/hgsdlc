--liquibase formatted sql
-- changeset hgd:089-mcp-secret-history

DROP INDEX IF EXISTS ux_mcp_server_secrets_server_binding;
