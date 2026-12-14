--liquibase formatted sql
--changeset hgd:085-run-queued-capacity
ALTER TABLE runs ADD COLUMN queued_reason VARCHAR(64);
ALTER TABLE runs ADD COLUMN queued_at TIMESTAMP;
