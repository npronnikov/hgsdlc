--liquibase formatted sql
--changeset hgd:129-benchmark-dispatch-lease
ALTER TABLE benchmark_run_cases ADD COLUMN dispatch_token UUID;
ALTER TABLE benchmark_run_cases ADD COLUMN dispatch_lease_until TIMESTAMP WITH TIME ZONE;
CREATE INDEX idx_benchmark_cases_lease ON benchmark_run_cases(status, dispatch_lease_until);
