--liquibase formatted sql

--changeset hgsdlc:136-ai-clarification
ALTER TABLE runs ADD COLUMN queued_gate_id UUID;
ALTER TABLE node_executions ADD COLUMN clarification_state_json TEXT;
ALTER TABLE node_executions ADD COLUMN clarification_active_millis BIGINT;
ALTER TABLE gate_instances ADD COLUMN clarification_turn INTEGER;
ALTER TABLE gate_instances ADD CONSTRAINT uq_gate_clarification_turn UNIQUE (node_execution_id, clarification_turn);
ALTER TABLE benchmark_run_cases ADD COLUMN assistance_gate_id UUID;
