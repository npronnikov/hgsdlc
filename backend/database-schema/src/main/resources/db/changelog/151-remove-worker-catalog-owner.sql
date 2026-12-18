--liquibase formatted sql

--changeset hgd:151-remove-worker-catalog-owner-postgres dbms:postgresql context:!legacy-fixture
DELETE FROM workspace_cleanup_jobs WHERE target_kind = 'CATALOG_MIRROR';
ALTER TABLE workspace_cleanup_jobs DROP CONSTRAINT workspace_cleanup_jobs_target_kind_check;
ALTER TABLE workspace_cleanup_jobs ADD CONSTRAINT ck_workspace_cleanup_target_kind
    CHECK (target_kind IN ('RUN', 'BENCHMARK_EVIDENCE', 'ASSISTANT_CONVERSATION'));
DROP INDEX IF EXISTS uq_worker_catalog_owner;
ALTER TABLE run_workers DROP COLUMN IF EXISTS catalog_owner;

--changeset hgd:151-remove-worker-catalog-owner-h2 dbms:h2 context:!legacy-fixture
DELETE FROM workspace_cleanup_jobs WHERE target_kind = 'CATALOG_MIRROR';
EXECUTE IMMEDIATE (SELECT 'ALTER TABLE workspace_cleanup_jobs DROP CONSTRAINT "' || c.constraint_name || '"'
    FROM information_schema.check_constraints c
    JOIN information_schema.table_constraints t ON t.constraint_catalog = c.constraint_catalog
        AND t.constraint_schema = c.constraint_schema AND t.constraint_name = c.constraint_name
    WHERE UPPER(t.table_name) = 'WORKSPACE_CLEANUP_JOBS' AND c.check_clause LIKE '%CATALOG_MIRROR%');
ALTER TABLE workspace_cleanup_jobs ADD CONSTRAINT ck_workspace_cleanup_target_kind
    CHECK (target_kind IN ('RUN', 'BENCHMARK_EVIDENCE', 'ASSISTANT_CONVERSATION'));
DROP INDEX IF EXISTS uq_worker_catalog_owner;
ALTER TABLE run_workers DROP COLUMN IF EXISTS catalog_owner_key;
ALTER TABLE run_workers DROP COLUMN IF EXISTS catalog_owner;
DELETE FROM worker_runtime_locks WHERE lock_name = 'CATALOG_OWNER';
