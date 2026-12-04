--liquibase formatted sql
--changeset worker-lab:1
CREATE SCHEMA lab_runtime;
CREATE TABLE lab_runtime.lab_identity (id boolean PRIMARY KEY CHECK (id), created_at timestamptz NOT NULL DEFAULT clock_timestamp());
INSERT INTO lab_runtime.lab_identity(id) VALUES (true);
CREATE TABLE lab_runtime.projects (
    id uuid PRIMARY KEY,
    parallel_allowed boolean NOT NULL
);
CREATE TABLE lab_runtime.run_workers (
    worker_id text PRIMARY KEY,
    incarnation_id uuid NOT NULL,
    advertised_url text NOT NULL,
    volume_id uuid NOT NULL,
    status text NOT NULL CHECK (status IN ('STARTING','READY','UNREACHABLE')),
    capacity integer NOT NULL CHECK (capacity > 0),
    heartbeat_at timestamptz NOT NULL DEFAULT clock_timestamp()
);
CREATE TABLE lab_runtime.runs (
    id uuid PRIMARY KEY,
    project_id uuid NOT NULL REFERENCES lab_runtime.projects,
    worker_id text NOT NULL REFERENCES lab_runtime.run_workers,
    assignment_version bigint NOT NULL DEFAULT 1,
    status text NOT NULL,
    position text NOT NULL DEFAULT 'AI1',
    session_mode text NOT NULL,
    feature text NOT NULL,
    manifest jsonb,
    active_attempt uuid,
    shared_session uuid,
    gate_id uuid,
    continuation_gate_id uuid,
    context text,
    retry_of uuid,
    stop_actor text,
    error text,
    queued_at timestamptz NOT NULL DEFAULT clock_timestamp()
);
CREATE INDEX lab_run_queue ON lab_runtime.runs(worker_id, status, queued_at, id);
CREATE TABLE lab_runtime.run_repositories (
    run_id uuid NOT NULL REFERENCES lab_runtime.runs,
    alias text NOT NULL,
    base_sha text NOT NULL,
    PRIMARY KEY(run_id, alias)
);
CREATE TABLE lab_runtime.node_executions (
    id uuid PRIMARY KEY,
    run_id uuid NOT NULL REFERENCES lab_runtime.runs,
    position text NOT NULL,
    worker_incarnation uuid NOT NULL,
    tick_id uuid NOT NULL,
    session_id uuid,
    retry_of uuid REFERENCES lab_runtime.node_executions,
    status text NOT NULL,
    started_at timestamptz NOT NULL DEFAULT clock_timestamp()
);
CREATE TABLE lab_runtime.gate_instances (
    id uuid PRIMARY KEY,
    run_id uuid NOT NULL REFERENCES lab_runtime.runs,
    execution_id uuid REFERENCES lab_runtime.node_executions,
    kind text NOT NULL,
    version bigint NOT NULL DEFAULT 1,
    status text NOT NULL DEFAULT 'OPEN',
    prompt text NOT NULL,
    decision text,
    decided_by text,
    discussion_version bigint NOT NULL DEFAULT 0
);
CREATE TABLE lab_runtime.gate_messages (
    id uuid PRIMARY KEY,
    gate_id uuid NOT NULL REFERENCES lab_runtime.gate_instances,
    actor text NOT NULL,
    body text NOT NULL,
    created_at timestamptz NOT NULL DEFAULT clock_timestamp()
);
CREATE TABLE lab_runtime.run_input_blob (
    gate_id uuid PRIMARY KEY REFERENCES lab_runtime.gate_instances,
    bytes bytea NOT NULL,
    digest text NOT NULL
);
CREATE TABLE lab_runtime.artifact_versions (
    gate_id uuid PRIMARY KEY REFERENCES lab_runtime.gate_instances,
    path text NOT NULL,
    digest text NOT NULL
);
CREATE TABLE lab_runtime.idempotency_keys (
    actor text NOT NULL,
    request_key uuid NOT NULL,
    fingerprint text NOT NULL,
    response jsonb,
    PRIMARY KEY(actor, request_key)
);
CREATE TABLE lab_runtime.run_effect (
    run_id uuid NOT NULL REFERENCES lab_runtime.runs,
    effect_key text NOT NULL,
    wanted_sha text NOT NULL,
    previous_sha text NOT NULL,
    state text NOT NULL,
    PRIMARY KEY(run_id,effect_key)
);
CREATE TABLE lab_runtime.run_events (
    seq bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    run_id uuid NOT NULL REFERENCES lab_runtime.runs,
    worker_id text NOT NULL,
    incarnation_id uuid NOT NULL,
    event text NOT NULL,
    detail text,
    at timestamptz NOT NULL DEFAULT clock_timestamp()
);

--changeset worker-lab:2
INSERT INTO lab_runtime.projects(id,parallel_allowed)
VALUES ('f0b82534-5339-4ca0-b70f-1c2d7d2721fc',true);

