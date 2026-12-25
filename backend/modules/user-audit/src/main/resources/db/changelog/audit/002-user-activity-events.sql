-- liquibase formatted sql


-- changeset audit:audit-002-events dbms:postgresql
--preconditions onFail:MARK_RAN onError:HALT
--precondition-sql-check expectedResult:0 SELECT count(*) FROM information_schema.tables WHERE lower(table_name) = 'user_activity_events'
-- Журнал действий пользователей: строки только добавляются, единственное удаление —
-- очистка по сроку хранения. seq — монотонный курсор пагинации (sequence, как у audit_events).
-- Таблица уже есть — её создал в основной схеме выпуск, где журнал ещё не имел своей схемы:
-- создание не повторяют, строки переносит audit-006.
-- stored_at — момент записи строки, его ставит база (не часы узла): срок хранения считают от него,
-- occurred_at остаётся временем самого события. details — JSON: база отвергает недопустимый JSON.
CREATE SEQUENCE audit.user_activity_event_seq;
CREATE TABLE audit.user_activity_events (
    id                    UUID PRIMARY KEY,
    seq                   BIGINT      NOT NULL DEFAULT nextval('audit.user_activity_event_seq'),
    occurred_at           TIMESTAMP WITH TIME ZONE NOT NULL,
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
    details_json          JSONB        NOT NULL DEFAULT '{}'::jsonb
);
CREATE UNIQUE INDEX ux_uae_seq ON audit.user_activity_events (seq);
CREATE INDEX idx_uae_time ON audit.user_activity_events (occurred_at DESC, seq DESC);
CREATE INDEX idx_uae_user_time ON audit.user_activity_events (user_id, occurred_at DESC);
CREATE INDEX idx_uae_type_time ON audit.user_activity_events (event_type, occurred_at DESC);
CREATE INDEX idx_uae_entity ON audit.user_activity_events (entity_type, entity_id, occurred_at DESC);
CREATE INDEX idx_uae_stored ON audit.user_activity_events (event_type, stored_at);

-- changeset audit:audit-002-events-h2 dbms:h2
--preconditions onFail:MARK_RAN onError:HALT
--precondition-sql-check expectedResult:0 SELECT count(*) FROM information_schema.tables WHERE lower(table_name) = 'user_activity_events'
-- Та же таблица для встроенной базы (тесты): details остаются текстом — H2 хранит JSON иначе, чем jsonb.
CREATE SEQUENCE audit.user_activity_event_seq;
CREATE TABLE audit.user_activity_events (
    id                    UUID PRIMARY KEY,
    seq                   BIGINT      NOT NULL DEFAULT nextval('audit.user_activity_event_seq'),
    occurred_at           TIMESTAMP WITH TIME ZONE NOT NULL,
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
    details_json          TEXT         NOT NULL DEFAULT '{}'
);
CREATE UNIQUE INDEX ux_uae_seq ON audit.user_activity_events (seq);
CREATE INDEX idx_uae_time ON audit.user_activity_events (occurred_at DESC, seq DESC);
CREATE INDEX idx_uae_user_time ON audit.user_activity_events (user_id, occurred_at DESC);
CREATE INDEX idx_uae_type_time ON audit.user_activity_events (event_type, occurred_at DESC);
CREATE INDEX idx_uae_entity ON audit.user_activity_events (entity_type, entity_id, occurred_at DESC);
CREATE INDEX idx_uae_stored ON audit.user_activity_events (event_type, stored_at);
