-- liquibase formatted sql

-- changeset hgd:110-rename-local-git-identity-keys
INSERT INTO system_settings (setting_key, setting_value, updated_at, updated_by)
SELECT 'git.local_identity.name', setting_value, updated_at, updated_by
FROM system_settings
WHERE setting_key = 'catalog.local_git.username'
  AND NOT EXISTS (
      SELECT 1 FROM system_settings WHERE setting_key = 'git.local_identity.name'
  );

INSERT INTO system_settings (setting_key, setting_value, updated_at, updated_by)
SELECT 'git.local_identity.email', setting_value, updated_at, updated_by
FROM system_settings
WHERE setting_key = 'catalog.local_git.email'
  AND NOT EXISTS (
      SELECT 1 FROM system_settings WHERE setting_key = 'git.local_identity.email'
  );

DELETE FROM system_settings
WHERE setting_key IN ('catalog.local_git.username', 'catalog.local_git.email');
