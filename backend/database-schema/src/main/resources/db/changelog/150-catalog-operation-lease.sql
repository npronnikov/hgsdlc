--liquibase formatted sql

--changeset hgd:150-catalog-operation-lease-h2-clock dbms:h2
CREATE ALIAS IF NOT EXISTS clock_timestamp FOR 'java.time.OffsetDateTime.now()';

--changeset hgd:150-catalog-operation-lease
CREATE TABLE catalog_operation_lease (
    catalog_key VARCHAR(16) PRIMARY KEY CHECK (catalog_key = 'catalog'),
    operation_token UUID,
    operation_kind VARCHAR(32),
    lease_until TIMESTAMP WITH TIME ZONE,
    CHECK ((operation_token IS NULL AND operation_kind IS NULL AND lease_until IS NULL)
        OR (operation_token IS NOT NULL AND operation_kind IS NOT NULL AND lease_until IS NOT NULL))
);
INSERT INTO catalog_operation_lease (catalog_key) VALUES ('catalog');

ALTER TABLE publication_jobs ADD COLUMN git_preparation_json TEXT;
