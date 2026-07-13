-- liquibase formatted sql

-- changeset multirepo:078-01
ALTER TABLE run_schedules ADD COLUMN repository_aliases_json TEXT;

-- changeset multirepo:078-02
ALTER TABLE run_schedules ADD COLUMN repository_alias_mapping_json TEXT;

-- changeset multirepo:078-03
ALTER TABLE run_schedules ADD COLUMN flow_repository_alias VARCHAR(64);

-- changeset multirepo:078-04
ALTER TABLE run_schedules ADD COLUMN repository_branch_overrides_json TEXT;
