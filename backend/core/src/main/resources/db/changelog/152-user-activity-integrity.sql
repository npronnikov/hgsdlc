-- liquibase formatted sql

-- changeset audit:152-user-activity-integrity
-- Версия схемы записи у каждой строки журнала; у строк, записанных после этой миграции, — ещё
-- хеш содержимого (row_hash) и хеш предыдущей строки цепочки (prev_hash). Обе колонки nullable:
-- строки, записанные до миграции, в цепочку не входят и не переписываются.
-- Хеш — 64 знака и способ перед ними: "S:" — SHA-256, "Hxx:" — HMAC-SHA256 с отпечатком ключа xx.
ALTER TABLE user_activity_events ADD COLUMN schema_version INT DEFAULT 1;
UPDATE user_activity_events SET schema_version = 1 WHERE schema_version IS NULL;
ALTER TABLE user_activity_events ALTER COLUMN schema_version SET NOT NULL;
ALTER TABLE user_activity_events ADD COLUMN row_hash VARCHAR(68);
ALTER TABLE user_activity_events ADD COLUMN prev_hash VARCHAR(68);
-- Голова цепочки — одна строка. Адаптер записи меняет её в той же транзакции, что и вставку,
-- и блокировка строки держится до коммита: экземпляры пишут по очереди, цепочка не раздваивается.
CREATE TABLE user_activity_chain_head (
    id          INT                     PRIMARY KEY,
    last_hash   VARCHAR(68),
    updated_at  TIMESTAMP WITH TIME ZONE NOT NULL
);
INSERT INTO user_activity_chain_head (id, last_hash, updated_at) VALUES (1, NULL, CURRENT_TIMESTAMP);
-- Отметка удалённой строки: хеши, которые связывали её с соседями. Оставляет только очистка журнала
-- в одной транзакции с удалением — цепочка через освободившееся место по-прежнему сходится.
CREATE TABLE user_activity_chain_gaps (
    seq         BIGINT                  PRIMARY KEY,
    prev_hash   VARCHAR(68),
    row_hash    VARCHAR(68)             NOT NULL,
    mark_hash   VARCHAR(68)             NOT NULL,
    created_at  TIMESTAMP WITH TIME ZONE NOT NULL
);
-- Аренда фоновой работы журнала: в один момент очистку или проверку целостности ведёт один экземпляр.
-- Другой берёт аренду, когда её срок истёк; время у всех экземпляров — базы, а не их часов.
CREATE TABLE user_activity_job_lease (
    job         VARCHAR(32)             PRIMARY KEY,
    holder      VARCHAR(128),
    lease_until TIMESTAMP WITH TIME ZONE NOT NULL
);
INSERT INTO user_activity_job_lease (job, holder, lease_until) VALUES ('cleanup', NULL, CURRENT_TIMESTAMP);
INSERT INTO user_activity_job_lease (job, holder, lease_until) VALUES ('integrity', NULL, CURRENT_TIMESTAMP);
