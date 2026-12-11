--liquibase formatted sql

--changeset hgd:139-seed-execution-settings-revision
INSERT INTO system_settings (setting_key, setting_value, updated_at, updated_by)
SELECT '_internal.settings_revision', '0', CURRENT_TIMESTAMP, 'system'
WHERE NOT EXISTS (SELECT 1 FROM system_settings WHERE setting_key = '_internal.settings_revision');
--rollback DELETE FROM system_settings WHERE setting_key = '_internal.settings_revision';
