-- liquibase formatted sql


-- changeset audit:audit-003-event-contract
--preconditions onFail:MARK_RAN onError:HALT
--precondition-sql-check expectedResult:0 SELECT count(*) FROM information_schema.columns WHERE lower(table_name) = 'user_activity_events' AND lower(column_name) = 'session_id'
-- Контракт события журнала действий: сессия и способ входа актёра, инстанс-источник и полный
-- текст ошибки. Колонки nullable: старые строки и события без запроса остаются корректными.
ALTER TABLE audit.user_activity_events ADD COLUMN session_id VARCHAR(64);
ALTER TABLE audit.user_activity_events ADD COLUMN auth_method VARCHAR(16);
ALTER TABLE audit.user_activity_events ADD COLUMN source_node VARCHAR(128);
ALTER TABLE audit.user_activity_events ADD COLUMN error_message VARCHAR(500);
