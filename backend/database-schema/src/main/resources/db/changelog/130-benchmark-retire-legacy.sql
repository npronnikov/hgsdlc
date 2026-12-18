--liquibase formatted sql
--changeset hgd:130-benchmark-retire-legacy
--preconditions onFail:HALT
--precondition-sql-check expectedResult:0 SELECT (SELECT COUNT(*) FROM benchmark_suites WHERE status='RUNNING') + (SELECT COUNT(*) FROM benchmark_suite_cells WHERE status IN ('PENDING','RUNNING','EVALUATING'))
DROP TABLE benchmark_suite_task_attachments;
DROP TABLE benchmark_suite_cells;
DROP TABLE benchmark_judge_cache;
DROP TABLE benchmark_suites;
DROP TABLE benchmark_tasks;
ALTER TABLE projects DROP COLUMN bench_tasks_dir;