--changeset worker-lab:3 splitStatements:false
DO $$
BEGIN
    IF EXISTS (SELECT FROM pg_roles WHERE rolname='lab_observer') THEN
        GRANT USAGE ON SCHEMA lab_runtime TO lab_observer;
    END IF;
END
$$;

--changeset worker-lab:4
CREATE TABLE lab_runtime.gate_review_cycles (
    id uuid PRIMARY KEY,
    gate_id uuid NOT NULL UNIQUE REFERENCES lab_runtime.gate_instances,
    version bigint NOT NULL DEFAULT 1,
    state text NOT NULL DEFAULT 'OPEN'
);
CREATE TABLE lab_runtime.gate_review_votes (
    cycle_id uuid NOT NULL REFERENCES lab_runtime.gate_review_cycles,
    role_name text NOT NULL,
    actor text NOT NULL,
    decision text NOT NULL,
    reason text,
    PRIMARY KEY(cycle_id, role_name)
);

--changeset worker-lab:5
ALTER TABLE lab_runtime.run_workers DROP CONSTRAINT run_workers_capacity_check;
ALTER TABLE lab_runtime.run_workers ADD CONSTRAINT run_workers_capacity_check CHECK (capacity >= 0);

--changeset worker-lab:6
ALTER TABLE lab_runtime.runs ADD COLUMN adjacent_ai boolean NOT NULL DEFAULT false;

--changeset worker-lab:7 splitStatements:false
ALTER TABLE lab_runtime.run_events ADD COLUMN snapshot jsonb;
CREATE INDEX lab_run_events_by_run ON lab_runtime.run_events(run_id, seq DESC);

CREATE FUNCTION lab_runtime.capture_run_event_snapshot() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
    SELECT jsonb_build_object(
        'runs', jsonb_build_array(to_jsonb(r) - 'feature' - 'context'),
        'projects', (SELECT jsonb_agg(to_jsonb(p)) FROM lab_runtime.projects p WHERE p.id = r.project_id),
        'run_workers', (
            SELECT jsonb_agg(to_jsonb(w) ORDER BY w.worker_id)
            FROM lab_runtime.run_workers w WHERE w.worker_id IN (r.worker_id, NEW.worker_id)
        ),
        'run_repositories', (
            SELECT jsonb_agg(to_jsonb(rr) ORDER BY rr.alias)
            FROM lab_runtime.run_repositories rr WHERE rr.run_id = r.id
        ),
        'node_executions', (
            SELECT jsonb_agg(to_jsonb(n) ORDER BY n.started_at, n.id)
            FROM lab_runtime.node_executions n WHERE n.run_id = r.id
        ),
        'gate_instances', (
            SELECT jsonb_agg(to_jsonb(g) - 'prompt' ORDER BY g.id)
            FROM lab_runtime.gate_instances g WHERE g.run_id = r.id
        ),
        'gate_messages', (
            SELECT jsonb_agg(to_jsonb(m) - 'body' ORDER BY m.created_at, m.id)
            FROM lab_runtime.gate_messages m JOIN lab_runtime.gate_instances g ON g.id = m.gate_id WHERE g.run_id = r.id
        ),
        'gate_review_cycles', (
            SELECT jsonb_agg(to_jsonb(c) ORDER BY c.id)
            FROM lab_runtime.gate_review_cycles c JOIN lab_runtime.gate_instances g ON g.id = c.gate_id
            WHERE g.run_id = r.id
        ),
        'gate_review_votes', (
            SELECT jsonb_agg(to_jsonb(v) - 'reason' ORDER BY v.cycle_id, v.role_name)
            FROM lab_runtime.gate_review_votes v JOIN lab_runtime.gate_review_cycles c ON c.id = v.cycle_id
            JOIN lab_runtime.gate_instances g ON g.id = c.gate_id WHERE g.run_id = r.id
        ),
        'run_input_blob', (
            SELECT jsonb_agg(jsonb_build_object('gate_id', b.gate_id, 'digest', b.digest,
                'byte_count', octet_length(b.bytes)) ORDER BY b.gate_id)
            FROM lab_runtime.run_input_blob b JOIN lab_runtime.gate_instances g ON g.id = b.gate_id
            WHERE g.run_id = r.id
        ),
        'artifact_versions', (
            SELECT jsonb_agg(to_jsonb(a) ORDER BY a.gate_id)
            FROM lab_runtime.artifact_versions a JOIN lab_runtime.gate_instances g ON g.id = a.gate_id
            WHERE g.run_id = r.id
        ),
        'run_effect', (
            SELECT jsonb_agg(to_jsonb(e) ORDER BY e.effect_key)
            FROM lab_runtime.run_effect e WHERE e.run_id = r.id
        )
    )
    INTO NEW.snapshot
    FROM lab_runtime.runs r WHERE r.id = NEW.run_id;
    RETURN NEW;
END;
$$;

CREATE TRIGGER capture_run_event_snapshot
BEFORE INSERT ON lab_runtime.run_events
FOR EACH ROW EXECUTE FUNCTION lab_runtime.capture_run_event_snapshot();

