-- liquibase formatted sql

-- changeset multirepo:077-01
CREATE TABLE project_repositories (
    id UUID PRIMARY KEY,
    project_id UUID NOT NULL,
    alias VARCHAR(64) NOT NULL,
    repo_url VARCHAR(512) NOT NULL,
    default_branch VARCHAR(255) NOT NULL,
    primary_repo BOOLEAN NOT NULL DEFAULT FALSE,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    updated_at TIMESTAMP WITH TIME ZONE NOT NULL,
    resource_version BIGINT NOT NULL DEFAULT 0,
    CONSTRAINT uq_project_repositories_project_alias UNIQUE (project_id, alias)
);

CREATE INDEX idx_project_repositories_project ON project_repositories(project_id);

-- changeset multirepo:077-02
INSERT INTO project_repositories (
    id, project_id, alias, repo_url, default_branch, primary_repo, created_at, updated_at, resource_version
)
SELECT gen_random_uuid(), id, 'main', repo_url, default_branch, TRUE, created_at, updated_at, 0
FROM projects
WHERE NOT EXISTS (
    SELECT 1 FROM project_repositories pr WHERE pr.project_id = projects.id AND pr.alias = 'main'
);

-- changeset multirepo:077-03
CREATE TABLE run_repositories (
    id UUID PRIMARY KEY,
    run_id UUID NOT NULL,
    project_repository_id UUID,
    alias VARCHAR(64) NOT NULL,
    repo_url VARCHAR(512) NOT NULL,
    target_branch VARCHAR(255) NOT NULL,
    work_branch VARCHAR(255) NOT NULL,
    base_head_sha VARCHAR(64),
    primary_repo BOOLEAN NOT NULL DEFAULT FALSE,
    publish_status VARCHAR(32) NOT NULL DEFAULT 'PENDING',
    push_status VARCHAR(32) NOT NULL DEFAULT 'PENDING',
    pr_status VARCHAR(32) NOT NULL DEFAULT 'PENDING',
    publish_commit_sha VARCHAR(64),
    pr_url VARCHAR(1024),
    pr_number INTEGER,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    updated_at TIMESTAMP WITH TIME ZONE NOT NULL,
    resource_version BIGINT NOT NULL DEFAULT 0,
    CONSTRAINT uq_run_repositories_run_alias UNIQUE (run_id, alias)
);

CREATE INDEX idx_run_repositories_run ON run_repositories(run_id);
