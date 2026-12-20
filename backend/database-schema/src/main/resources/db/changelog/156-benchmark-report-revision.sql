-- liquibase formatted sql

--changeset hgd:156-benchmark-report-revision
ALTER TABLE benchmark_runs ADD COLUMN report_checked_resource_version BIGINT;

--changeset hgd:156-benchmark-report-pending-index dbms:postgresql
CREATE INDEX idx_benchmark_report_pending ON benchmark_runs(id)
WHERE status = 'COMPLETED'
  AND (report_checked_resource_version IS NULL OR report_checked_resource_version <> resource_version);
