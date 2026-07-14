-- liquibase formatted sql

-- changeset multirepo:080-01
ALTER TABLE runs DROP COLUMN IF EXISTS publish_commit_sha;

-- changeset multirepo:080-02
ALTER TABLE runs DROP COLUMN IF EXISTS push_status;

-- changeset multirepo:080-03
ALTER TABLE runs DROP COLUMN IF EXISTS pr_status;

-- changeset multirepo:080-04
ALTER TABLE runs DROP COLUMN IF EXISTS pr_url;

-- changeset multirepo:080-05
ALTER TABLE runs DROP COLUMN IF EXISTS pr_number;
