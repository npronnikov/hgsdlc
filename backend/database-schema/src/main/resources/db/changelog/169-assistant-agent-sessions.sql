--liquibase formatted sql

--changeset hgd:169-assistant-agent-sessions
-- Existing transcripts are readable, but the old runtime discarded their native ACP state.
ALTER TABLE assistant_conversations ADD COLUMN new_session_at TIMESTAMP;
UPDATE assistant_conversations SET new_session_at = CURRENT_TIMESTAMP
WHERE deleted_at IS NULL AND EXISTS (
    SELECT 1 FROM assistant_chat_messages m WHERE m.conversation_id = assistant_conversations.id
);

CREATE TABLE assistant_agent_sessions (
    conversation_id UUID PRIMARY KEY REFERENCES assistant_conversations(id) ON DELETE CASCADE,
    agent VARCHAR(128) NOT NULL,
    session_id TEXT NOT NULL,
    access_scope TEXT NOT NULL,
    model TEXT,
    revision BIGINT NOT NULL DEFAULT 0,
    status VARCHAR(16) NOT NULL,
    sending_incarnation_id UUID,
    state TEXT,
    updated_at TIMESTAMP NOT NULL
);

CREATE TABLE assistant_context_turns (
    conversation_id UUID NOT NULL REFERENCES assistant_conversations(id) ON DELETE CASCADE,
    revision BIGINT NOT NULL,
    model TEXT,
    details TEXT,
    prompt TEXT NOT NULL,
    answer TEXT,
    status VARCHAR(16) NOT NULL,
    created_at TIMESTAMP NOT NULL,
    PRIMARY KEY (conversation_id, revision)
);
