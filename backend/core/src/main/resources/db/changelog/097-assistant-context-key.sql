--liquibase formatted sql

--changeset hgd:097-assistant-context-key
ALTER TABLE assistant_conversations ADD COLUMN context_key VARCHAR(120);

CREATE INDEX idx_assistant_conversations_owner_context ON assistant_conversations (owner_user_id, context_key, updated_at);
