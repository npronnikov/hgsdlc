-- liquibase formatted sql

-- changeset hgd:054-api-keys
CREATE TABLE api_keys (
    id          UUID         PRIMARY KEY,
    name        VARCHAR(255) NOT NULL,
    key_prefix  VARCHAR(16)  NOT NULL UNIQUE,
    key_hash    VARCHAR(255) NOT NULL,
    expires_at  TIMESTAMP WITH TIME ZONE  NOT NULL,
    revoked_at  TIMESTAMP WITH TIME ZONE  NULL,
    last_used_at TIMESTAMP WITH TIME ZONE NULL,
    created_at  TIMESTAMP WITH TIME ZONE  NOT NULL,
    created_by  VARCHAR(255) NOT NULL
);

CREATE INDEX idx_api_keys_key_prefix ON api_keys (key_prefix);
CREATE INDEX idx_api_keys_expires_at  ON api_keys (expires_at);
CREATE INDEX idx_api_keys_revoked_at  ON api_keys (revoked_at);

CREATE TABLE api_key_allowed_flows (
    api_key_id UUID         NOT NULL REFERENCES api_keys(id) ON DELETE CASCADE,
    flow_id    VARCHAR(255) NOT NULL,
    PRIMARY KEY (api_key_id, flow_id)
);
