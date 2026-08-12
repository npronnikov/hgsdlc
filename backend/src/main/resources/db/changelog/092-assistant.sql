--liquibase formatted sql

--changeset hgd:092-assistant
CREATE TABLE assistant_conversations (
    id                UUID        NOT NULL,
    owner_user_id     UUID        NOT NULL REFERENCES users(id),
    title             VARCHAR(120),
    conversation_kind VARCHAR(16) NOT NULL DEFAULT 'ASSISTANT',
    created_at        TIMESTAMP   NOT NULL,
    updated_at        TIMESTAMP   NOT NULL,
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
    turn_id         VARCHAR(36),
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

-- Legacy gate_chat_messages (migration 047) is kept as an orphan: no JPA entity maps
-- to it on this branch, so Hibernate 'validate' mode tolerates it. The rows are ported
-- into the unified assistant model by the PostgreSQL-only backfill below (H2/test has
-- no legacy rows and skips it via dbms:postgresql).

--changeset hgd:092-backfill-gate-chat dbms:postgresql
-- One-time port of legacy gate_chat_messages into assistant_conversations /
-- assistant_chat_messages / gate_conversation_link. Idempotent: gates already linked
-- are skipped. Owner resolves gate->run->users(created_by username); gates whose owner
-- is gone are skipped rather than failing the migration. gen_random_uuid() is native on
-- PostgreSQL >= 13 (this project ships PG 16). The message copy joins through
-- gate_conversation_link (gate_id PK) so it is unambiguous regardless of conversation
-- matching; in the astronomically unlikely collision (two gates, same owner, identical
-- min(created_at)), both gates simply merge into one GATE conversation.
CREATE TEMP TABLE IF NOT EXISTS tmp_gate_backfill (
    gate_id        UUID PRIMARY KEY,
    owner_user_id  UUID,
    first_created  TIMESTAMP
);

DELETE FROM tmp_gate_backfill;

INSERT INTO tmp_gate_backfill (gate_id, first_created)
SELECT gcm.gate_id, MIN(gcm.created_at)
FROM gate_chat_messages gcm
GROUP BY gcm.gate_id;

UPDATE tmp_gate_backfill t
SET owner_user_id = (
    SELECT u.id
    FROM gate_instances gi
    JOIN runs r ON r.id = gi.run_id
    JOIN users u ON u.username = r.created_by
    WHERE gi.id = t.gate_id
);

DELETE FROM tmp_gate_backfill
WHERE owner_user_id IS NULL
   OR EXISTS (SELECT 1 FROM gate_conversation_link gcl WHERE gcl.gate_id = tmp_gate_backfill.gate_id);

INSERT INTO assistant_conversations (id, owner_user_id, title, conversation_kind, created_at, updated_at)
SELECT gen_random_uuid(), owner_user_id, 'Gate chat', 'GATE', first_created, first_created
FROM tmp_gate_backfill;

INSERT INTO gate_conversation_link (gate_id, conversation_id, created_at)
SELECT
    t.gate_id,
    (SELECT c.id FROM assistant_conversations c
      WHERE c.owner_user_id = t.owner_user_id
        AND c.conversation_kind = 'GATE'
        AND c.created_at = t.first_created
      LIMIT 1),
    t.first_created
FROM tmp_gate_backfill t;

INSERT INTO assistant_chat_messages (id, conversation_id, role, content, idempotency_key, error_flag, turn_id, created_at)
SELECT gen_random_uuid(), gcl.conversation_id, gcm.role, gcm.content, NULL, NULL, NULL, gcm.created_at
FROM gate_chat_messages gcm
JOIN gate_conversation_link gcl ON gcl.gate_id = gcm.gate_id;

DROP TABLE tmp_gate_backfill;
