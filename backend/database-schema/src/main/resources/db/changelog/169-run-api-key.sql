-- liquibase formatted sql
-- changeset hgd:169-run-api-key
ALTER TABLE runs ADD COLUMN api_key_id UUID;
