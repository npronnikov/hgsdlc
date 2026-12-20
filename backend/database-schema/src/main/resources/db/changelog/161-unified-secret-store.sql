--liquibase formatted sql

--changeset hgd:161-unified-secret-store dbms:postgresql,h2
ALTER TABLE external_gate_secrets RENAME TO secret_store_entries;
