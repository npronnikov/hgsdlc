/**
 * Api-слой project/settings (ProjectSettings — publication templates / repositories / rules).
 * Все apiRequest — здесь; hooks/ui зовут только эти функции.
 *
 * Порт дословный из frontend/src/pages/ProjectSettings.jsx (loadSettings/saveTemplates/saveRepositories)
 * + frontend/src/pages/ProjectRules.jsx (rules endpoints).
 */

import {
  getProject,
  getProjectCommitSettings,
  updateProjectCommitSettings,
  listScmProviderConfigs,
  getProjectPublicationTemplates,
  updateProjectPublicationTemplates,
  resetProjectPublicationTemplates,
  updateProject,
} from '../../projects/api/projectsApi';
import type {
  Project,
  ScmProviderConfig,
  ProjectPublicationTemplatesPayload,
  ProjectCommitSettings,
} from '../../projects/api/projectsApi';
import { apiRequest } from '@shared/index';

export interface ProjectSettingsState {
  project: Project | null;
  scmProviders: ScmProviderConfig[];
  templates: Record<string, unknown>;
  commitSettings: ProjectCommitSettings;
  defaultFlags: {
    publish_commit_message_template: boolean;
    publish_pr_title_template: boolean;
    publish_pr_body_template: boolean;
    human_approval_commit_message_template: boolean;
    takeover_snapshot_commit_message_template: boolean;
    failure_snapshot_commit_message_template: boolean;
  };
}

export type ProjectSettingsTemplatesValues = ProjectPublicationTemplatesPayload;

export interface ProjectSettingsRepositoriesValues {
  scm_provider_id?: string;
  repositories: { alias?: string; repo_url?: string; default_branch?: string }[];
}

export {
  getProject,
  getProjectCommitSettings,
  updateProjectCommitSettings,
  listScmProviderConfigs,
  getProjectPublicationTemplates,
  updateProjectPublicationTemplates,
  resetProjectPublicationTemplates,
  updateProject,
};

/** Load the project, commit settings, templates, and SCM providers. */
export async function loadProjectSettings(projectId: string): Promise<ProjectSettingsState> {
  const [{ projectData, commitSettings }, templates, providersData] = await Promise.all([
    loadConsistentProjectAndCommitSettings(projectId),
    getProjectPublicationTemplates(projectId),
    listScmProviderConfigs().catch(() => [] as ScmProviderConfig[]),
  ]);
  return {
    project: projectData,
    commitSettings,
    scmProviders: Array.isArray(providersData) ? providersData : [],
    templates,
    defaultFlags: {
      publish_commit_message_template: Boolean(
        (templates as { publish_commit_message_is_default?: boolean }).publish_commit_message_is_default,
      ),
      publish_pr_title_template: Boolean(
        (templates as { publish_pr_title_is_default?: boolean }).publish_pr_title_is_default,
      ),
      publish_pr_body_template: Boolean(
        (templates as { publish_pr_body_is_default?: boolean }).publish_pr_body_is_default,
      ),
      human_approval_commit_message_template: Boolean(
        (templates as { human_approval_commit_message_is_default?: boolean }).human_approval_commit_message_is_default,
      ),
      takeover_snapshot_commit_message_template: Boolean(
        (templates as { takeover_snapshot_commit_message_is_default?: boolean }).takeover_snapshot_commit_message_is_default,
      ),
      failure_snapshot_commit_message_template: Boolean(
        (templates as { failure_snapshot_commit_message_is_default?: boolean }).failure_snapshot_commit_message_is_default,
      ),
    },
  };
}

async function loadConsistentProjectAndCommitSettings(projectId: string): Promise<{
  projectData: Project;
  commitSettings: ProjectCommitSettings;
}> {
  for (let attempt = 0; attempt < 3; attempt++) {
    const [projectData, commitSettings] = await Promise.all([
      getProject(projectId),
      getProjectCommitSettings(projectId),
    ]);
    if (typeof projectData.resource_version === 'number'
      && projectData.resource_version === commitSettings.resource_version) {
      return { projectData, commitSettings };
    }
  }
  throw new Error('Project and commit settings resource_version mismatch after 3 attempts');
}

export type { Project, ScmProviderConfig, ProjectCommitSettings };

// --- Project Rules: GET/PATCH /projects/:id/rules, GET /projects/:id/rules/templates/:provider ---
// Порт из frontend/src/pages/ProjectRules.jsx:43,72,95.

export interface ProjectRulesState {
  rules_bootstrap_markdown: string;
  generated_repository_rules_markdown: string;
  resource_version: number;
}

export interface ProjectRulesTemplate {
  template: string;
  target_file?: string;
}

/** GET /projects/:id/rules — bootstrap + generated sections + resource_version. */
export async function getProjectRules(projectId: string): Promise<ProjectRulesState> {
  const data = await apiRequest(`/projects/${projectId}/rules`) as Partial<ProjectRulesState> | null;
  return {
    rules_bootstrap_markdown: String(data?.rules_bootstrap_markdown ?? ''),
    generated_repository_rules_markdown: String(data?.generated_repository_rules_markdown ?? ''),
    resource_version: Number(data?.resource_version ?? 0),
  };
}

/** PATCH /projects/:id/rules — сохранить bootstrap-инструкции. */
export async function updateProjectRules(
  projectId: string,
  payload: { rules_bootstrap_markdown: string; resource_version: number },
): Promise<ProjectRulesState> {
  const data = await apiRequest(`/projects/${projectId}/rules`, {
    method: 'PATCH',
    body: {
      rules_bootstrap_markdown: payload.rules_bootstrap_markdown,
      resource_version: payload.resource_version,
    },
  }) as Partial<ProjectRulesState> | null;
  return {
    rules_bootstrap_markdown: String(data?.rules_bootstrap_markdown ?? payload.rules_bootstrap_markdown),
    generated_repository_rules_markdown: String(data?.generated_repository_rules_markdown ?? ''),
    resource_version: Number(data?.resource_version ?? payload.resource_version),
  };
}

/** GET /projects/:id/rules/templates/:provider — стартовый шаблон по провайдеру. */
export async function getProjectRulesTemplate(
  projectId: string,
  provider: string,
): Promise<ProjectRulesTemplate> {
  const data = await apiRequest(`/projects/${projectId}/rules/templates/${provider}`) as Partial<ProjectRulesTemplate> | null;
  return {
    template: String(data?.template ?? ''),
    target_file: data?.target_file,
  };
}
