--liquibase formatted sql

--changeset hgd:090-assistant-conversations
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
    created_at      TIMESTAMP   NOT NULL,
    CONSTRAINT pk_assistant_chat_messages PRIMARY KEY (id)
);

CREATE INDEX idx_assistant_chat_messages_conv ON assistant_chat_messages (conversation_id, created_at);
