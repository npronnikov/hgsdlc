--liquibase formatted sql

--changeset hgd:138-create-run-worker-registry dbms:postgresql
CREATE TABLE run_workers (
    worker_id varchar(160) PRIMARY KEY,
    incarnation_id uuid NOT NULL,
    endpoint_uri text NOT NULL,
    state varchar(20) NOT NULL CHECK (state IN ('STARTING', 'READY', 'DRAINING', 'UNREACHABLE')),
    last_heartbeat_at timestamptz NOT NULL,
    capacity integer NOT NULL CHECK (capacity >= 0),
    workspace_root text NOT NULL,
    execution_profile_key varchar(255) NOT NULL,
    settings_applied_revision bigint NOT NULL DEFAULT -1,
    schedule_leader boolean NOT NULL DEFAULT false,
    catalog_owner boolean NOT NULL DEFAULT false,
    settings_apply_json text
);

CREATE UNIQUE INDEX uq_worker_schedule_leader ON run_workers(schedule_leader) WHERE schedule_leader;
CREATE UNIQUE INDEX uq_worker_catalog_owner ON run_workers(catalog_owner) WHERE catalog_owner;

--changeset hgd:138-add-operation-response-status
ALTER TABLE idempotency_keys ADD COLUMN response_status integer;

--changeset hgd:138-create-run-input-files dbms:postgresql,h2 labels:run-input-files
CREATE TABLE run_input_files (
    run_id uuid NOT NULL REFERENCES runs(id) ON DELETE CASCADE,
    source_id uuid NOT NULL,
    file_no integer NOT NULL CHECK (file_no >= 0),
    gate_id uuid REFERENCES gate_instances(id) ON DELETE CASCADE,
    file_name varchar(1024) NOT NULL,
    content bytea NOT NULL,
    PRIMARY KEY (run_id, source_id, file_no),
    CHECK (gate_id IS NOT NULL OR source_id = run_id)
);
CREATE INDEX idx_run_input_files_gate ON run_input_files(gate_id);
--rollback DROP TABLE run_input_files;

--changeset hgd:138-add-pending-gate-reference dbms:postgresql,h2 labels:run-pending-gate
ALTER TABLE runs ADD COLUMN pending_gate_id uuid REFERENCES gate_instances(id) ON DELETE SET NULL;
--rollback ALTER TABLE runs DROP COLUMN pending_gate_id;

--changeset hgd:138-add-publish-remote-expectation dbms:postgresql,h2 labels:run-push-intent
ALTER TABLE run_repositories ADD COLUMN push_expected_remote_sha varchar(64);
--rollback ALTER TABLE run_repositories DROP COLUMN push_expected_remote_sha;

--changeset hgd:138-bind-worker-workspace-postgresql dbms:postgresql
ALTER TABLE run_workers ADD COLUMN workspace_binding_id uuid;

--changeset hgd:138-create-run-worker-registry-h2 dbms:h2 context:@worker-v2-schema
CREATE TABLE run_workers (
    worker_id varchar(160) PRIMARY KEY,
    incarnation_id uuid NOT NULL,
    endpoint_uri text NOT NULL,
    state varchar(20) NOT NULL CHECK (state IN ('STARTING', 'READY', 'DRAINING', 'UNREACHABLE')),
    last_heartbeat_at timestamp with time zone NOT NULL,
    capacity integer NOT NULL CHECK (capacity >= 0),
    workspace_root text NOT NULL,
    execution_profile_key varchar(255) NOT NULL,
    settings_applied_revision bigint NOT NULL DEFAULT -1,
    schedule_leader boolean NOT NULL DEFAULT false,
    catalog_owner boolean NOT NULL DEFAULT false,
    settings_apply_json text,
    schedule_leader_key integer GENERATED ALWAYS AS (CASE WHEN schedule_leader THEN 1 ELSE NULL END),
    catalog_owner_key integer GENERATED ALWAYS AS (CASE WHEN catalog_owner THEN 1 ELSE NULL END)
);
CREATE UNIQUE INDEX uq_worker_schedule_leader ON run_workers(schedule_leader_key);
CREATE UNIQUE INDEX uq_worker_catalog_owner ON run_workers(catalog_owner_key);

--changeset hgd:138-bind-worker-workspace-h2 dbms:h2 context:@worker-v2-schema
ALTER TABLE run_workers ADD COLUMN workspace_binding_id uuid;

--changeset hgd:138-register-legacy-history-owner dbms:postgresql,h2 context:@worker-v2-schema
-- The archive can own foreign keys but has no workspace, capacity, or live endpoint.
INSERT INTO run_workers (worker_id, incarnation_id, endpoint_uri, state, last_heartbeat_at, capacity,
    workspace_root, execution_profile_key)
SELECT '_internal.worker_v1_history', CAST('00000000-0000-0000-0000-000000000001' AS uuid),
    'http://worker-v1-history.invalid', 'UNREACHABLE', CURRENT_TIMESTAMP, 0, 'unavailable', 'legacy'
WHERE (EXISTS (SELECT 1 FROM runs) OR EXISTS (SELECT 1 FROM benchmark_run_cases))
    AND NOT EXISTS (SELECT 1 FROM system_settings WHERE setting_key = '_internal.worker_execution_v2_cutover')
    AND NOT EXISTS (SELECT 1 FROM run_workers WHERE worker_id = '_internal.worker_v1_history');

