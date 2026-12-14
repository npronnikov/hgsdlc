--liquibase formatted sql

--changeset hgd:146-worker-operator-recovery dbms:postgresql,h2
ALTER TABLE run_workers ADD COLUMN IF NOT EXISTS recovery_problem_json TEXT;
ALTER TABLE run_workers ADD COLUMN IF NOT EXISTS recovery_confirmations_json TEXT;

--rollback ALTER TABLE run_workers DROP COLUMN recovery_confirmations_json;
--rollback ALTER TABLE run_workers DROP COLUMN recovery_problem_json;
