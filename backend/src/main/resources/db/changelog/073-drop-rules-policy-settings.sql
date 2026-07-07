-- liquibase formatted sql

-- changeset project:073-01
DELETE FROM system_settings
WHERE setting_key LIKE 'runtime.rules_policy.%'
   OR setting_key LIKE 'runtime.agent_init_command.%';
