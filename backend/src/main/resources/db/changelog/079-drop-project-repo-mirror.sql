-- liquibase formatted sql

-- changeset multirepo:079-01
ALTER TABLE projects DROP COLUMN IF EXISTS repo_url;

-- changeset multirepo:079-02
ALTER TABLE projects DROP COLUMN IF EXISTS default_branch;
