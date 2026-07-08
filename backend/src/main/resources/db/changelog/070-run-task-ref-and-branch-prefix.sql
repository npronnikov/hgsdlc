--liquibase formatted sql
--changeset hgd:070-run-task-ref-and-branch-prefix
ALTER TABLE runs ADD COLUMN task_ref VARCHAR(64);
ALTER TABLE runs ADD COLUMN branch_prefix VARCHAR(64);
ALTER TABLE run_schedules ADD COLUMN branch_prefix VARCHAR(64);
