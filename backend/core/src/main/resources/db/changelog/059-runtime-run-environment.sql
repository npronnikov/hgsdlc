--changeset hgd:059-runtime-run-environment
ALTER TABLE runs ADD COLUMN environment_json TEXT;
