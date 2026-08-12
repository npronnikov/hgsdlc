--liquibase formatted sql

--changeset hgd:092-assistant
CREATE TABLE assistant_conversations (
    id              UUID        NOT NULL,
    owner_user_id   UUID        NOT NULL REFERENCES users(id),
    title           VARCHAR(120),
    created_at      TIMESTAMP   NOT NULL,
    updated_at      TIMESTAMP   NOT NULL,
    CONSTRAINT pk_assistant_conversations PRIMARY KEY (id)
);

CREATE INDEX idx_assistant_conversations_owner ON assistant_conversations (owner_user_id, updated_at);

CREATE TABLE assistant_chat_messages (
    id              UUID        NOT NULL,
    conversation_id UUID        NOT NULL REFERENCES assistant_conversations(id) ON DELETE CASCADE,
    role            VARCHAR(8)  NOT NULL,
    content         TEXT        NOT NULL,
    idempotency_key VARCHAR(120),
    error_flag      BOOLEAN,
    created_at      TIMESTAMP   NOT NULL,
    CONSTRAINT pk_assistant_chat_messages PRIMARY KEY (id)
);

CREATE INDEX idx_assistant_chat_messages_conv ON assistant_chat_messages (conversation_id, created_at);

CREATE UNIQUE INDEX ux_assistant_chat_messages_idem
    ON assistant_chat_messages (conversation_id, idempotency_key);

CREATE TABLE gate_conversation_link (
    gate_id         UUID        NOT NULL,
    conversation_id UUID        NOT NULL,
    created_at      TIMESTAMP   NOT NULL,
    CONSTRAINT pk_gate_conversation_link PRIMARY KEY (gate_id)
);

-- Legacy gate chat table (migration 047), superseded by unified assistant_chat_messages
-- via the gate-linked conversation. IF EXISTS keeps it H2/forward-safe on re-run.
DROP TABLE IF EXISTS gate_chat_messages;
