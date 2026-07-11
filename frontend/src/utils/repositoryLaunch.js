import { parse as parseYaml } from 'yaml';
import {
  buildRepositoryAliasMapping,
  extractFlowRepositoryAliases,
} from './flowRepositoryAliases.js';

const MAIN_REPOSITORY_ALIAS = 'main';

export function projectRepositories(project) {
  const repositories = Array.isArray(project?.repositories) && project.repositories.length > 0
    ? project.repositories
    : [{
        alias: MAIN_REPOSITORY_ALIAS,
        repo_url: project?.repo_url || '',
        default_branch: project?.default_branch || 'main',
      }];
  return repositories
    .map((repository, index) => ({
      alias: String(repository?.alias || (index === 0 ? MAIN_REPOSITORY_ALIAS : '')).trim(),
      repo_url: repository?.repo_url || '',
      default_branch: repository?.default_branch || project?.default_branch || 'main',
    }))
    .filter((repository) => repository.alias);
}

export function isMultirepositoryFlow(flowDetails) {
  if (flowDetails?.multirepository !== undefined && flowDetails?.multirepository !== null) {
    return Boolean(flowDetails.multirepository);
  }
  if (!flowDetails?.flow_yaml) {
    return false;
  }
  try {
    const parsed = parseYaml(flowDetails.flow_yaml);
    return Boolean(parsed?.multirepository);
  } catch (_) {
    return false;
  }
}

export function repositoryAliasOptions(project) {
  return projectRepositories(project).map((repository) => ({
    value: repository.alias,
    label: repository.alias,
    disabled: repository.alias === MAIN_REPOSITORY_ALIAS,
  }));
}

export function repositoryAliases(project) {
  return projectRepositories(project).map((repository) => repository.alias);
}

export function buildRepositoryLaunchPayload({ flow, project, aliases, repositoryAliasMapping }) {
  if (!isMultirepositoryFlow(flow)) {
    return {};
  }
  const availableAliases = new Set(repositoryAliases(project));
  const flowAliases = extractFlowRepositoryAliases(flow);
  const defaultAliases = flowAliases.length > 0
    ? [MAIN_REPOSITORY_ALIAS, ...flowAliases]
    : repositoryAliases(project);
  const selectedAliases = (Array.isArray(aliases) && aliases.length > 0 ? aliases : defaultAliases)
    .map((alias) => String(alias || '').trim())
    .filter((alias) => alias && availableAliases.has(alias));
  const normalizedAliases = selectedAliases.includes(MAIN_REPOSITORY_ALIAS)
    ? selectedAliases
    : [MAIN_REPOSITORY_ALIAS, ...selectedAliases];
  const uniqueAliases = Array.from(new Set(normalizedAliases));
  const mapping = repositoryAliasMapping
    || buildRepositoryAliasMapping({ flowAliases, selectedAliases: uniqueAliases })
    || {};
  return {
    repository_aliases: uniqueAliases,
    repository_alias_mapping: mapping,
  };
}
