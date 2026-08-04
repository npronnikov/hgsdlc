/**
 * Repository launch payload builder. Порт дословный из frontend/src/utils/repositoryLaunch.js.
 *
 * Используется product pipeline (POST /projects/:id/runs) — извлекает alias'ы и строит
 * repository_aliases / repository_alias_mapping в зависимости от multirepository flow.
 */

import { parse as parseYaml } from 'yaml';
import type { PipelineFlow, PipelineProject } from './pipelineApi';

const MAIN_REPOSITORY_ALIAS = 'main';

interface ProjectRepository {
  alias: string;
  repo_url: string;
  default_branch: string;
}

export function projectRepositories(
  project: PipelineProject | null | undefined,
): ProjectRepository[] {
  const fallback = project as unknown as { repo_url?: string; default_branch?: string } | null;
  const repositories =
    Array.isArray(project?.repositories) && project.repositories.length > 0
      ? project.repositories
      : fallback?.repo_url
        ? [
            {
              alias: MAIN_REPOSITORY_ALIAS,
              repo_url: fallback.repo_url,
              default_branch: fallback.default_branch,
            },
          ]
        : [];
  return repositories
    .map((repository, index) => ({
      alias: String(repository?.alias || (index === 0 ? MAIN_REPOSITORY_ALIAS : '')).trim(),
      repo_url: repository?.repo_url || '',
      default_branch: repository?.default_branch || 'main',
    }))
    .filter((repository) => repository.alias);
}

export function isMultirepositoryFlow(flow: PipelineFlow | null | undefined): boolean {
  if (flow?.multirepository !== undefined && flow?.multirepository !== null) {
    return Boolean(flow.multirepository);
  }
  if (!flow?.flow_yaml) {
    return false;
  }
  try {
    const parsed = parseYaml(flow.flow_yaml) as { multirepository?: boolean } | null;
    return Boolean(parsed?.multirepository);
  } catch {
    return false;
  }
}

export function repositoryAliases(project: PipelineProject | null | undefined): string[] {
  return projectRepositories(project).map((repository) => repository.alias);
}

function extractFlowRepositoryAliases(flow: PipelineFlow | null | undefined): string[] {
  if (!flow?.flow_yaml) return [];
  try {
    const parsed = parseYaml(flow.flow_yaml) as
      | { repositories?: Array<{ alias?: string }> | Record<string, { alias?: string }> }
      | null;
    if (Array.isArray(parsed?.repositories)) {
      return parsed.repositories
        .map((r) => String(r?.alias || '').trim())
        .filter(Boolean);
    }
    if (parsed?.repositories && typeof parsed.repositories === 'object') {
      return Object.values(parsed.repositories)
        .map((r) => String((r as { alias?: string })?.alias || '').trim())
        .filter(Boolean);
    }
    return [];
  } catch {
    return [];
  }
}

function buildRepositoryAliasMapping({
  flowAliases,
  selectedAliases,
}: {
  flowAliases: string[];
  selectedAliases: string[];
}): Record<string, string> | null {
  if (flowAliases.length === 0 || selectedAliases.length === 0) {
    return null;
  }
  const selectedAliasSet = new Set(selectedAliases);
  const usedSelectedAliases = new Set<string>();
  const mapping: Record<string, string> = {};

  flowAliases.forEach((alias) => {
    if (selectedAliasSet.has(alias)) {
      mapping[alias] = alias;
      usedSelectedAliases.add(alias);
    }
  });

  flowAliases.forEach((alias) => {
    if (Object.prototype.hasOwnProperty.call(mapping, alias)) {
      return;
    }
    const match = selectedAliases.find((selectedAlias) => !usedSelectedAliases.has(selectedAlias));
    if (match) {
      mapping[alias] = match;
      usedSelectedAliases.add(match);
    }
  });

  return Object.keys(mapping).length > 0 ? mapping : null;
}

export interface BuildRepositoryLaunchPayloadArgs {
  flow: PipelineFlow | null | undefined;
  project: PipelineProject | null | undefined;
  aliases?: string[];
  repositoryAliasMapping?: Record<string, string> | null;
  flowRepositoryAlias?: string | null;
}

export function buildRepositoryLaunchPayload({
  flow,
  project,
  aliases,
  repositoryAliasMapping,
  flowRepositoryAlias,
}: BuildRepositoryLaunchPayloadArgs): Record<string, unknown> {
  const selectedAliases = (Array.isArray(aliases) ? aliases : [])
    .map((alias) => String(alias || '').trim())
    .filter(Boolean);
  if (!isMultirepositoryFlow(flow)) {
    const payload: Record<string, unknown> =
      selectedAliases.length > 0 ? { repository_aliases: selectedAliases } : {};
    const normalizedFlowRepositoryAlias = String(flowRepositoryAlias || '').trim();
    if (normalizedFlowRepositoryAlias) {
      payload.flow_repository_alias = normalizedFlowRepositoryAlias;
    }
    return payload;
  }
  // Product-pipeline (POST /projects/:id/runs) передаёт только flow/project/aliases и
  // НЕ передаёт repositoryAliasMapping. По v1-контракту (ProductPipelineMvp.jsx:616-623,
  // commit dd3e14f1 «constrain product owner launches») product-pipeline ВСЕГДА шлёт
  // хардкод repository_aliases:[firstAlias] без repository_alias_mapping, даже для
  // multirepo-flow. RunLaunch/Schedule всегда явно передают repositoryAliasMapping
  // (определённый объект, возможно пустой) — для них сохраняем полную multirepo-сборку
  // с mapping. Поэтому отсутствие repositoryAliasMapping (= undefined) однозначно
  // маркирует constrained product-owner launch.
  if (repositoryAliasMapping === undefined) {
    return selectedAliases.length > 0 ? { repository_aliases: selectedAliases } : {};
  }
  const availableAliases = new Set(repositoryAliases(project));
  const flowAliases = extractFlowRepositoryAliases(flow);
  const defaultAliases = flowAliases.length > 0 ? flowAliases : repositoryAliases(project);
  const uniqueAliases = Array.from(
    new Set(
      (selectedAliases.length > 0 ? selectedAliases : defaultAliases).filter((alias) =>
        availableAliases.has(alias),
      ),
    ),
  );
  const mapping =
    repositoryAliasMapping ||
    buildRepositoryAliasMapping({ flowAliases, selectedAliases: uniqueAliases }) ||
    {};
  return {
    repository_aliases: uniqueAliases,
    repository_alias_mapping: mapping,
  };
}
