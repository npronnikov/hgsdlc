-- liquibase formatted sql

-- changeset run-worker-lab:cluster-schema
CREATE TABLE run_workers (
    worker_id varchar(64) PRIMARY KEY,
    incarnation_id uuid NOT NULL,
    endpoint varchar(255) NOT NULL,
    workspace_root text NOT NULL,
    capacity integer NOT NULL CHECK (capacity > 0),
    ready boolean NOT NULL,
    heartbeat_at timestamptz NOT NULL,
    registered_at timestamptz NOT NULL DEFAULT clock_timestamp()
);

ALTER TABLE runs ADD COLUMN worker_id varchar(64) REFERENCES run_workers(worker_id);
ALTER TABLE runs ADD COLUMN assignment_version bigint NOT NULL DEFAULT 0;
ALTER TABLE runs ADD COLUMN workspace_ready_hash varchar(64);
ALTER TABLE runs ADD COLUMN pending_gate_id uuid REFERENCES gate_instances(id) ON DELETE SET NULL;
ALTER TABLE runs ADD COLUMN stop_requested_by varchar(128);
ALTER TABLE runs ADD COLUMN stop_requested_at timestamptz;
CREATE INDEX idx_runs_worker_dispatch ON runs(worker_id, status, created_at);

CREATE TABLE run_repository_source (
    run_id uuid NOT NULL REFERENCES runs(id) ON DELETE CASCADE,
    alias varchar(255) NOT NULL,
    source_sha varchar(64) NOT NULL,
    PRIMARY KEY (run_id, alias)
);

CREATE TABLE run_gate_request (
    id uuid PRIMARY KEY,
    run_id uuid NOT NULL REFERENCES runs(id) ON DELETE CASCADE,
    gate_id uuid NOT NULL REFERENCES gate_instances(id) ON DELETE CASCADE,
    request_key uuid NOT NULL,
    actor_id uuid NOT NULL,
    ingress_worker varchar(64) NOT NULL REFERENCES run_workers(worker_id),
    action varchar(24) NOT NULL,
    expected_gate_version bigint NOT NULL,
    discussion_version bigint NOT NULL,
    request_hash char(64) NOT NULL,
    request_json text NOT NULL,
    state varchar(16) NOT NULL CHECK (state IN ('ACCEPTED', 'APPLIED', 'CONFLICT', 'CANCELLED')),
    accepted_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    applied_at timestamptz,
    UNIQUE (gate_id, request_key, actor_id, action)
);
CREATE UNIQUE INDEX uq_gate_request_accepted ON run_gate_request(gate_id) WHERE state='ACCEPTED';

CREATE TABLE run_input_blob (
    run_id uuid NOT NULL REFERENCES runs(id) ON DELETE CASCADE,
    request_id uuid NOT NULL REFERENCES run_gate_request(id) ON DELETE CASCADE,
    artifact_key varchar(255) NOT NULL,
    path varchar(2048) NOT NULL,
    scope varchar(16) NOT NULL,
    content bytea NOT NULL,
    sha256 char(64) NOT NULL,
    expected_previous_sha varchar(64) NOT NULL,
    PRIMARY KEY (request_id, artifact_key, path, scope)
);

CREATE TABLE run_launch_input (
    run_id uuid PRIMARY KEY REFERENCES runs(id) ON DELETE CASCADE,
    files_json text NOT NULL
);

CREATE TABLE run_effect (
    id uuid PRIMARY KEY,
    run_id uuid NOT NULL REFERENCES runs(id) ON DELETE CASCADE,
    node_execution_id uuid REFERENCES node_executions(id) ON DELETE CASCADE,
    assignment_version bigint NOT NULL,
    effect_kind varchar(20) NOT NULL,
    effect_key varchar(255) NOT NULL,
    state varchar(20) NOT NULL CHECK (state IN ('PERMITTED', 'CONFIRMED', 'UNKNOWN', 'CANCELLED')),
    evidence jsonb NOT NULL,
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    updated_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    UNIQUE (run_id, effect_kind, effect_key)
);

CREATE TABLE run_worker_trace (
    seq bigserial PRIMARY KEY,
    run_id uuid NOT NULL,
    worker_id text NOT NULL,
    event text NOT NULL,
    at timestamptz NOT NULL DEFAULT clock_timestamp(),
    condition text,
    before_row jsonb,
    after_row jsonb
);
CREATE INDEX idx_run_worker_trace_run ON run_worker_trace(run_id, seq);

