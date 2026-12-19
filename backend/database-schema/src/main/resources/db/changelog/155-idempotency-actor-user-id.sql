-- liquibase formatted sql

--changeset hgd:155-idempotency-actor-user-id
ALTER TABLE idempotency_keys ADD COLUMN actor_user_id UUID;

--changeset hgd:155-idempotency-completed-at-index
CREATE INDEX idx_idempotency_completed_at ON idempotency_keys(completed_at, id);
