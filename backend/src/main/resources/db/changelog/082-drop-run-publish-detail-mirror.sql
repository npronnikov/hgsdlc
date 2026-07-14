-- liquibase formatted sql

-- changeset multirepo:082-01
ALTER TABLE runs DROP COLUMN IF EXISTS publish_commit_sha;

-- changeset multirepo:082-02
ALTER TABLE runs DROP COLUMN IF EXISTS push_status;

-- changeset multirepo:082-03
ALTER TABLE runs DROP COLUMN IF EXISTS pr_status;

-- changeset multirepo:082-04
ALTER TABLE runs DROP COLUMN IF EXISTS pr_url;

-- changeset multirepo:082-05
ALTER TABLE runs DROP COLUMN IF EXISTS pr_number;
