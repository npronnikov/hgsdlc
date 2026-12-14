--liquibase formatted sql
--changeset hgd:095-runs-launch-params
ALTER TABLE runs ADD COLUMN launch_params_json TEXT;
