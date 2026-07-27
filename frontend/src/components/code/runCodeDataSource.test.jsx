import { describe, it, expect, vi, beforeEach, afterEach } from 'vitest';
import { apiRequest } from '../../api/request.js';
import { createRunCodeDataSource } from './runCodeDataSource.js';

vi.mock('../../api/request.js', () => ({ apiRequest: vi.fn() }));

describe('runCodeDataSource', () => {
  const runId = 'run-1';
  let fetchMock;

  beforeEach(() => {
    apiRequest.mockReset();
    localStorage.setItem('authToken', 'TOKEN123');
    fetchMock = vi.fn();
    vi.stubGlobal('fetch', fetchMock);
  });

  afterEach(() => {
    localStorage.removeItem('authToken');
    vi.unstubAllGlobals();
  });

  it('делает прямой fetch с Bearer-токеном и возвращает blob', async () => {
    const blob = new Blob(['binary-bytes'], { type: 'image/png' });
    fetchMock.mockResolvedValue({
      ok: true,
      status: 200,
      blob: () => Promise.resolve(blob),
    });

    const ds = createRunCodeDataSource(runId);
    const result = await ds.loadRaw('assets/logo.png');

    expect(fetchMock).toHaveBeenCalledWith(
      '/api/runs/run-1/file/raw?path=assets%2Flogo.png',
      expect.objectContaining({
        headers: expect.objectContaining({ Authorization: 'Bearer TOKEN123' }),
      }),
    );
    expect(result).toBe(blob);
  });

  it('бросает ошибку при не-ok ответе', async () => {
    fetchMock.mockResolvedValue({
      ok: false,
      status: 404,
      text: () => Promise.resolve('not_found: File not found'),
    });

    const ds = createRunCodeDataSource(runId);
    await expect(ds.loadRaw('missing.png')).rejects.toThrow(/not_found/);
  });

  it('preserves repository change groups from run changes response', async () => {
    apiRequest.mockResolvedValueOnce({
      diff_base: 'base',
      changes: [
        { repo_alias: 'main', path: 'README.md', workspace_path: 'main/README.md', status: 'modified', added: 1, removed: 0 },
        { repo_alias: 'api', path: 'src/App.java', workspace_path: 'api/src/App.java', status: 'added', added: 10, removed: 0 },
      ],
      repositories: [
        {
          alias: 'main',
          changes: [{ path: 'README.md', workspace_path: 'main/README.md', status: 'modified', added: 1, removed: 0 }],
          files_changed: 1,
          added_lines: 1,
          removed_lines: 0,
        },
        {
          alias: 'api',
          changes: [{ path: 'src/App.java', workspace_path: 'api/src/App.java', status: 'added', added: 10, removed: 0 }],
          files_changed: 1,
          added_lines: 10,
          removed_lines: 0,
        },
      ],
      files_changed: 2,
      added: 11,
      removed: 0,
    });

    const ds = createRunCodeDataSource(runId);
    const result = await ds.loadChanges();

    expect(apiRequest).toHaveBeenCalledWith('/runs/run-1/changes');
    expect(result.repositories.map((repository) => repository.alias)).toEqual(['main', 'api']);
    expect(result.repositories[1].changes[0]).toMatchObject({
      repo_alias: 'api',
      path: 'api/src/App.java',
      repo_path: 'src/App.java',
    });
  });

  it('в мульти-репо рабочим путём делает workspace_path (alias/repoRelative), repo-relative сохраняет в repo_path', async () => {
    apiRequest.mockResolvedValueOnce({
      changes: [
        {
          repo_alias: 'main',
          path: 'src/demo/Sample.java',
          workspace_path: 'main/src/demo/Sample.java',
          status: 'modified',
          added: 12,
          removed: 0,
        },
      ],
    });

    const ds = createRunCodeDataSource(runId);
    const result = await ds.loadChanges();

    expect(result.changes[0]).toMatchObject({
      repo_alias: 'main',
      path: 'main/src/demo/Sample.java',
      repo_path: 'src/demo/Sample.java',
    });
  });
});
