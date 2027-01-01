--liquibase formatted sql

--changeset hgd:168-assistant-personal-chat
UPDATE assistant_conversations SET context_key = 'screen:OVERVIEW'
WHERE deleted_at IS NULL AND conversation_kind = 'ASSISTANT' AND context_key = 'overview';

-- Only a private, unambiguous page history can safely survive the transition.
-- Retain other records for the configured retention period, inaccessible by ID.
UPDATE assistant_conversations
SET deleted_at = CURRENT_TIMESTAMP
WHERE deleted_at IS NULL AND (
    conversation_kind <> 'ASSISTANT' OR context_key IS NULL OR TRIM(context_key) = ''
    OR context_key IN ('benchmark:new', 'screen:UNKNOWN', 'screen:FLOW_EDITOR',
                       'screen:SKILL_EDITOR', 'screen:SUBAGENT_EDITOR', 'screen:HUMAN_GATE')
    OR NOT (
        context_key LIKE 'screen:_%' OR context_key LIKE 'run:_%' OR context_key LIKE 'flow-editor:_%'
        OR context_key LIKE 'flow-debug:_%' OR context_key LIKE 'skill-editor:_%'
        OR context_key LIKE 'subagent-editor:_%' OR context_key LIKE 'project-autonomy:_%'
        OR context_key LIKE 'project-settings:_%' OR context_key LIKE 'benchmark:_%'
        OR context_key LIKE 'benchmark-run:_%' OR context_key LIKE 'benchmark-case:_%:_%'
    )
    OR (bound_run_id IS NOT NULL AND context_key <> 'run:' || CAST(bound_run_id AS VARCHAR(36)))
    OR id IN (
        SELECT id FROM (
            SELECT id, ROW_NUMBER() OVER (
                PARTITION BY owner_user_id, context_key ORDER BY updated_at DESC, id DESC
            ) AS position_in_page
            FROM assistant_conversations
            WHERE deleted_at IS NULL AND conversation_kind = 'ASSISTANT'
              AND (bound_run_id IS NULL OR context_key = 'run:' || CAST(bound_run_id AS VARCHAR(36)))
        ) personal WHERE position_in_page > 1
    )
);
UPDATE assistant_conversations SET auth_session_id = NULL WHERE auth_session_id IS NOT NULL;

-- A Gate can have many personal chats. Preserve even the old backfill's many-to-one links
-- when two Gates shared a first-message timestamp and owner (migration 092).
ALTER TABLE gate_conversation_link DROP CONSTRAINT pk_gate_conversation_link;
ALTER TABLE gate_conversation_link ADD CONSTRAINT pk_gate_conversation_link PRIMARY KEY (gate_id, conversation_id);
CREATE INDEX idx_gate_chats_conversation ON gate_conversation_link(conversation_id);

--changeset hgd:168-assistant-context-pg dbms:postgresql
ALTER TABLE assistant_conversations ADD COLUMN active_context_key VARCHAR(120)
    GENERATED ALWAYS AS (CASE WHEN deleted_at IS NULL THEN context_key END) STORED;

--changeset hgd:168-assistant-context-h2 dbms:h2
ALTER TABLE assistant_conversations ADD COLUMN active_context_key VARCHAR(120)
    GENERATED ALWAYS AS (CASE WHEN deleted_at IS NULL THEN context_key END);

--changeset hgd:168-assistant-active-page
CREATE UNIQUE INDEX ux_assistant_owner_page ON assistant_conversations(owner_user_id, active_context_key);
