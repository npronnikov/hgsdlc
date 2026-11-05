--liquibase formatted sql

-- changeset hgd:123-schedule-launch-diagnostics
-- Безопасная диагностика последней попытки запуска расписания (O01): nullable-колонка,
-- legacy rows остаются NULL; rollback-совместимость — колонка просто остаётся в схеме.
ALTER TABLE run_schedules ADD COLUMN last_launch_error_json TEXT;
