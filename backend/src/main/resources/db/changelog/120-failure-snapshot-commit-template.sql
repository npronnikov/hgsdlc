--liquibase formatted sql

--changeset hgd:120-failure-snapshot-commit-template
ALTER TABLE project_publication_templates
    ADD COLUMN failure_snapshot_commit_message TEXT;
