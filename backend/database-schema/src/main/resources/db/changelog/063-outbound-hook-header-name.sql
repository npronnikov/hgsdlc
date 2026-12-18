--liquibase formatted sql

--changeset hgd:063-outbound-hook-header-name
ALTER TABLE outbound_hook
    ADD COLUMN header_name VARCHAR(128) NOT NULL DEFAULT 'Authorization';
