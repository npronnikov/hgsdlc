-- liquibase formatted sql

-- changeset project:072-01
ALTER TABLE flows DROP COLUMN IF EXISTS rule_refs;
