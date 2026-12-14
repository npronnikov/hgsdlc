--liquibase formatted sql
-- changeset hgd:090-audit-event-sequence
CREATE SEQUENCE IF NOT EXISTS audit_event_seq;
ALTER TABLE audit_events ALTER COLUMN sequence_no SET DEFAULT nextval('audit_event_seq');

-- changeset hgd:090-audit-event-sequence-bump dbms:postgresql
SELECT setval('audit_event_seq', GREATEST((SELECT COALESCE(MAX(sequence_no), 0) FROM audit_events), 1));
