
--liquibase formatted sql

--changeset project:111-drop-inbound-hooks
-- Входящие вебхуки удалены как неиспользуемая фича: таблицы гасим (FK
-- run_inbound_hook → inbound_hook каскадом), outbound-хуки не тронуты.
DROP TABLE IF EXISTS run_inbound_hook;
DROP TABLE IF EXISTS inbound_hook;
