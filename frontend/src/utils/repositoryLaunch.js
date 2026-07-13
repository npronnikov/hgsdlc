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
  }));
}

export function repositoryAliases(project) {
  return projectRepositories(project).map((repository) => repository.alias);
}

export function defaultRepositoryAliasesForFlow(project, flowDetails) {
  const aliases = repositoryAliases(project);
  if (aliases.length === 0) {
    return [];
  }
  if (isMultirepositoryFlow(flowDetails)) {
    const flowAliases = extractFlowRepositoryAliases(flowDetails);
    return flowAliases.length > 0 ? aliases.slice(0, flowAliases.length) : aliases;
  }
  return [aliases[0]];
}

export function buildRepositoryLaunchPayload({
  flow,
  project,
  aliases,
  repositoryAliasMapping,
  flowRepositoryAlias,
}) {
  const selectedAliases = (Array.isArray(aliases) ? aliases : [])
    .map((alias) => String(alias || '').trim())
    .filter(Boolean);
  if (!isMultirepositoryFlow(flow)) {
    const payload = selectedAliases.length > 0 ? { repository_aliases: selectedAliases } : {};
    const normalizedFlowRepositoryAlias = String(flowRepositoryAlias || '').trim();
    if (normalizedFlowRepositoryAlias) {
      payload.flow_repository_alias = normalizedFlowRepositoryAlias;
    }
    return payload;
  }
  const availableAliases = new Set(repositoryAliases(project));
  const flowAliases = extractFlowRepositoryAliases(flow);
  const defaultAliases = flowAliases.length > 0
    ? flowAliases
    : repositoryAliases(project);
  const uniqueAliases = Array.from(new Set((selectedAliases.length > 0 ? selectedAliases : defaultAliases)
    .filter((alias) => availableAliases.has(alias))));
  const mapping = repositoryAliasMapping
    || buildRepositoryAliasMapping({ flowAliases, selectedAliases: uniqueAliases })
    || {};
  return {
    repository_aliases: uniqueAliases,
    repository_alias_mapping: mapping,
  };
}
