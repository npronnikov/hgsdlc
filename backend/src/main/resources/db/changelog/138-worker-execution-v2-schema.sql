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

--changeset hgd:138-add-run-worker dbms:postgresql labels:run-owner
ALTER TABLE runs ADD COLUMN worker_id varchar(160) NOT NULL REFERENCES run_workers(worker_id);
CREATE INDEX idx_runs_worker_dispatch ON runs(worker_id, status, created_at);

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
