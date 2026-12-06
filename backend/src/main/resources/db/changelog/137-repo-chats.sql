--liquibase formatted sql

--changeset hgd:137-repo-chats
CREATE TABLE repo_chats (
    id               UUID          NOT NULL,
    owner_user_id    UUID          NOT NULL REFERENCES users(id),
    project_id       UUID          NOT NULL REFERENCES projects(id),
    repository_alias VARCHAR(128)  NOT NULL,
    repo_url         VARCHAR(2048) NOT NULL,
    base_branch      VARCHAR(255)  NOT NULL,
    base_head_sha    VARCHAR(64),
    status           VARCHAR(16)   NOT NULL,
    error_message    VARCHAR(2000),
    title            VARCHAR(200),
    created_at       TIMESTAMP     NOT NULL,
    updated_at       TIMESTAMP     NOT NULL,
    deleted_at       TIMESTAMP,
    CONSTRAINT pk_repo_chats PRIMARY KEY (id),
    CONSTRAINT ck_repo_chats_status CHECK (status IN ('PREPARING', 'READY', 'FAILED', 'CLOSED'))
);

CREATE INDEX idx_repo_chats_owner ON repo_chats (owner_user_id, updated_at);
CREATE INDEX idx_repo_chats_status ON repo_chats (status, updated_at);

CREATE TABLE repo_chat_messages (
    id         UUID       NOT NULL,
    chat_id    UUID       NOT NULL REFERENCES repo_chats(id) ON DELETE CASCADE,
    role       VARCHAR(8) NOT NULL,
    mode       VARCHAR(8),
    content    TEXT       NOT NULL,
    error_flag BOOLEAN    NOT NULL DEFAULT FALSE,
    created_at TIMESTAMP  NOT NULL,
    CONSTRAINT pk_repo_chat_messages PRIMARY KEY (id),
    CONSTRAINT ck_repo_chat_messages_role CHECK (role IN ('USER', 'AGENT')),
    CONSTRAINT ck_repo_chat_messages_mode CHECK (mode IS NULL OR mode IN ('PLAN', 'EDIT'))
);

CREATE INDEX idx_repo_chat_messages_chat ON repo_chat_messages (chat_id, created_at);
