-- liquibase formatted sql

-- changeset runtime:124-debug-flow-baseline
ALTER TABLE runs ADD COLUMN debug_flow_baseline_json TEXT;