--changeset hgd:138-add-run-worker dbms:postgresql labels:run-owner
--validCheckSum: 9:787f1f5a3f366b4d7df08e233faa332c
ALTER TABLE runs ADD COLUMN IF NOT EXISTS worker_id varchar(160) DEFAULT '_internal.worker_v1_history'
    NOT NULL REFERENCES run_workers(worker_id);
ALTER TABLE runs ALTER COLUMN worker_id DROP DEFAULT;
CREATE INDEX IF NOT EXISTS idx_runs_worker_dispatch ON runs(worker_id, status, created_at);

--changeset hgd:138-add-run-worker-h2 dbms:h2 context:@worker-v2-schema
--validCheckSum: 9:787f1f5a3f366b4d7df08e233faa332c
ALTER TABLE runs ADD COLUMN IF NOT EXISTS worker_id varchar(160) DEFAULT '_internal.worker_v1_history'
    NOT NULL REFERENCES run_workers(worker_id);
ALTER TABLE runs ALTER COLUMN worker_id DROP DEFAULT;
CREATE INDEX IF NOT EXISTS idx_runs_worker_dispatch ON runs(worker_id, status, created_at);

--changeset hgd:138-run-input-file-lob-h2 dbms:h2 context:@worker-v2-schema
ALTER TABLE run_input_files ALTER COLUMN content BINARY LARGE OBJECT;

--changeset hgd:138-create-workspace-cleanup-jobs dbms:postgresql,h2 context:@worker-v2-schema
CREATE TABLE workspace_cleanup_jobs (
    worker_id varchar(160) NOT NULL REFERENCES run_workers(worker_id),
    target_kind varchar(32) NOT NULL CHECK (target_kind IN
        ('RUN', 'BENCHMARK_EVIDENCE', 'ASSISTANT_CONVERSATION', 'CATALOG_MIRROR')),
    target_key varchar(512) NOT NULL CHECK (length(target_key) > 0),
    path text NOT NULL,
    last_error text,
    PRIMARY KEY (worker_id, target_kind, target_key)
);

--changeset hgd:138-create-agent-model-catalog dbms:postgresql,h2 context:@worker-v2-schema
CREATE TABLE agent_model_catalog (
    profile_key varchar(255) PRIMARY KEY,
    catalog_revision bigint NOT NULL DEFAULT 0 CHECK (catalog_revision >= 0),
    snapshot_json text,
    refresh_json text
);

--changeset hgd:138-add-assistant-owner dbms:postgresql,h2 context:@worker-v2-schema
ALTER TABLE assistant_conversations ADD COLUMN worker_id varchar(160) REFERENCES run_workers(worker_id);
ALTER TABLE assistant_conversations ADD COLUMN bound_run_id uuid;
ALTER TABLE assistant_conversations ADD CONSTRAINT chk_assistant_bound_run_owner
    CHECK (bound_run_id IS NULL OR worker_id IS NOT NULL);

--changeset hgd:138-add-benchmark-case-owner dbms:postgresql,h2 context:@worker-v2-schema
--validCheckSum: 9:9c9f047c97d6be3b82960899dad029be
ALTER TABLE benchmark_run_cases ADD COLUMN IF NOT EXISTS worker_id varchar(160) DEFAULT '_internal.worker_v1_history'
    NOT NULL REFERENCES run_workers(worker_id);
ALTER TABLE benchmark_run_cases ALTER COLUMN worker_id DROP DEFAULT;

--changeset hgd:138-add-external-gate-callback-result dbms:postgresql,h2 context:@worker-v2-schema
ALTER TABLE external_gate_execution ADD COLUMN callback_result_json text;

--changeset hgd:138-add-schedule-pending-fire dbms:postgresql,h2 context:@worker-v2-schema
ALTER TABLE run_schedules ADD COLUMN pending_fire_at timestamp with time zone;

--changeset hgd:138-rename-worker-metrics dbms:postgresql,h2 context:@worker-v2-schema
--validCheckSum: 9:b850044f55d04e7fadde1c354e65aa25
ALTER TABLE IF EXISTS server_metric_samples RENAME TO worker_metric_samples;
ALTER TABLE worker_metric_samples ADD COLUMN IF NOT EXISTS worker_id varchar(160)
    DEFAULT '_internal.worker_v1_history' NOT NULL;
ALTER TABLE worker_metric_samples ADD COLUMN IF NOT EXISTS incarnation_id uuid
    DEFAULT '00000000-0000-0000-0000-000000000001' NOT NULL;
ALTER TABLE worker_metric_samples ALTER COLUMN worker_id DROP DEFAULT;
ALTER TABLE worker_metric_samples ALTER COLUMN incarnation_id DROP DEFAULT;
DROP INDEX IF EXISTS idx_server_metric_samples_captured_at;
CREATE INDEX IF NOT EXISTS idx_worker_metrics_worker_time ON worker_metric_samples(worker_id, captured_at);

--changeset hgd:138-mark-worker-execution-v2-schema dbms:postgresql,h2 context:@worker-v2-schema
INSERT INTO system_settings (setting_key, setting_value, updated_at, updated_by)
VALUES ('_internal.worker_execution_v2_schema', '1', CURRENT_TIMESTAMP, 'system');

--changeset hgd:138-mark-worker-execution-v2-compatibility dbms:postgresql,h2 context:@worker-v2-schema
INSERT INTO system_settings (setting_key, setting_value, updated_at, updated_by)
VALUES ('_internal.worker_execution_v2_compatibility', '1', CURRENT_TIMESTAMP, 'system');
