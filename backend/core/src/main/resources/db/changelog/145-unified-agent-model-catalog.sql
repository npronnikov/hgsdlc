--liquibase formatted sql

--changeset hgd:145-agent-model-catalog-configuration-revision dbms:postgresql,h2
ALTER TABLE agent_model_catalog ADD COLUMN IF NOT EXISTS configuration_revision bigint DEFAULT 0 NOT NULL;

--changeset hgd:145-drop-legacy-model-catalog-cache dbms:postgresql,h2
DELETE FROM agent_model_catalog WHERE profile_key LIKE 'v1:%';
