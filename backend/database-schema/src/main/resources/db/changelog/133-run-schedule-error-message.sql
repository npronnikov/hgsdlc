--liquibase formatted sql

--changeset codex:133-run-schedule-error-message
ALTER TABLE run_schedules ADD COLUMN last_launch_error_message TEXT;

--rollback ALTER TABLE run_schedules DROP COLUMN last_launch_error_message;
