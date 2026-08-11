--liquibase formatted sql
--changeset hgd:091-assistant-conversation-gate

-- Gate-linked assistant conversations: a gate-driven chat thread is just an
-- assistant conversation with gate_id set (1:1 per gate). Nullable so ordinary
-- (non-gate) conversations keep NULL; the unique index allows many NULLs.
ALTER TABLE assistant_conversations ADD COLUMN gate_id UUID;
CREATE UNIQUE INDEX ux_assistant_conversations_gate ON assistant_conversations (gate_id);

-- Unified message storage: gate chat now persists into assistant_chat_messages
-- (via the gate-linked conversation). Clean cutover — no backfill.
DROP TABLE gate_chat_messages;
