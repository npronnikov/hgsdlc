-- liquibase formatted sql

-- changeset audit:137-user-activity-events
-- Журнал действий пользователей: строки только добавляются, единственное удаление —
-- очистка по сроку хранения. seq — монотонный курсор пагинации (sequence, как у audit_events).
CREATE SEQUENCE IF NOT EXISTS user_activity_event_seq;
CREATE TABLE user_activity_events (
    id                    UUID PRIMARY KEY,
    seq                   BIGINT      NOT NULL DEFAULT nextval('user_activity_event_seq'),
    occurred_at           TIMESTAMP WITH TIME ZONE NOT NULL,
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
    details_json          TEXT
);
CREATE UNIQUE INDEX ux_uae_seq ON user_activity_events (seq);
CREATE INDEX idx_uae_time ON user_activity_events (occurred_at DESC, seq DESC);
CREATE INDEX idx_uae_user_time ON user_activity_events (user_id, occurred_at DESC);
CREATE INDEX idx_uae_type_time ON user_activity_events (event_type, occurred_at DESC);
CREATE INDEX idx_uae_entity ON user_activity_events (entity_type, entity_id, occurred_at DESC);
