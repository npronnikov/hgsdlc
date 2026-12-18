--liquibase formatted sql

--changeset hgd:107-remove-pr-commit-strategy-runs
ALTER TABLE runs DROP COLUMN IF EXISTS pr_commit_strategy;

--changeset hgd:107-remove-pr-commit-strategy-schedules
ALTER TABLE run_schedules DROP COLUMN IF EXISTS pr_commit_strategy;
