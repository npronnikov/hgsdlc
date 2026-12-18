--liquibase formatted sql

--changeset hgd:093-assistant-hardening
ALTER TABLE assistant_conversations ADD COLUMN deleted_at TIMESTAMP;

ALTER TABLE assistant_conversations ADD COLUMN auth_session_id UUID;

CREATE TABLE assistant_proposals (
    id              UUID         NOT NULL,
    conversation_id UUID         NOT NULL REFERENCES assistant_conversations(id),
    owner_user_id   UUID         NOT NULL REFERENCES users(id),
    type            VARCHAR(64)  NOT NULL,
    title           VARCHAR(200) NOT NULL,
    description     TEXT,
    payload_json    TEXT         NOT NULL,
    status          VARCHAR(16)  NOT NULL,
    created_at      TIMESTAMP    NOT NULL,
    decided_at      TIMESTAMP,
    CONSTRAINT pk_assistant_proposals PRIMARY KEY (id)
);

CREATE INDEX idx_assistant_proposals_owner_conv
    ON assistant_proposals (owner_user_id, conversation_id, created_at);

CREATE INDEX idx_assistant_proposals_owner_status_created
    ON assistant_proposals (owner_user_id, status, created_at);
