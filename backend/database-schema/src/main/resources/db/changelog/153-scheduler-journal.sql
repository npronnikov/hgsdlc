--liquibase formatted sql

-- Scheduler 17.0.0: official PostgreSQL schema. H2 in PostgreSQL compatibility mode accepts the same types.
--changeset hgd:153-db-scheduler-tasks dbms:postgresql,h2
CREATE TABLE scheduled_tasks (
    task_name text NOT NULL,
    task_instance text NOT NULL,
    task_data bytea,
    execution_time timestamp with time zone NOT NULL,
    picked boolean NOT NULL,
    picked_by text,
    last_success timestamp with time zone,
    last_failure timestamp with time zone,
    consecutive_failures int,
    last_heartbeat timestamp with time zone,
    version bigint NOT NULL,
    priority smallint,
    PRIMARY KEY (task_name, task_instance)
);
CREATE INDEX execution_time_idx ON scheduled_tasks (execution_time);
CREATE INDEX last_heartbeat_idx ON scheduled_tasks (last_heartbeat);
CREATE INDEX priority_execution_time_idx ON scheduled_tasks (priority DESC, execution_time ASC);

--changeset hgd:153-scheduler-job-executions dbms:postgresql,h2
CREATE TABLE scheduler_job_executions (
    invocation_id uuid PRIMARY KEY,
    job_name varchar(80) NOT NULL,
    instance_id varchar(170) NOT NULL,
    scheduled_for timestamp with time zone NOT NULL,
    target_kind varchar(16) NOT NULL CHECK (target_kind IN ('GLOBAL', 'WORKER')),
    worker_id varchar(160),
    incarnation_id uuid,
    state varchar(16) NOT NULL CHECK (state IN ('PENDING','RUNNING','SUCCEEDED','DEFERRED','FAILED')),
    attempt_generation int NOT NULL DEFAULT 0 CHECK (attempt_generation >= 0),
    started_at timestamp with time zone,
    last_heartbeat_at timestamp with time zone,
    lease_expires_at timestamp with time zone,
    finished_at timestamp with time zone,
    result_code varchar(80),
    result_summary text,
    advanced_at timestamp with time zone,
    CHECK ((target_kind = 'GLOBAL' AND worker_id IS NULL AND incarnation_id IS NULL)
        OR (target_kind = 'WORKER' AND worker_id IS NOT NULL)),
    CHECK (state <> 'RUNNING' OR (attempt_generation > 0 AND started_at IS NOT NULL
        AND last_heartbeat_at IS NOT NULL AND lease_expires_at IS NOT NULL
        AND (target_kind = 'GLOBAL' OR incarnation_id IS NOT NULL))),
    CHECK ((state IN ('PENDING','RUNNING') AND finished_at IS NULL AND result_code IS NULL AND result_summary IS NULL)
        OR (state IN ('SUCCEEDED','DEFERRED','FAILED') AND finished_at IS NOT NULL AND result_code IS NOT NULL AND result_summary IS NOT NULL)),
    CHECK (advanced_at IS NULL OR state IN ('SUCCEEDED','DEFERRED','FAILED'))
);
CREATE INDEX scheduler_execution_job_idx ON scheduler_job_executions (job_name, instance_id, scheduled_for);
CREATE INDEX scheduler_execution_retention_idx ON scheduler_job_executions (finished_at, advanced_at);

--changeset hgd:153-scheduler-delivery-attempts dbms:postgresql,h2
CREATE TABLE scheduler_delivery_attempts (
    id uuid PRIMARY KEY,
    invocation_id uuid NOT NULL REFERENCES scheduler_job_executions(invocation_id) ON DELETE CASCADE,
    action varchar(16) NOT NULL CHECK (action IN ('EXECUTE','STATUS','WAKE')),
    target_id varchar(160) NOT NULL,
    incarnation_id uuid NOT NULL,
    run_id uuid,
    sent_at timestamp with time zone NOT NULL,
    response_at timestamp with time zone,
    http_status int CHECK (http_status IS NULL OR (http_status >= 100 AND http_status <= 599)),
    outcome varchar(16) NOT NULL CHECK (outcome IN ('PENDING','ACCEPTED','SUCCEEDED','DEFERRED','FAILED','UNKNOWN')),
    error_code varchar(80),
    CHECK ((action = 'WAKE' AND run_id IS NOT NULL) OR (action <> 'WAKE' AND run_id IS NULL)),
    CHECK ((outcome = 'PENDING' AND response_at IS NULL AND http_status IS NULL AND error_code IS NULL)
        OR (outcome <> 'PENDING' AND response_at IS NOT NULL))
);
CREATE INDEX scheduler_delivery_invocation_idx ON scheduler_delivery_attempts (invocation_id, sent_at);


--changeset hgd:153-scheduler-clear-obsolete-leader dbms:postgresql,h2
UPDATE run_workers SET schedule_leader = FALSE WHERE schedule_leader = TRUE;
