-- liquibase formatted sql

-- changeset hgd:065-run-base-head-sha
ALTER TABLE runs ADD COLUMN base_head_sha VARCHAR(64);