-- changeset run-worker-lab:row-trace splitStatements:false
CREATE FUNCTION capture_run_worker_change() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE
    former jsonb := CASE WHEN TG_OP <> 'INSERT' THEN to_jsonb(OLD) END;
    current_row jsonb := CASE WHEN TG_OP <> 'DELETE' THEN to_jsonb(NEW) END;
    row_id uuid := coalesce(current_row ->> 'run_id', former ->> 'run_id', current_row ->> 'id', former ->> 'id')::uuid;
BEGIN
    IF former IS DISTINCT FROM current_row THEN
        INSERT INTO run_worker_trace(run_id, worker_id, event, before_row, after_row)
        VALUES (row_id, current_setting('application_name'), TG_TABLE_NAME || '.' || lower(TG_OP),
                former - 'content' - 'flow_snapshot_json' - 'request_json',
                current_row - 'content' - 'flow_snapshot_json' - 'request_json');
    END IF;
    RETURN NULL;
END;
$$;

-- changeset run-worker-lab:trace-tables
CREATE TRIGGER trace_runs AFTER INSERT OR UPDATE ON runs FOR EACH ROW EXECUTE FUNCTION capture_run_worker_change();
CREATE TRIGGER trace_node_executions AFTER INSERT OR UPDATE ON node_executions FOR EACH ROW EXECUTE FUNCTION capture_run_worker_change();
CREATE TRIGGER trace_gate_instances AFTER INSERT OR UPDATE ON gate_instances FOR EACH ROW EXECUTE FUNCTION capture_run_worker_change();
CREATE TRIGGER trace_run_repository AFTER INSERT OR UPDATE ON run_repositories FOR EACH ROW EXECUTE FUNCTION capture_run_worker_change();
CREATE TRIGGER trace_run_effect AFTER INSERT OR UPDATE ON run_effect FOR EACH ROW EXECUTE FUNCTION capture_run_worker_change();
CREATE TRIGGER trace_run_gate_request AFTER INSERT OR UPDATE ON run_gate_request FOR EACH ROW EXECUTE FUNCTION capture_run_worker_change();
CREATE TRIGGER trace_run_input_blob AFTER INSERT OR UPDATE ON run_input_blob FOR EACH ROW EXECUTE FUNCTION capture_run_worker_change();

-- changeset run-worker-lab:worker-pool-observation
ALTER TABLE run_workers ADD COLUMN executor_active integer NOT NULL DEFAULT 0;
ALTER TABLE run_workers ADD COLUMN executor_threads integer NOT NULL DEFAULT 0;
ALTER TABLE run_workers ADD COLUMN executor_queued integer NOT NULL DEFAULT 0;
ALTER TABLE run_workers ADD COLUMN executor_completed bigint NOT NULL DEFAULT 0;

-- changeset run-worker-lab:trace-runtime-artifacts
CREATE TRIGGER trace_artifact_versions AFTER INSERT OR UPDATE ON artifact_versions
    FOR EACH ROW EXECUTE FUNCTION capture_run_worker_change();
CREATE TRIGGER trace_run_repository_source AFTER INSERT OR UPDATE ON run_repository_source
    FOR EACH ROW EXECUTE FUNCTION capture_run_worker_change();

-- changeset run-worker-lab:crash-retry-lineage
ALTER TABLE runs ADD COLUMN retry_source_execution_id uuid REFERENCES node_executions(id) ON DELETE SET NULL;
ALTER TABLE node_executions ADD COLUMN retry_of_execution_id uuid REFERENCES node_executions(id) ON DELETE SET NULL;
ALTER TABLE run_effect ADD COLUMN last_delivery_decision_id uuid;

-- changeset run-worker-lab:external-gate-callback
ALTER TABLE external_gate_execution ADD COLUMN callback_result_json text;
ALTER TABLE external_gate_execution ADD COLUMN callback_received_by varchar(64);
CREATE TRIGGER trace_external_gate_execution AFTER INSERT OR UPDATE ON external_gate_execution
    FOR EACH ROW EXECUTE FUNCTION capture_run_worker_change();

-- changeset run-worker-lab:schedule-leader
ALTER TABLE run_workers ADD COLUMN schedule_leader boolean NOT NULL DEFAULT false;
CREATE UNIQUE INDEX uq_run_workers_schedule_leader ON run_workers(schedule_leader) WHERE schedule_leader;

-- changeset run-worker-lab:remove-repository-source
DROP TABLE run_repository_source;

