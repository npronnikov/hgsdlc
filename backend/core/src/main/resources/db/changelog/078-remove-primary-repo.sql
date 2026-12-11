-- liquibase formatted sql

-- changeset multirepo:078-00
ALTER TABLE run_repositories ADD COLUMN IF NOT EXISTS selection_order INTEGER NOT NULL DEFAULT 0;

-- changeset multirepo:078-01
ALTER TABLE project_repositories DROP COLUMN IF EXISTS primary_repo;

-- changeset multirepo:078-02
ALTER TABLE run_repositories DROP COLUMN IF EXISTS primary_repo;
