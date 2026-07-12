-- liquibase formatted sql

-- changeset project:077-01
alter table projects rename column rules_markdown to rules_bootstrap_markdown;

-- changeset project:077-02
alter table projects drop column if exists rules_materialization_policy;
