import { beforeEach, describe, expect, it, vi } from 'vitest';
import {
  getProject,
  getProjectCommitSettings,
  getProjectPublicationTemplates,
  listScmProviderConfigs,
} from '../../projects/api/projectsApi';
import { loadProjectSettings } from './projectSettingsApi';

vi.mock('../../projects/api/projectsApi', async () => ({
  ...await vi.importActual<typeof import('../../projects/api/projectsApi')>('../../projects/api/projectsApi'),
  getProject: vi.fn(),
  getProjectCommitSettings: vi.fn(),
  getProjectPublicationTemplates: vi.fn(),
  listScmProviderConfigs: vi.fn(),
}));

beforeEach(() => {
  vi.resetAllMocks();
  vi.mocked(getProjectPublicationTemplates).mockResolvedValue({});
  vi.mocked(listScmProviderConfigs).mockResolvedValue([]);
});

describe('loadProjectSettings', () => {
  it('retries mismatched reads and returns repositories with the matching mode and version', async () => {
    vi.mocked(getProject)
      .mockResolvedValueOnce({ id: 'project-a', name: 'A', resource_version: 3,
        repositories: [{ alias: 'main', repo_url: 'stale.git' }] })
      .mockResolvedValueOnce({ id: 'project-a', name: 'A', resource_version: 4,
        repositories: [{ alias: 'main', repo_url: 'current.git' }] });
    vi.mocked(getProjectCommitSettings).mockResolvedValue({
      gate_commit_identity_mode: 'platform_user', resource_version: 4,
    });

    const state = await loadProjectSettings('project-a');

    expect(getProject).toHaveBeenCalledTimes(2);
    expect(getProjectCommitSettings).toHaveBeenCalledTimes(2);
    expect(state.project?.repositories?.[0]?.repo_url).toBe('current.git');
    expect(state.project?.resource_version).toBe(state.commitSettings.resource_version);
    expect(state.commitSettings.gate_commit_identity_mode).toBe('platform_user');
  });

  it('fails after bounded mismatches instead of returning a forged version', async () => {
    vi.mocked(getProject).mockResolvedValue({ id: 'project-a', name: 'A', resource_version: 3,
      repositories: [{ alias: 'main', repo_url: 'stale.git' }] });
    vi.mocked(getProjectCommitSettings).mockResolvedValue({
      gate_commit_identity_mode: 'platform_user', resource_version: 4,
    });

    await expect(loadProjectSettings('project-a')).rejects.toThrow('version');
    expect(getProject).toHaveBeenCalledTimes(3);
    expect(getProjectCommitSettings).toHaveBeenCalledTimes(3);
  });
});
