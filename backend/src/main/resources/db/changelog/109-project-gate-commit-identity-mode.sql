--liquibase formatted sql
--changeset hgd:109-project-gate-commit-identity-mode
ALTER TABLE projects ADD COLUMN gate_commit_identity_mode VARCHAR(32) NOT NULL DEFAULT 'TECHNICAL';
