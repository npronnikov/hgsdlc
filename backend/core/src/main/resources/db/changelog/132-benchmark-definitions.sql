--liquibase formatted sql
-- Previous benchmark runs used the same row for configuration and execution.
-- There is no reliable grouping to migrate, so discard only benchmark module data.
--changeset hgd:132-unprotect-old-benchmark-runs-postgresql dbms:postgresql
ALTER TABLE runs DISABLE TRIGGER trg_guard_benchmark_source_update;
UPDATE runs SET benchmark_protected = FALSE
WHERE benchmark_protected = TRUE;
ALTER TABLE runs ENABLE TRIGGER trg_guard_benchmark_source_update;

--changeset hgd:132-unprotect-old-benchmark-runs-h2 dbms:h2
UPDATE runs SET benchmark_protected = FALSE
WHERE benchmark_protected = TRUE;

--changeset hgd:132-benchmark-definitions
DELETE FROM benchmark_user_decisions;
DELETE FROM benchmark_recommendations;
DELETE FROM benchmark_comparison_snapshots;
DELETE FROM benchmark_process_metrics;
DELETE FROM benchmark_evaluations;
DELETE FROM benchmark_case_evidence;
DELETE FROM benchmark_run_cases;
UPDATE benchmark_runs SET judge_config_id = NULL;
DELETE FROM benchmark_judge_configs;
DELETE FROM benchmark_runs;
DELETE FROM benchmark_basket_cases;
DELETE FROM benchmark_baskets;

CREATE TABLE benchmarks (
    id UUID PRIMARY KEY,
    project_id UUID NOT NULL REFERENCES projects(id),
    basket_id UUID NOT NULL UNIQUE REFERENCES benchmark_baskets(id),
    config_json TEXT NOT NULL,
    created_by VARCHAR(128) NOT NULL,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    updated_at TIMESTAMP WITH TIME ZONE NOT NULL,
    resource_version BIGINT NOT NULL DEFAULT 0
);
CREATE INDEX idx_benchmarks_project ON benchmarks(project_id, updated_at);

ALTER TABLE benchmark_runs ADD COLUMN benchmark_id UUID NOT NULL REFERENCES benchmarks(id);
ALTER TABLE benchmark_runs ADD COLUMN benchmark_version BIGINT NOT NULL DEFAULT 0;
CREATE INDEX idx_benchmark_runs_definition ON benchmark_runs(benchmark_id, created_at);