--changeset worker-lab:8
DROP TRIGGER capture_run_event_snapshot ON lab_runtime.run_events;
CREATE TRIGGER capture_run_event_snapshot
BEFORE INSERT ON lab_runtime.run_events
FOR EACH ROW
WHEN (NEW.event NOT IN ('CREATE_REQUEST_RECEIVED', 'WORKER_POOL_EVALUATED'))
EXECUTE FUNCTION lab_runtime.capture_run_event_snapshot();

--changeset worker-lab:9
ALTER TABLE lab_runtime.runs ALTER COLUMN worker_id DROP NOT NULL;
ALTER TABLE lab_runtime.runs ADD CONSTRAINT lab_run_assignment CHECK (
    (worker_id IS NOT NULL AND assignment_version > 0 AND status <> 'WAITING_PROJECT') OR
    (worker_id IS NULL AND assignment_version = 0 AND status IN ('WAITING_PROJECT', 'CANCELLED'))
);
CREATE INDEX lab_project_waiters ON lab_runtime.runs(project_id, queued_at, id) WHERE status = 'WAITING_PROJECT';
CREATE INDEX lab_project_active_runs ON lab_runtime.runs(project_id)
    WHERE status NOT IN ('WAITING_PROJECT', 'COMPLETED', 'CANCELLED', 'FAILED');
ALTER TABLE lab_runtime.run_repositories ADD COLUMN source_ref text NOT NULL DEFAULT 'refs/heads/main';
ALTER TABLE lab_runtime.run_repositories ALTER COLUMN base_sha DROP NOT NULL;
INSERT INTO lab_runtime.projects(id,parallel_allowed)
VALUES ('f0b82534-5339-4ca0-b70f-1c2d7d2721fd',false);

--changeset worker-lab:10
DROP TRIGGER capture_run_event_snapshot ON lab_runtime.run_events;
CREATE TRIGGER capture_run_event_snapshot
BEFORE INSERT ON lab_runtime.run_events
FOR EACH ROW
WHEN (NEW.event NOT IN ('CREATE_REQUEST_RECEIVED', 'CREATE_RUN_COMMAND_VALIDATED', 'WORKER_POOL_EVALUATED'))
EXECUTE FUNCTION lab_runtime.capture_run_event_snapshot();

--changeset worker-lab:11
ALTER TABLE lab_runtime.runs
    ADD COLUMN resource_version bigint NOT NULL DEFAULT 0,
    ADD COLUMN created_by text,
    ADD COLUMN created_at timestamptz;
UPDATE lab_runtime.runs r SET created_by = e.detail, created_at = e.at
FROM (
    SELECT DISTINCT ON (run_id) run_id, detail, at
    FROM lab_runtime.run_events
    WHERE event IN ('CREATE_REQUEST_RECEIVED', 'CREATED', 'WAITING_PROJECT')
    ORDER BY run_id, seq
) e WHERE e.run_id = r.id;
UPDATE lab_runtime.runs SET created_at=queued_at WHERE created_at IS NULL;
ALTER TABLE lab_runtime.runs ALTER COLUMN created_at SET NOT NULL;
ALTER TABLE lab_runtime.runs ALTER COLUMN created_at SET DEFAULT clock_timestamp();

--changeset worker-lab:12 splitStatements:false
CREATE FUNCTION lab_runtime.bump_run_resource_version() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    NEW.resource_version := OLD.resource_version + 1;
    RETURN NEW;
END;
$$;
CREATE TRIGGER bump_run_resource_version BEFORE UPDATE ON lab_runtime.runs
FOR EACH ROW EXECUTE FUNCTION lab_runtime.bump_run_resource_version();

--changeset worker-lab:13
ALTER TABLE lab_runtime.gate_review_cycles
    ADD COLUMN initial_verdict text,
    ADD COLUMN comment text,
    ADD COLUMN instruction text,
    ADD COLUMN review_comments_included boolean NOT NULL DEFAULT false;

--changeset worker-lab:14
ALTER TABLE lab_runtime.runs ADD COLUMN flow_canonical_name text NOT NULL DEFAULT 'run-worker-lab';
UPDATE lab_runtime.runs SET flow_canonical_name='run-worker-lab-followup' WHERE adjacent_ai;
ALTER TABLE lab_runtime.runs
    ALTER COLUMN flow_canonical_name DROP DEFAULT,
    DROP COLUMN adjacent_ai,
    DROP COLUMN stop_actor,
    DROP COLUMN continuation_gate_id,
    DROP COLUMN manifest;

ALTER TABLE lab_runtime.node_executions DROP COLUMN worker_incarnation;

UPDATE lab_runtime.run_events e SET detail=e.detail || ' ' || g.decided_by
FROM lab_runtime.gate_instances g
WHERE e.run_id=g.run_id AND e.event='GATE_ACCEPTED'
    AND e.detail=g.id::text || ' ' || g.decision AND g.decided_by IS NOT NULL;
ALTER TABLE lab_runtime.gate_instances DROP COLUMN decided_by;
