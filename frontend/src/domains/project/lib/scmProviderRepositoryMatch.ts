/**
 * Валидация соответствия URL репозитория выбранному SCM provider'у.
 * Порт дословный из frontend/src/utils/scmProviderRepositoryMatch.js.
 *
 * Чистые функции: используются как project/projects (Projects.jsx), так и
 * project/settings (ProjectSettings.jsx) для предупреждения о mismatch в форме
 * Repositories. Здесь — единственный источник (frontend/ дублировал их в 2 местах).
 */

import type { TFunction } from 'i18next';

interface ProviderLike {
  api_base_url?: string | null;
  apiBaseUrl?: string | null;
  name?: string | null;
}

export interface ValidationResult {
  valid: boolean;
  repositoryHost?: string;
  allowedHosts?: string[];
  message?: string;
}

function normalizeHost(host: string | null | undefined): string {
  const normalized = String(host || '').trim().toLowerCase().replace(/\.$/, '');
  if (!normalized) {
    return '';
  }
  if (normalized.startsWith('[')) {
    return normalized.replace(/^\[|\]$/g, '');
  }
  return normalized.replace(/:\d+$/, '');
}

function hostFromUrl(value: string): string {
  try {
    return normalizeHost(new URL(value).hostname);
  } catch {
    return '';
  }
}

export function repositoryRemoteHost(repoUrl: string | null | undefined): string {
  const value = String(repoUrl || '').trim();
  if (!value) {
    return '';
  }
  const schemeHost = hostFromUrl(value);
  if (schemeHost) {
    return schemeHost;
  }
  const scpLike = value.match(/^(?:[^@\s]+@)?([^:/\s]+):.+$/);
  return normalizeHost(scpLike?.[1] || '');
}

export function providerRepositoryHosts(provider: ProviderLike | null | undefined): string[] {
  const apiHost = hostFromUrl(
    String(provider?.api_base_url || provider?.apiBaseUrl || ''),
  );
  if (!apiHost) {
    return [];
  }
  const hosts = [apiHost];
  if (apiHost.startsWith('api.')) {
    hosts.push(apiHost.slice(4));
  }
  return Array.from(new Set(hosts.filter(Boolean)));
}

export function validateRepositoryMatchesProvider(
  repoUrl: string | null | undefined,
  provider: ProviderLike | null | undefined,
  t?: TFunction,
): ValidationResult {
  const value = String(repoUrl || '').trim();
  if (!value || !provider) {
    return { valid: true };
  }
  const repositoryHost = repositoryRemoteHost(value);
  if (!repositoryHost) {
    return {
      valid: false,
      repositoryHost: '',
      allowedHosts: [],
      message: t?.('projects.scmRepoUrlNoHost') ?? 'Repository URL must include a host.',
    };
  }
  const allowedHosts = providerRepositoryHosts(provider);
  const providerName =
    provider?.name || t?.('projects.scmSelectedProviderFallback') || 'selected provider';
  if (allowedHosts.length === 0) {
    return {
      valid: false,
      repositoryHost,
      allowedHosts,
      message:
        t?.('projects.scmProviderNoApiBase', { provider: providerName }) ??
        `Selected SCM provider "${providerName}" must have API base URL to validate repository host.`,
    };
  }
  if (allowedHosts.includes(repositoryHost)) {
    return { valid: true, repositoryHost, allowedHosts };
  }
  return {
    valid: false,
    repositoryHost,
    allowedHosts,
    message:
      t?.('projects.scmProviderHostMismatch', {
        host: repositoryHost,
        provider: providerName,
        hosts: allowedHosts.join(', '),
      }) ??
      `Repository host ${repositoryHost} does not match selected SCM provider "${providerName}" hosts: ${allowedHosts.join(', ')}.`,
  };
}

interface RepositoryRowLike {
  repo_url?: string | null;
}

export function hasRepositoryProviderMismatch(
  repositories: RepositoryRowLike[] | null | undefined,
  provider: ProviderLike | null | undefined,
): boolean {
  if (!Array.isArray(repositories)) {
    return false;
  }
  return repositories.some(
    (repository) => !validateRepositoryMatchesProvider(repository?.repo_url, provider).valid,
  );
}
