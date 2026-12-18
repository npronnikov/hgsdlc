--liquibase formatted sql

--changeset hgd:142-worker-execution-v2-h2-locks dbms:h2 context:!legacy-fixture
CREATE TABLE IF NOT EXISTS worker_runtime_locks (
    lock_name varchar(32) PRIMARY KEY
);

INSERT INTO worker_runtime_locks (lock_name) VALUES ('SCHEDULE_LEADER'), ('CATALOG_OWNER') ON CONFLICT DO NOTHING;

--changeset hgd:142-worker-execution-v2-h2-clock dbms:h2 context:!legacy-fixture
-- H2 PostgreSQL mode fixes CURRENT_TIMESTAMP for the transaction. Lease checks need a fresh clock after locking.
CREATE ALIAS IF NOT EXISTS clock_timestamp FOR 'java.time.OffsetDateTime.now()';
