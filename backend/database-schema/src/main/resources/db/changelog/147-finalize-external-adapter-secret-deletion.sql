--liquibase formatted sql

--changeset hgd:147-finalize-external-adapter-secret-deletion
DELETE FROM external_gate_secrets
WHERE ('encdb://' || CAST(id AS VARCHAR(36))) IN (
    SELECT secret_ref FROM external_adapter_config
    WHERE deleted_at IS NOT NULL AND secret_deleted_at IS NULL
)
AND ('encdb://' || CAST(id AS VARCHAR(36))) NOT IN (
    SELECT secret_ref FROM external_adapter_config WHERE deleted_at IS NULL
);

DELETE FROM external_adapter_config
WHERE deleted_at IS NOT NULL AND secret_deleted_at IS NULL
AND NOT EXISTS (
    SELECT 1 FROM run_external_gate_binding WHERE adapter_id = external_adapter_config.id
);

UPDATE external_adapter_config
SET secret_deleted_at = CURRENT_TIMESTAMP
WHERE deleted_at IS NOT NULL AND secret_deleted_at IS NULL;
