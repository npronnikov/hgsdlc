--liquibase formatted sql

--changeset hgd:058-runtime-gate-mode
ALTER TABLE runs ADD COLUMN gate_mode VARCHAR(32);

UPDATE runs
SET gate_mode = CASE
    WHEN COALESCE(skip_gates, FALSE) THEN 'SKIP_ALL_GATES'
    ELSE 'REQUIRE_ALL_GATES'
END;

ALTER TABLE runs ALTER COLUMN gate_mode SET NOT NULL;

ALTER TABLE runs ADD CONSTRAINT chk_runs_gate_mode
CHECK (gate_mode IN ('SKIP_ALL_GATES', 'REQUIRE_ALL_GATES', 'REQUIRE_PO_GATES_ONLY'));
