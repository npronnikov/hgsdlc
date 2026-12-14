-- liquibase formatted sql

-- changeset project:106-project-launch-profiles
-- Именованные конфигурации запуска уровня проекта: артефакт-репозиторий, режим
-- публикации, режим гейта и привязки адаптеров внешних гейтов. Задача
-- (описание + файлы) в конфигурации не хранится. Подбираются в консоли запуска
-- поиском по имени/флоу; секретов нет (только ID конфигураций).
CREATE TABLE project_launch_profile (
    id UUID PRIMARY KEY,
    project_id UUID NOT NULL REFERENCES projects(id) ON DELETE CASCADE,
    name VARCHAR(128) NOT NULL,
    flow_canonical_name VARCHAR(194) NOT NULL,
    flow_repository_alias VARCHAR(255),
    publish_mode VARCHAR(32) NOT NULL,
    gate_mode VARCHAR(32) NOT NULL,
    external_gate_bindings_json TEXT,
    created_by_user_id UUID NOT NULL,
    created_by_username VARCHAR(128) NOT NULL,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    updated_at TIMESTAMP WITH TIME ZONE NOT NULL,
    resource_version BIGINT NOT NULL DEFAULT 0,
    CONSTRAINT uq_project_launch_profile UNIQUE (project_id, name),
    CONSTRAINT ck_project_launch_profile_publish CHECK (publish_mode IN ('branch', 'direct_push', 'pr', 'local')),
    CONSTRAINT ck_project_launch_profile_gate CHECK (gate_mode IN ('skip_all_gates', 'require_all_gates', 'require_po_gates_only'))
);
CREATE INDEX idx_project_launch_profile_project ON project_launch_profile (project_id);
