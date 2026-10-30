--liquibase formatted sql

--changeset project:117-external-adapter-retirement
ALTER TABLE external_adapter_config ADD COLUMN deleted_at TIMESTAMP WITH TIME ZONE;
ALTER TABLE external_adapter_config ADD COLUMN secret_deleted_at TIMESTAMP WITH TIME ZONE;
ALTER TABLE external_adapter_config ADD COLUMN active_display_name VARCHAR(160);
UPDATE external_adapter_config SET active_display_name = display_name;
ALTER TABLE external_adapter_config DROP CONSTRAINT uq_external_adapter_name;
ALTER TABLE external_adapter_config ADD CONSTRAINT uq_external_adapter_active_name
    UNIQUE (project_id, provider_type, active_display_name);
ALTER TABLE external_adapter_config ADD CONSTRAINT ck_external_adapter_retirement
    CHECK ((deleted_at IS NULL AND active_display_name = display_name)
        OR (deleted_at IS NOT NULL AND active_display_name IS NULL));

-- Earlier purge versions could leave External Gate rows after deleting a Run.
-- Remove only those already orphaned rows before enforcing the new Run FKs.
DELETE FROM external_gate_callback WHERE execution_id IN (
    SELECT e.id FROM external_gate_execution e
    WHERE NOT EXISTS (SELECT 1 FROM runs r WHERE r.id = e.run_id)
       OR EXISTS (SELECT 1 FROM run_external_gate_binding b WHERE b.id = e.binding_id
                  AND NOT EXISTS (SELECT 1 FROM runs r WHERE r.id = b.run_id))
);
DELETE FROM external_gate_exchange WHERE execution_id IN (
    SELECT e.id FROM external_gate_execution e
    WHERE NOT EXISTS (SELECT 1 FROM runs r WHERE r.id = e.run_id)
       OR EXISTS (SELECT 1 FROM run_external_gate_binding b WHERE b.id = e.binding_id
                  AND NOT EXISTS (SELECT 1 FROM runs r WHERE r.id = b.run_id))
);
DELETE FROM external_gate_execution e WHERE NOT EXISTS (SELECT 1 FROM runs r WHERE r.id = e.run_id)
    OR EXISTS (SELECT 1 FROM run_external_gate_binding b WHERE b.id = e.binding_id
               AND NOT EXISTS (SELECT 1 FROM runs r WHERE r.id = b.run_id));
DELETE FROM run_external_gate_binding b WHERE NOT EXISTS (SELECT 1 FROM runs r WHERE r.id = b.run_id);

ALTER TABLE run_external_gate_binding ADD CONSTRAINT fk_external_gate_binding_run
    FOREIGN KEY (run_id) REFERENCES runs(id);
ALTER TABLE external_gate_execution ADD CONSTRAINT fk_external_gate_execution_run
    FOREIGN KEY (run_id) REFERENCES runs(id);
