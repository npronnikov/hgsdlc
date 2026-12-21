-- liquibase formatted sql

-- changeset audit:167-auth-session-expiry-reported
-- Истёкшая сессия входа записывается в журнал действий один раз: момент записи хранится в строке
-- сессии, поэтому запрос с истёкшим токеном и периодическая проверка не пишут событие дважды.
-- Колонка nullable. Сессии, истёкшие до её появления, сразу отмечаются записанными: их истечение
-- произошло раньше, чем журнал начал его фиксировать, — иначе первая проверка записала бы их все разом.
ALTER TABLE sessions ADD COLUMN expired_reported_at TIMESTAMP WITH TIME ZONE;
CREATE INDEX idx_sessions_expired_report ON sessions (expires_at, expired_reported_at);
UPDATE sessions SET expired_reported_at = CURRENT_TIMESTAMP WHERE expires_at <= CURRENT_TIMESTAMP;
