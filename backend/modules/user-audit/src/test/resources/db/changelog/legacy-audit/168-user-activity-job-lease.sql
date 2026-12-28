-- liquibase formatted sql

-- changeset audit:168-user-activity-job-lease
-- Версия схемы записи у каждой строки журнала.
ALTER TABLE user_activity_events ADD COLUMN schema_version INT DEFAULT 1;
UPDATE user_activity_events SET schema_version = 1 WHERE schema_version IS NULL;
ALTER TABLE user_activity_events ALTER COLUMN schema_version SET NOT NULL;
-- Аренда фоновой работы журнала: в один момент очистку ведёт один экземпляр.
CREATE TABLE user_activity_job_lease (
    job         VARCHAR(32)             PRIMARY KEY,
    holder      VARCHAR(128),
    lease_until TIMESTAMP WITH TIME ZONE NOT NULL
);
INSERT INTO user_activity_job_lease (job, holder, lease_until) VALUES ('cleanup', NULL, CURRENT_TIMESTAMP);
