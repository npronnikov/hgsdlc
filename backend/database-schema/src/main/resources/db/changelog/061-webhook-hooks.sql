--liquibase formatted sql

--changeset hgd:061-webhook-hooks
CREATE TABLE outbound_hook (
    id UUID PRIMARY KEY,
    name VARCHAR(128) NOT NULL UNIQUE,
    display_name VARCHAR(255) NOT NULL,
    url VARCHAR(2048) NOT NULL,
    method VARCHAR(16) NOT NULL,
    event VARCHAR(64) NOT NULL,
    token VARCHAR(2048),
    created_at TIMESTAMP NOT NULL
);

ALTER TABLE outbound_hook
    ADD CONSTRAINT chk_outbound_hook_method
    CHECK (method IN ('POST', 'GET', 'PUT'));

CREATE TABLE inbound_hook (
    id UUID PRIMARY KEY,
    name VARCHAR(128) NOT NULL UNIQUE,
    display_name VARCHAR(255) NOT NULL,
    require_api_key BOOLEAN NOT NULL DEFAULT FALSE,
    created_at TIMESTAMP NOT NULL
);
