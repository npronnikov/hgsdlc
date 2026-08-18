--liquibase formatted sql

--changeset hgd:093-run-model-resolution
ALTER TABLE runs ADD COLUMN model_resolution_json TEXT;
