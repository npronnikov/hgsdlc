--liquibase formatted sql

--changeset project:118-external-gate-retry-reservation
ALTER TABLE runs ADD COLUMN external_gate_retry_reserved_at TIMESTAMP WITH TIME ZONE;
