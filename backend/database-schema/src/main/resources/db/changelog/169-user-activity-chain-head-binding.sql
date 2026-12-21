-- liquibase formatted sql

-- changeset audit:169-user-activity-chain-head-binding
-- Голова цепочки связана со своим содержимым тем же ключом, что и строки: head_hash — HMAC-SHA256
-- (без ключа — SHA-256) от last_hash, last_seq и verified_seq. Обычная строка головы позволяла
-- удалить последние строки и переписать голову на новую последнюю — проверка видела целую цепочку.
-- last_seq — номер последнего элемента цепочки (строки или отметки); verified_seq — где закончилась
-- последняя успешная проверка: цепочка, ставшая короче, — нарушение.
-- Для головы, записанной до этой миграции, колонки пусты: такая голова не подтверждена подписью,
-- пока её не передвинет первая же запись.
ALTER TABLE user_activity_chain_head ADD COLUMN last_seq BIGINT;
ALTER TABLE user_activity_chain_head ADD COLUMN head_hash VARCHAR(68);
ALTER TABLE user_activity_chain_head ADD COLUMN verified_seq BIGINT;
