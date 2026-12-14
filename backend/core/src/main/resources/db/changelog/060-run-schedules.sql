--liquibase formatted sql

--changeset hgd:060-run-schedules
CREATE TABLE run_schedules (
    id UUID PRIMARY KEY,
    project_id UUID NOT NULL,
    flow_canonical_name VARCHAR(255) NOT NULL,
    target_branch VARCHAR(255) NOT NULL,
    feature_request TEXT NOT NULL,
    ai_session_mode VARCHAR(64) NOT NULL,
    publish_mode VARCHAR(16) NOT NULL,
    gate_mode VARCHAR(32) NOT NULL,
    work_branch VARCHAR(255),
    pr_commit_strategy VARCHAR(32),
    env_json TEXT,
    debug_mode BOOLEAN NOT NULL DEFAULT FALSE,
    cron_expr VARCHAR(128) NOT NULL,
    timezone VARCHAR(64) NOT NULL,
    overlap_strategy VARCHAR(32) NOT NULL,
    status VARCHAR(16) NOT NULL,
    queue_one_pending BOOLEAN NOT NULL DEFAULT FALSE,
    next_fire_at TIMESTAMP,
    last_fire_at TIMESTAMP,
    last_run_id UUID,
    last_run_status VARCHAR(32),
    created_by VARCHAR(128) NOT NULL,
    created_at TIMESTAMP NOT NULL,
    updated_at TIMESTAMP NOT NULL,
    resource_version BIGINT NOT NULL
);

ALTER TABLE run_schedules
    ADD CONSTRAINT chk_run_schedules_status
    CHECK (status IN ('ACTIVE', 'PAUSED'));

ALTER TABLE run_schedules
    ADD CONSTRAINT chk_run_schedules_overlap
    CHECK (overlap_strategy IN ('SKIP', 'QUEUE_ONE', 'START_ANYWAY'));

ALTER TABLE runs ADD COLUMN schedule_id UUID;
ALTER TABLE runs ADD COLUMN scheduled_for TIMESTAMP;

CREATE INDEX idx_run_schedules_due ON run_schedules(status, next_fire_at);
CREATE INDEX idx_run_schedules_project_created_at ON run_schedules(project_id, created_at DESC);
CREATE INDEX idx_runs_schedule_id_created_at ON runs(schedule_id, created_at DESC);
