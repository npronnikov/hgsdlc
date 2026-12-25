-- liquibase formatted sql

-- changeset audit:audit-001-schema
-- Журнал действий живёт в отдельной схеме audit. Этот changelog ведёт журнал отдельно от схемы
-- платформы: в той же базе (по умолчанию) или в отдельной физической базе (AUDIT_DB_URL и соседние
-- переменные). История журнала миграций платформы его не касается.
CREATE SCHEMA IF NOT EXISTS audit;
