--liquibase formatted sql
--changeset hgd:128-benchmark-rebuild
CREATE TABLE benchmark_baskets (
    id UUID PRIMARY KEY,
    project_id UUID NOT NULL REFERENCES projects(id),
    reference_flow VARCHAR(255) NOT NULL,
    repository_aliases_json TEXT NOT NULL,
    created_by VARCHAR(128) NOT NULL,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    updated_at TIMESTAMP WITH TIME ZONE NOT NULL,
    resource_version BIGINT NOT NULL DEFAULT 0
);
CREATE INDEX idx_benchmark_baskets_project ON benchmark_baskets(project_id, updated_at);

CREATE TABLE benchmark_basket_cases (
    id UUID PRIMARY KEY,
    basket_id UUID NOT NULL REFERENCES benchmark_baskets(id) ON DELETE CASCADE,
    source_run_id UUID REFERENCES runs(id) ON DELETE SET NULL,
    source_run_uuid UUID NOT NULL,
    source_snapshot_hash VARCHAR(64) NOT NULL,
    source_manifest_json TEXT NOT NULL,
    feature_request TEXT NOT NULL,
    checked_at TIMESTAMP WITH TIME ZONE NOT NULL,
    health_status VARCHAR(32) NOT NULL,
    health_reason TEXT,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    CONSTRAINT uq_benchmark_basket_source UNIQUE(basket_id, source_run_uuid)
);
CREATE INDEX idx_benchmark_basket_cases_source ON benchmark_basket_cases(source_run_id);

CREATE TABLE benchmark_runs (
    id UUID PRIMARY KEY,
    project_id UUID NOT NULL REFERENCES projects(id),
    basket_id UUID REFERENCES benchmark_baskets(id) ON DELETE SET NULL,
    reference_flow VARCHAR(255) NOT NULL,
    challenger_flow VARCHAR(255) NOT NULL,
    comparison_mode VARCHAR(16) NOT NULL,
    gate_mode VARCHAR(16) NOT NULL,
    status VARCHAR(32) NOT NULL,
    config_json TEXT NOT NULL,
    config_hash VARCHAR(64),
    judge_config_id UUID,
    created_by VARCHAR(128) NOT NULL,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    started_at TIMESTAMP WITH TIME ZONE,
    finished_at TIMESTAMP WITH TIME ZONE,
    resource_version BIGINT NOT NULL DEFAULT 0
);
CREATE INDEX idx_benchmark_runs_project ON benchmark_runs(project_id, created_at);
CREATE INDEX idx_benchmark_runs_dispatch ON benchmark_runs(status, started_at);

CREATE TABLE benchmark_run_cases (
    id UUID PRIMARY KEY,
    benchmark_run_id UUID NOT NULL REFERENCES benchmark_runs(id) ON DELETE CASCADE,
    ordinal INT NOT NULL,
    source_run_id UUID REFERENCES runs(id) ON DELETE SET NULL,
    source_run_uuid UUID NOT NULL,
    candidate_run_id UUID REFERENCES runs(id) ON DELETE SET NULL,
    candidate_run_uuid UUID,
    source_manifest_json TEXT NOT NULL,
    feature_request TEXT NOT NULL,
    status VARCHAR(32) NOT NULL,
    candidate_status VARCHAR(32),
    judge_status VARCHAR(32),
    availability_status VARCHAR(32) NOT NULL,
    health_checked_at TIMESTAMP WITH TIME ZONE,
    health_reason TEXT,
    error_code VARCHAR(128),
    error_message TEXT,
    started_at TIMESTAMP WITH TIME ZONE,
    finished_at TIMESTAMP WITH TIME ZONE,
    resource_version BIGINT NOT NULL DEFAULT 0,
    CONSTRAINT uq_benchmark_case_ordinal UNIQUE(benchmark_run_id, ordinal)
);
CREATE INDEX idx_benchmark_run_cases_dispatch ON benchmark_run_cases(status, benchmark_run_id);
CREATE INDEX idx_benchmark_run_cases_candidate ON benchmark_run_cases(candidate_run_id);

