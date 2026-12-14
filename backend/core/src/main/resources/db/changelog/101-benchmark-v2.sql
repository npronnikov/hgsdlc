--liquibase formatted sql
--changeset hgd:101-benchmark-v2

DROP TABLE IF EXISTS benchmark_runs CASCADE;
DROP TABLE IF EXISTS benchmark_cases CASCADE;

CREATE TABLE benchmark_tasks (
    id           UUID         NOT NULL,
    project_id   UUID         NOT NULL REFERENCES projects(id),
    task_key     VARCHAR(64)  NOT NULL,
    title        VARCHAR(256) NOT NULL,
    tags         TEXT,
    diff         VARCHAR(16)  NOT NULL,
    task_hash    VARCHAR(128),
    source_path  VARCHAR(2048),
    indexed_at   TIMESTAMP WITH TIME ZONE NOT NULL,
    CONSTRAINT pk_benchmark_tasks PRIMARY KEY (id),
    CONSTRAINT uq_benchmark_tasks_project_key UNIQUE (project_id, task_key)
);

CREATE INDEX idx_benchmark_tasks_project ON benchmark_tasks (project_id);

CREATE TABLE benchmark_suites (
    id               UUID         NOT NULL,
    name             VARCHAR(256) NOT NULL,
    project_id       UUID,
    status           VARCHAR(32)  NOT NULL DEFAULT 'RUNNING',
    gates            VARCHAR(32)  NOT NULL,
    judge_flow       VARCHAR(512),
    created_by       VARCHAR(128) NOT NULL,
    created_at       TIMESTAMP WITH TIME ZONE NOT NULL,
    config_json      TEXT         NOT NULL,
    resource_version BIGINT       NOT NULL DEFAULT 0,
    CONSTRAINT pk_benchmark_suites PRIMARY KEY (id)
);

CREATE INDEX idx_benchmark_suites_status_created ON benchmark_suites (status, created_at);
CREATE INDEX idx_benchmark_suites_project ON benchmark_suites (project_id);

CREATE TABLE benchmark_suite_cells (
    id               UUID         NOT NULL,
    suite_id         UUID         NOT NULL REFERENCES benchmark_suites(id) ON DELETE CASCADE,
    variant_key      VARCHAR(64)  NOT NULL,
    task_id          UUID         NOT NULL REFERENCES benchmark_tasks(id),
    attempt          INT          NOT NULL DEFAULT 1,
    status           VARCHAR(32)  NOT NULL DEFAULT 'PENDING',
    error_code       VARCHAR(128),
    note             TEXT,
    run_id           UUID,
    judge_run_id     UUID,
    judge_out        TEXT,
    judge_failed     BOOLEAN      NOT NULL DEFAULT FALSE,
    judge_cache_hit  BOOLEAN      NOT NULL DEFAULT FALSE,
    judge_pack_hash  VARCHAR(128),
    tok_in           BIGINT,
    tok_out          BIGINT,
    tok_cached       BIGINT,
    duration_ms      BIGINT,
    resource_version BIGINT       NOT NULL DEFAULT 0,
    CONSTRAINT pk_benchmark_suite_cells PRIMARY KEY (id),
    CONSTRAINT uq_benchmark_suite_cell UNIQUE (suite_id, variant_key, task_id)
);

CREATE INDEX idx_benchmark_suite_cells_suite ON benchmark_suite_cells (suite_id);
CREATE INDEX idx_benchmark_suite_cells_run ON benchmark_suite_cells (run_id);
CREATE INDEX idx_benchmark_suite_cells_judge_run ON benchmark_suite_cells (judge_run_id);
CREATE INDEX idx_benchmark_suite_cells_status ON benchmark_suite_cells (status);

CREATE TABLE benchmark_judge_cache (
    id          UUID         NOT NULL,
    task_hash   VARCHAR(128) NOT NULL,
    judge_flow  VARCHAR(512) NOT NULL,
    verdict     TEXT,
    created_at  TIMESTAMP WITH TIME ZONE NOT NULL,
    CONSTRAINT pk_benchmark_judge_cache PRIMARY KEY (id),
    CONSTRAINT uq_benchmark_judge_cache UNIQUE (task_hash, judge_flow)
);

CREATE TABLE benchmark_suite_task_attachments (
    id             UUID         NOT NULL,
    suite_id       UUID         NOT NULL REFERENCES benchmark_suites(id) ON DELETE CASCADE,
    task_id        UUID         NOT NULL REFERENCES benchmark_tasks(id),
    file_name      VARCHAR(200) NOT NULL,
    content_base64 TEXT         NOT NULL,
    CONSTRAINT pk_benchmark_suite_task_attachments PRIMARY KEY (id)
);

CREATE INDEX idx_benchmark_suite_task_attachments_suite ON benchmark_suite_task_attachments (suite_id);

ALTER TABLE projects ADD COLUMN bench_tasks_dir VARCHAR(2048);
