-- liquibase formatted sql
-- changeset hgd:168-external-key-actors
ALTER TABLE api_keys ADD COLUMN actor_user_id UUID;
ALTER TABLE api_keys ADD COLUMN key_type VARCHAR(16);
UPDATE api_keys SET revoked_at = CURRENT_TIMESTAMP WHERE revoked_at IS NULL;
ALTER TABLE api_keys ADD CONSTRAINT ck_external_key_actor CHECK (
    (key_type IS NULL AND revoked_at IS NOT NULL AND actor_user_id IS NULL)
 OR (key_type IS NOT NULL AND (
        (key_type = 'SYSTEM' AND actor_user_id IS NULL)
     OR (key_type = 'USER' AND actor_user_id IS NOT NULL)
    ))
);