-- changeset run-worker-lab:trace-transactions
ALTER TABLE run_worker_trace ADD COLUMN transaction_id text;
ALTER TABLE run_worker_trace ALTER COLUMN transaction_id SET DEFAULT pg_current_xact_id()::text;
CREATE INDEX idx_run_worker_trace_transaction ON run_worker_trace(transaction_id);

CREATE TABLE run_worker_trace_lock (
    transaction_id text NOT NULL DEFAULT pg_current_xact_id()::text,
    target text NOT NULL,
    mode text NOT NULL,
    acquired_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    held_ms bigint,
    PRIMARY KEY (transaction_id, target, mode)
);

-- changeset run-worker-lab:trace-lock-duration splitStatements:false
CREATE FUNCTION finish_run_worker_lock_trace() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF EXISTS (SELECT 1 FROM run_worker_trace WHERE transaction_id=NEW.transaction_id AND after_row IS NOT NULL) THEN
        UPDATE run_worker_trace_lock
        SET held_ms=greatest(0, floor(extract(epoch FROM clock_timestamp()-NEW.acquired_at)*1000))
        WHERE transaction_id=NEW.transaction_id AND target=NEW.target AND mode=NEW.mode;
    ELSE
        DELETE FROM run_worker_trace_lock
        WHERE transaction_id=NEW.transaction_id AND target=NEW.target AND mode=NEW.mode;
    END IF;
    RETURN NULL;
END;
$$;

CREATE CONSTRAINT TRIGGER finish_run_worker_lock_trace
    AFTER INSERT ON run_worker_trace_lock DEFERRABLE INITIALLY DEFERRED
    FOR EACH ROW EXECUTE FUNCTION finish_run_worker_lock_trace();

--changeset worker-lab:workspace-purge
CREATE TABLE lab_workspace_purge (
    run_id UUID NOT NULL,
    worker_id VARCHAR(255) NOT NULL,
    workspace_root TEXT NOT NULL,
    completed_at TIMESTAMPTZ,
    last_error TEXT,
    PRIMARY KEY (run_id,worker_id)
);
-- changeset run-worker-lab:cluster-settings-revision
CREATE TABLE lab_settings_revision (
    id boolean PRIMARY KEY CHECK(id),
    revision bigint NOT NULL DEFAULT 0 CHECK(revision>=0)
);
INSERT INTO lab_settings_revision(id,revision) VALUES(true,0);
ALTER TABLE run_workers ADD COLUMN settings_applied_revision bigint NOT NULL DEFAULT -1;
ALTER TABLE run_workers ADD COLUMN settings_applied_at timestamptz;
ALTER TABLE run_workers ADD COLUMN settings_apply_error text;

-- changeset run-worker-lab:cluster-services-ownership
CREATE TABLE lab_cluster_role (
    role_key varchar(64) PRIMARY KEY,
    worker_id varchar(64) NOT NULL REFERENCES run_workers(worker_id)
);
CREATE TABLE lab_assistant_assignment (
    conversation_id uuid PRIMARY KEY REFERENCES assistant_conversations(id) ON DELETE CASCADE,
    worker_id varchar(64) NOT NULL REFERENCES run_workers(worker_id),
    bound_run_id uuid,
    created_at timestamptz NOT NULL DEFAULT clock_timestamp()
);

-- changeset run-worker-lab:worker-metric-series
ALTER TABLE server_metric_samples ADD COLUMN worker_id varchar(64);
ALTER TABLE server_metric_samples ADD COLUMN incarnation_id uuid;
CREATE INDEX idx_server_metrics_worker_time ON server_metric_samples(worker_id,captured_at);

-- changeset run-worker-lab:benchmark-worker-ownership
ALTER TABLE benchmark_run_cases ADD COLUMN worker_id varchar(64) REFERENCES run_workers(worker_id);
UPDATE benchmark_run_cases c SET worker_id=r.worker_id FROM runs r
WHERE r.id=coalesce(c.source_run_id,c.candidate_run_id);
ALTER TABLE lab_workspace_purge ADD COLUMN target_kind varchar(32) NOT NULL DEFAULT 'RUN';
ALTER TABLE lab_workspace_purge DROP CONSTRAINT lab_workspace_purge_pkey;
ALTER TABLE lab_workspace_purge ADD PRIMARY KEY(run_id,worker_id,target_kind);

-- changeset run-worker-lab:operation-receipt-status
ALTER TABLE idempotency_keys ADD COLUMN response_status integer;
