--liquibase formatted sql

--changeset hgd:119-drop-legacy-gate-chat-messages
DROP TABLE gate_chat_messages;
