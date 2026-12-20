-- liquibase formatted sql

--changeset hgd:157-run-read-state
ALTER TABLE run_read_revisions ADD COLUMN read_state_json TEXT DEFAULT '{}' NOT NULL;
