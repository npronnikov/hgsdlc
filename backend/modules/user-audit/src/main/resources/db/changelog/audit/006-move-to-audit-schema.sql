-- liquibase formatted sql


-- changeset audit:audit-006-move-postgresql dbms:postgresql
--preconditions onFail:MARK_RAN onError:HALT
--precondition-sql-check expectedResult:1 SELECT count(*) FROM information_schema.tables WHERE lower(table_name) = 'user_activity_events' AND lower(table_schema) = lower(CURRENT_SCHEMA)
-- Журнал вёл прежний выпуск в основной схеме базы: таблицы, индексы, последовательность и строки
-- переносятся в audit одной командой. Таблиц в основной схеме нет (свежая база или перенос уже
-- выполнен) — изменения помечаются выполненными и ничего не трогают.
ALTER TABLE user_activity_events SET SCHEMA audit;
ALTER TABLE user_activity_job_lease SET SCHEMA audit;
ALTER SEQUENCE user_activity_event_seq SET SCHEMA audit;
-- умолчание колонки хранит имя последовательности без схемы и ищет её по search_path: указываем схему явно
ALTER TABLE audit.user_activity_events ALTER COLUMN seq SET DEFAULT nextval('audit.user_activity_event_seq');
-- строка прежнего выпуска записана в момент события: её временем записи считается occurred_at;
-- details были текстом — становятся jsonb, пустые — пустым объектом
ALTER TABLE audit.user_activity_events ADD COLUMN stored_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP;
UPDATE audit.user_activity_events SET stored_at = occurred_at;
ALTER TABLE audit.user_activity_events ALTER COLUMN details_json TYPE JSONB USING COALESCE(NULLIF(details_json, ''), '{}')::jsonb;
ALTER TABLE audit.user_activity_events ALTER COLUMN details_json SET DEFAULT '{}'::jsonb;
ALTER TABLE audit.user_activity_events ALTER COLUMN details_json SET NOT NULL;
CREATE INDEX IF NOT EXISTS idx_uae_stored ON audit.user_activity_events (event_type, stored_at);
-- changeset audit:audit-006-move-h2 dbms:h2
--preconditions onFail:MARK_RAN onError:HALT
--precondition-sql-check expectedResult:1 SELECT count(*) FROM information_schema.tables WHERE lower(table_name) = 'user_activity_events' AND lower(table_schema) = lower(CURRENT_SCHEMA)
-- То же для H2: таблицу нельзя перенести из схемы в схему — создаём копию в audit, переносим строки,
-- прежние таблицы и последовательность удаляем. Последовательность продолжается с номера последней строки.
CREATE SEQUENCE audit.user_activity_event_seq START WITH (SELECT COALESCE(MAX(seq), 0) + 1 FROM user_activity_events);
CREATE TABLE audit.user_activity_events (
    id                    UUID PRIMARY KEY,
    seq                   BIGINT      NOT NULL DEFAULT nextval('audit.user_activity_event_seq'),
    occurred_at           TIMESTAMP WITH TIME ZONE NOT NULL,
    -- строка прежнего выпуска записана в момент события: временем записи считается occurred_at
    stored_at             TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    user_id               VARCHAR(128) NOT NULL,
    username_snapshot     VARCHAR(128) NOT NULL,
    event_type            VARCHAR(64)  NOT NULL,
    action                VARCHAR(128) NOT NULL,
    entity_type           VARCHAR(64),
    entity_id             VARCHAR(128),
    entity_title_snapshot VARCHAR(255),
    project_id            UUID,
    result                VARCHAR(16)  NOT NULL,
    error_code            VARCHAR(128),
    ip                    VARCHAR(64),
    user_agent            VARCHAR(512),
    http_method           VARCHAR(8),
    http_path             VARCHAR(512),
    request_id            VARCHAR(64),
    status_code           INT,
    on_behalf_of          VARCHAR(128),
    is_scheduled          BOOLEAN      NOT NULL DEFAULT FALSE,
    coalesce_count        INT          NOT NULL DEFAULT 1,
    details_json          TEXT         NOT NULL DEFAULT '{}',
    session_id            VARCHAR(64),
    auth_method           VARCHAR(16),
    source_node           VARCHAR(128),
    error_message         VARCHAR(500),
    schema_version        INT          DEFAULT 1 NOT NULL
);
INSERT INTO audit.user_activity_events (id, seq, occurred_at, stored_at, user_id, username_snapshot, event_type, action,
    entity_type, entity_id, entity_title_snapshot, project_id, result, error_code, ip, user_agent, http_method, http_path,
    request_id, status_code, on_behalf_of, is_scheduled, coalesce_count, details_json, session_id, auth_method,
    source_node, error_message, schema_version)
SELECT id, seq, occurred_at, occurred_at AS stored_at, user_id, username_snapshot, event_type,
    action, entity_type, entity_id, entity_title_snapshot, project_id, result, error_code, ip, user_agent, http_method,
    http_path, request_id, status_code, on_behalf_of, is_scheduled, coalesce_count,
    COALESCE(details_json, '{}'), session_id, auth_method, source_node, error_message, schema_version
FROM user_activity_events;
DROP TABLE user_activity_events;
DROP SEQUENCE user_activity_event_seq;
CREATE UNIQUE INDEX ux_uae_seq ON audit.user_activity_events (seq);
CREATE INDEX idx_uae_time ON audit.user_activity_events (occurred_at DESC, seq DESC);
CREATE INDEX idx_uae_user_time ON audit.user_activity_events (user_id, occurred_at DESC);
CREATE INDEX idx_uae_type_time ON audit.user_activity_events (event_type, occurred_at DESC);
CREATE INDEX idx_uae_entity ON audit.user_activity_events (entity_type, entity_id, occurred_at DESC);
CREATE INDEX idx_uae_stored ON audit.user_activity_events (event_type, stored_at);

CREATE TABLE audit.user_activity_job_lease (
    job         VARCHAR(32)             PRIMARY KEY,
    holder      VARCHAR(128),
    lease_until TIMESTAMP WITH TIME ZONE NOT NULL
);
INSERT INTO audit.user_activity_job_lease (job, holder, lease_until)
SELECT job, holder, lease_until FROM user_activity_job_lease;
DROP TABLE user_activity_job_lease;
