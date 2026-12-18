--liquibase formatted sql
--changeset hgd:052-remove-pending-rework-fields

ALTER TABLE runs DROP COLUMN IF EXISTS pending_rework_instruction;
ALTER TABLE runs DROP COLUMN IF EXISTS pending_rework_session_policy;