CREATE TABLE benchmark_case_evidence (
    id UUID PRIMARY KEY,
    run_case_id UUID NOT NULL UNIQUE REFERENCES benchmark_run_cases(id) ON DELETE CASCADE,
    root_path VARCHAR(2048) NOT NULL,
    manifest_json TEXT NOT NULL,
    manifest_sha256 VARCHAR(64) NOT NULL,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL
);

CREATE TABLE benchmark_judge_configs (
    id UUID PRIMARY KEY,
    benchmark_run_id UUID NOT NULL REFERENCES benchmark_runs(id) ON DELETE CASCADE,
    name VARCHAR(256) NOT NULL,
    model VARCHAR(255) NOT NULL,
    instruction TEXT NOT NULL,
    skills_json TEXT NOT NULL,
    subagents_json TEXT NOT NULL,
    schema_json TEXT NOT NULL,
    schema_hash VARCHAR(64) NOT NULL,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    resource_version BIGINT NOT NULL DEFAULT 0
);
ALTER TABLE benchmark_runs ADD CONSTRAINT fk_benchmark_run_judge_config
    FOREIGN KEY(judge_config_id) REFERENCES benchmark_judge_configs(id);

CREATE TABLE benchmark_evaluations (
    id UUID PRIMARY KEY,
    run_case_id UUID NOT NULL REFERENCES benchmark_run_cases(id) ON DELETE CASCADE,
    judge_config_id UUID NOT NULL REFERENCES benchmark_judge_configs(id),
    attempt_no INT NOT NULL,
    status VARCHAR(32) NOT NULL,
    schema_hash VARCHAR(64) NOT NULL,
    model VARCHAR(255) NOT NULL,
    instruction_hash VARCHAR(64) NOT NULL,
    skills_json TEXT NOT NULL,
    subagents_json TEXT NOT NULL,
    raw_response TEXT,
    validation_errors_json TEXT,
    reference_result_json TEXT,
    challenger_result_json TEXT,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    finished_at TIMESTAMP WITH TIME ZONE,
    CONSTRAINT uq_benchmark_evaluation_attempt UNIQUE(run_case_id, attempt_no)
);
CREATE INDEX idx_benchmark_evaluations_case ON benchmark_evaluations(run_case_id, attempt_no);

CREATE TABLE benchmark_process_metrics (
    id UUID PRIMARY KEY,
    run_case_id UUID NOT NULL UNIQUE REFERENCES benchmark_run_cases(id) ON DELETE CASCADE,
    metrics_json TEXT NOT NULL,
    computed_at TIMESTAMP WITH TIME ZONE NOT NULL
);

CREATE TABLE benchmark_comparison_snapshots (
    id UUID PRIMARY KEY,
    benchmark_run_id UUID NOT NULL REFERENCES benchmark_runs(id) ON DELETE CASCADE,
    version_no INT NOT NULL,
    schema_hash VARCHAR(64) NOT NULL,
    evaluation_ids_json TEXT NOT NULL,
    summary_json TEXT NOT NULL,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    CONSTRAINT uq_benchmark_comparison_version UNIQUE(benchmark_run_id, version_no)
);

CREATE TABLE benchmark_recommendations (
    id UUID PRIMARY KEY,
    benchmark_run_id UUID NOT NULL REFERENCES benchmark_runs(id) ON DELETE CASCADE,
    comparison_snapshot_id UUID NOT NULL UNIQUE REFERENCES benchmark_comparison_snapshots(id),
    recommended_flow VARCHAR(255),
    reason TEXT NOT NULL,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL
);

CREATE TABLE benchmark_user_decisions (
    id UUID PRIMARY KEY,
    recommendation_id UUID NOT NULL REFERENCES benchmark_recommendations(id),
    decision VARCHAR(16) NOT NULL,
    comment TEXT,
    decided_by VARCHAR(128) NOT NULL,
    decided_at TIMESTAMP WITH TIME ZONE NOT NULL
);
CREATE INDEX idx_benchmark_decisions_recommendation ON benchmark_user_decisions(recommendation_id, decided_at);
