--liquibase formatted sql

--changeset hgd:149-catalog-execution-snapshots
ALTER TABLE runs ADD COLUMN IF NOT EXISTS catalog_snapshot_json TEXT;
ALTER TABLE benchmark_runs ADD COLUMN IF NOT EXISTS catalog_snapshot_json TEXT;
