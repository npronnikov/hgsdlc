--liquibase formatted sql

--changeset hgd-test:worker-model-catalog dbms:postgresql
CREATE TABLE agent_model_catalog (
    profile_key varchar(67) PRIMARY KEY,
    catalog_revision bigint NOT NULL DEFAULT 0 CHECK (catalog_revision >= 0),
    snapshot_json text,
    refresh_json text
);
