-- changeset hgd:083-scm-providers

CREATE TABLE scm_providers (
    id UUID PRIMARY KEY,
    name VARCHAR(255) NOT NULL,
    scm_provider VARCHAR(64) NOT NULL,
    api_base_url VARCHAR(1024) NOT NULL DEFAULT '',
    username VARCHAR(255) NOT NULL DEFAULT '',
    api_token TEXT NOT NULL DEFAULT '',
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    updated_at TIMESTAMP WITH TIME ZONE NOT NULL,
    resource_version BIGINT NOT NULL DEFAULT 0,
    CONSTRAINT uq_scm_providers_name UNIQUE (name)
);

CREATE INDEX idx_scm_providers_name ON scm_providers(name);
