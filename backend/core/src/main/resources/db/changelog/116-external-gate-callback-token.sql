--liquibase formatted sql

--changeset project:116-external-gate-callback-token
ALTER TABLE external_adapter_config DROP COLUMN callback_api_key_id;
ALTER TABLE external_adapter_config ADD COLUMN callback_token_hash VARCHAR(64);
ALTER TABLE external_adapter_config ADD COLUMN callback_token_issued_at TIMESTAMP WITH TIME ZONE;
ALTER TABLE external_adapter_config ADD CONSTRAINT ck_external_adapter_callback_token
    CHECK ((completion_mode = 'CALLBACK' AND callback_token_hash IS NOT NULL AND callback_token_issued_at IS NOT NULL)
        OR (completion_mode = 'POLLING' AND callback_token_hash IS NULL AND callback_token_issued_at IS NULL));
