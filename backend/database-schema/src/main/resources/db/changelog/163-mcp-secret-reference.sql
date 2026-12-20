--liquibase formatted sql

--changeset hgd:163-mcp-secret-reference dbms:postgresql,h2
ALTER TABLE mcp_server_secrets ADD COLUMN secret_ref VARCHAR(255);
ALTER TABLE mcp_server_secrets DROP COLUMN secret_value;
