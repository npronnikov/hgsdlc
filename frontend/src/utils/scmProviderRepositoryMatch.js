function normalizeHost(host) {
  const normalized = String(host || '').trim().toLowerCase().replace(/\.$/, '');
  if (!normalized) {
    return '';
  }
  if (normalized.startsWith('[')) {
    return normalized.replace(/^\[|\]$/g, '');
  }
  return normalized.replace(/:\d+$/, '');
}

function hostFromUrl(value) {
  try {
    return normalizeHost(new URL(value).hostname);
  } catch (_) {
    return '';
  }
}

export function repositoryRemoteHost(repoUrl) {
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

export function providerRepositoryHosts(provider) {
  const apiHost = hostFromUrl(provider?.api_base_url || provider?.apiBaseUrl || '');
  if (!apiHost) {
    return [];
  }
  const hosts = [apiHost];
  if (apiHost.startsWith('api.')) {
    hosts.push(apiHost.slice(4));
  }
  return Array.from(new Set(hosts.filter(Boolean)));
}

export function validateRepositoryMatchesProvider(repoUrl, provider) {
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
      message: 'Repository URL must include a host.',
    };
  }
  const allowedHosts = providerRepositoryHosts(provider);
  const providerName = provider?.name || 'selected provider';
  if (allowedHosts.length === 0) {
    return {
      valid: false,
      repositoryHost,
      allowedHosts,
      message: `Selected SCM provider "${providerName}" must have API base URL to validate repository host.`,
    };
  }
  if (allowedHosts.includes(repositoryHost)) {
    return { valid: true, repositoryHost, allowedHosts };
  }
  return {
    valid: false,
    repositoryHost,
    allowedHosts,
    message: `Repository host ${repositoryHost} does not match selected SCM provider "${providerName}" hosts: ${allowedHosts.join(', ')}.`,
  };
}

export function hasRepositoryProviderMismatch(repositories, provider) {
  if (!Array.isArray(repositories)) {
    return false;
  }
  return repositories.some((repository) => (
    !validateRepositoryMatchesProvider(repository?.repo_url, provider).valid
  ));
}
