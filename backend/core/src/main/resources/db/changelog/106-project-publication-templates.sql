--liquibase formatted sql
--changeset hgd:106-project-publication-templates
CREATE TABLE project_publication_templates (
    project_id UUID PRIMARY KEY REFERENCES projects(id) ON DELETE CASCADE,
    publish_commit_message TEXT NOT NULL,
    publish_pr_title TEXT NOT NULL,
    publish_pr_body TEXT NOT NULL,
    human_approval_commit_message TEXT NOT NULL,
    takeover_snapshot_commit_message TEXT NOT NULL,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    updated_at TIMESTAMP WITH TIME ZONE NOT NULL,
    resource_version BIGINT NOT NULL DEFAULT 0
);
