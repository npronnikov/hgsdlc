-- liquibase formatted sql

-- changeset project:079-01
alter table projects rename column rules_markdown to rules_bootstrap_markdown;

-- changeset project:079-02
alter table projects drop column if exists rules_materialization_policy;
