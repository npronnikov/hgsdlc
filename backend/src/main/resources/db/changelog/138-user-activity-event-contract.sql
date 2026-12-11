-- liquibase formatted sql

-- changeset audit:138-user-activity-event-contract
-- Контракт события журнала действий: сессия и способ входа актёра, инстанс-источник и полный
-- текст ошибки. Колонки nullable: старые строки и события без запроса остаются корректными.
ALTER TABLE user_activity_events ADD COLUMN session_id VARCHAR(64);
ALTER TABLE user_activity_events ADD COLUMN auth_method VARCHAR(16);
ALTER TABLE user_activity_events ADD COLUMN source_node VARCHAR(128);
ALTER TABLE user_activity_events ADD COLUMN error_message VARCHAR(500);
