--liquibase formatted sql

--changeset project:113-adapter-callback-api-key
-- Адаптер в CALLBACK-режиме может явно объявить, каким API-ключом внешняя
-- система авторизует колбек (сильнее, чем «любой ключ проекта рана»).
-- NULL = прежние правила (одноразовый токен или ключ, привязанный к проекту).
ALTER TABLE external_adapter_config ADD COLUMN callback_api_key_id UUID
    REFERENCES api_keys(id) ON DELETE SET NULL;

-- Одноразовый callback-токен больше не генерируется: колбек авторизуется
-- API-ключом адаптера (callback_api_key_id обязателен в CALLBACK-режиме)
ALTER TABLE external_gate_execution DROP COLUMN callback_token_hash;
ALTER TABLE external_gate_execution DROP COLUMN callback_token_expires_at;
