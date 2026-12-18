--liquibase formatted sql
--changeset hgd:091-audit-event-time-index
CREATE INDEX IF NOT EXISTS idx_audit_events_event_time
    ON audit_events(event_time DESC);
