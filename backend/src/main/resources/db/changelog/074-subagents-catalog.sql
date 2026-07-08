--liquibase formatted sql

--changeset hgd:074-subagents-catalog
CREATE TABLE subagents (
    id UUID PRIMARY KEY,
    subagent_id VARCHAR(255) NOT NULL,
    version VARCHAR(32) NOT NULL,
    canonical_name VARCHAR(255) NOT NULL UNIQUE,
    status VARCHAR(32) NOT NULL,
    name VARCHAR(255) NOT NULL,
    description VARCHAR(512) NOT NULL,
    coding_agent VARCHAR(64) NOT NULL,
    definition_content TEXT NOT NULL,
    checksum VARCHAR(128),
    team_code VARCHAR(128),
    platform_code VARCHAR(32),
    tags_json TEXT,
    scope VARCHAR(32),
    approval_status VARCHAR(32),
    approved_by VARCHAR(128),
    approved_at TIMESTAMP,
    published_at TIMESTAMP,
    source_ref VARCHAR(128),
    source_path VARCHAR(512),
    lifecycle_status VARCHAR(32),
    publication_status VARCHAR(32),
    published_commit_sha VARCHAR(64),
    published_pr_url VARCHAR(1024),
    last_publish_error TEXT,
    forked_from VARCHAR(255),
    forked_by VARCHAR(128),
    saved_by VARCHAR(128) NOT NULL,
    saved_at TIMESTAMP NOT NULL,
    resource_version BIGINT NOT NULL DEFAULT 0
);
CREATE INDEX idx_subagents_subagent_id ON subagents (subagent_id);
