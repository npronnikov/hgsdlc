-- liquibase formatted sql

-- changeset skill:076-01
ALTER TABLE skill_files DROP CONSTRAINT IF EXISTS ck_skill_files_exec_scope;
