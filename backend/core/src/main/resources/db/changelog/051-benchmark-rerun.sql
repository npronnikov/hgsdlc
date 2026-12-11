--liquibase formatted sql
--changeset hgd:051-benchmark-rerun

ALTER TABLE benchmark_runs ADD COLUMN source_run_id UUID;
