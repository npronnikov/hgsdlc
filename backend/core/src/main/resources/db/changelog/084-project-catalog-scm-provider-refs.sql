-- changeset hgd:084-project-catalog-scm-provider-refs

ALTER TABLE projects
    ADD COLUMN IF NOT EXISTS scm_provider_id UUID;

CREATE INDEX IF NOT EXISTS idx_projects_scm_provider_id ON projects(scm_provider_id);

ALTER TABLE projects
    ADD CONSTRAINT fk_projects_scm_provider
    FOREIGN KEY (scm_provider_id) REFERENCES scm_providers(id);
