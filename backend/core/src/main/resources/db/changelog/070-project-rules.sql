-- liquibase formatted sql

-- changeset project:070-01
alter table projects add column if not exists rules_markdown text;

-- changeset project:070-02
alter table projects add column if not exists rules_materialization_policy varchar(32) not null default 'REPO_DEFINED';
