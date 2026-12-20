--liquibase formatted sql

--changeset hgd:162-scm-secret-reference dbms:postgresql,h2
ALTER TABLE scm_providers ADD COLUMN secret_ref VARCHAR(255);
ALTER TABLE scm_providers DROP COLUMN api_token;
