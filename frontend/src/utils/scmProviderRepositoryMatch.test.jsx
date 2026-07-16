import { describe, expect, it } from 'vitest';
import {
  providerRepositoryHosts,
  repositoryRemoteHost,
  validateRepositoryMatchesProvider,
} from './scmProviderRepositoryMatch.js';

describe('SCM provider repository matching', () => {
  it('allows repositories hosted on the API host without provider-specific rules', () => {
    const provider = { name: 'Self-hosted SCM', api_base_url: 'https://bitbucket.company.local/rest/api/1.0' };

    expect(providerRepositoryHosts(provider)).toEqual(['bitbucket.company.local']);
    expect(validateRepositoryMatchesProvider(
      'ssh://git@bitbucket.company.local:7999/PRJ/repo.git',
      provider,
    ).valid).toBe(true);
  });

  it('allows repositories on the host produced by removing a leading api label', () => {
    const provider = { name: 'Cloud SCM', api_base_url: 'https://api.example.com' };

    expect(providerRepositoryHosts(provider)).toEqual(['api.example.com', 'example.com']);
    expect(validateRepositoryMatchesProvider('https://example.com/org/repo.git', provider).valid).toBe(true);
    expect(validateRepositoryMatchesProvider('git@example.com:org/repo.git', provider).valid).toBe(true);
  });

  it('does not strip api from the middle of a hostname', () => {
    const provider = { name: 'Internal SCM', api_base_url: 'https://scm-api.company.local' };

    expect(providerRepositoryHosts(provider)).toEqual(['scm-api.company.local']);
    expect(validateRepositoryMatchesProvider('git@scm.company.local:repo.git', provider).valid).toBe(false);
  });

  it('reports a mismatch with repository and provider hosts', () => {
    const provider = { name: 'Cloud SCM', api_base_url: 'https://api.example.com' };

    expect(validateRepositoryMatchesProvider('https://other.example.com/org/repo.git', provider)).toMatchObject({
      valid: false,
      message: 'Repository host other.example.com does not match selected SCM provider "Cloud SCM" hosts: api.example.com, example.com.',
    });
  });

  it('parses repository hosts from supported URL formats', () => {
    expect(repositoryRemoteHost('https://Example.com/org/repo.git')).toBe('example.com');
    expect(repositoryRemoteHost('ssh://git@example.com:7999/org/repo.git')).toBe('example.com');
    expect(repositoryRemoteHost('git@example.com:org/repo.git')).toBe('example.com');
  });
});
