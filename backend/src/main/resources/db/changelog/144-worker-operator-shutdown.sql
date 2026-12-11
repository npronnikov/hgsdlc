--liquibase formatted sql

--changeset hgd:144-worker-operator-shutdown dbms:postgresql,h2
ALTER TABLE run_workers ADD COLUMN IF NOT EXISTS operator_shutdown_requested_at timestamp with time zone;
ALTER TABLE run_workers ADD COLUMN IF NOT EXISTS operator_shutdown_requested_by varchar(128);
ALTER TABLE run_workers ADD COLUMN IF NOT EXISTS operator_shutdown_completed_at timestamp with time zone;
ALTER TABLE run_workers ADD COLUMN IF NOT EXISTS platform_shutdown_started_at timestamp with time zone;

--rollback ALTER TABLE run_workers DROP COLUMN platform_shutdown_started_at;
--rollback ALTER TABLE run_workers DROP COLUMN operator_shutdown_completed_at;
--rollback ALTER TABLE run_workers DROP COLUMN operator_shutdown_requested_by;
--rollback ALTER TABLE run_workers DROP COLUMN operator_shutdown_requested_at;
