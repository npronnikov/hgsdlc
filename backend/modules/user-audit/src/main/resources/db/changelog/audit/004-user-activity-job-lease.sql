-- liquibase formatted sql


-- changeset audit:audit-004-job-lease
--preconditions onFail:MARK_RAN onError:HALT
--precondition-sql-check expectedResult:0 SELECT count(*) FROM information_schema.tables WHERE lower(table_name) = 'user_activity_job_lease'
-- Версия схемы записи у каждой строки журнала.
ALTER TABLE audit.user_activity_events ADD COLUMN schema_version INT DEFAULT 1;
UPDATE audit.user_activity_events SET schema_version = 1 WHERE schema_version IS NULL;
ALTER TABLE audit.user_activity_events ALTER COLUMN schema_version SET NOT NULL;
-- Аренда фоновой работы журнала: в один момент очистку ведёт один экземпляр.
-- Другой берёт аренду, когда её срок истёк; время у всех экземпляров — базы, а не их часов.
CREATE TABLE audit.user_activity_job_lease (
    job         VARCHAR(32)             PRIMARY KEY,
    holder      VARCHAR(128),
    lease_until TIMESTAMP WITH TIME ZONE NOT NULL
);
INSERT INTO audit.user_activity_job_lease (job, holder, lease_until) VALUES ('cleanup', NULL, CURRENT_TIMESTAMP);
