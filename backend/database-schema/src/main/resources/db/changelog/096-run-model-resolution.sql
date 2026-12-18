--liquibase formatted sql

--changeset hgd:096-run-model-resolution
ALTER TABLE runs ADD COLUMN model_resolution_json TEXT;
