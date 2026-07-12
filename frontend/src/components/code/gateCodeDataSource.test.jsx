import { describe, it, expect, vi, beforeEach, afterEach } from 'vitest';
import { apiRequest } from '../../api/request.js';
import { createGateCodeDataSource } from './gateCodeDataSource.js';

vi.mock('../../api/request.js', () => ({ apiRequest: vi.fn() }));

describe('createGateCodeDataSource', () => {
  beforeEach(() => apiRequest.mockReset());

  describe('loadRaw', () => {
    let fetchMock;

    beforeEach(() => {
      localStorage.setItem('authToken', 'TOKEN123');
      fetchMock = vi.fn();
      vi.stubGlobal('fetch', fetchMock);
    });

    afterEach(() => {
      localStorage.removeItem('authToken');
      vi.unstubAllGlobals();
    });

    it('делает прямой fetch на /runs/{runId}/file/raw с Bearer-токеном и возвращает blob', async () => {
      const blob = new Blob(['<svg></svg>'], { type: 'image/svg+xml' });
      fetchMock.mockResolvedValue({
        ok: true,
        status: 200,
        blob: () => Promise.resolve(blob),
      });

      const ds = createGateCodeDataSource('gate-1', { runId: 'run-1' });
      const result = await ds.loadRaw('docs/demo/logo.svg');

      expect(fetchMock).toHaveBeenCalledWith(
        '/api/runs/run-1/file/raw?path=docs%2Fdemo%2Flogo.svg',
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

      const ds = createGateCodeDataSource('gate-1', { runId: 'run-1' });
      await expect(ds.loadRaw('missing.svg')).rejects.toThrow(/not_found/);
    });
  });

  it('loadChanges маппит git_changes/git_summary в общий контракт', async () => {
    apiRequest.mockResolvedValueOnce({
      git_changes: [{ path: 'a.md', status: 'modified', added: 1, removed: 0, is_binary: false }],
      run_scope_changes: [{ path: 'nodes/ai/attempt-1/report.md', status: 'present', size_bytes: 6 }],
      git_summary: { files_changed: 1, added_lines: 1, removed_lines: 0, status_label: 'Ready' },
      focus_file_path: 'a.md', review_base_head_sha: 'base', review_head_sha: 'head',
    });
    const ds = createGateCodeDataSource('gate-1');
    const res = await ds.loadChanges();
    expect(apiRequest).toHaveBeenCalledWith('/gates/gate-1/changes');
    expect(res.changes).toHaveLength(1);
    expect(res.files_changed).toBe(1);
    expect(res.added).toBe(1);
    expect(res.removed).toBe(0);
    expect(res.focusFilePath).toBe('a.md');
    expect(res.reviewBaseHeadSha).toBe('base');
    expect(res.reviewHeadSha).toBe('head');
    expect(res.statusLabel).toBe('Ready');
    expect(res.run_changes).toEqual([
      expect.objectContaining({
        path: '.hgsdlc/nodes/ai/attempt-1/report.md',
        status: 'present',
        size_bytes: 6,
        is_run_scope: true,
      }),
    ]);
  });

  it('loadChanges preserves repository groups when backend provides them', async () => {
    apiRequest.mockResolvedValueOnce({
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
      git_summary: { files_changed: 2, added_lines: 11, removed_lines: 0, status_label: 'Ready' },
    });

    const ds = createGateCodeDataSource('gate-1');
    const result = await ds.loadChanges();

    expect(result.changes.map((change) => change.repo_alias)).toEqual(['main', 'api']);
    expect(result.repositories.map((repository) => repository.alias)).toEqual(['main', 'api']);
    expect(result.repositories[1].changes[0]).toMatchObject({
      repo_alias: 'api',
      repo_path: 'src/App.java',
      path: 'api/src/App.java',
    });
  });

  it('loadChanges добавляет editable artifacts отдельно от git_changes', async () => {
    apiRequest.mockResolvedValueOnce({
      git_changes: [{ path: 'src/a.js', status: 'modified', added: 1, removed: 0, is_binary: false }],
      git_summary: { files_changed: 1, added_lines: 1, removed_lines: 0, status_label: 'Ready' },
    });
    const ds = createGateCodeDataSource('gate-1', {
      artifacts: [{ path: '.hgsdlc/nodes/human-input/attempt-1/questions.md', key: 'questions' }],
    });
    const res = await ds.loadChanges();
    expect(res.files_changed).toBe(1);
    expect(res.changes.map((item) => item.path)).toEqual([
      'src/a.js',
      '.hgsdlc/nodes/human-input/attempt-1/questions.md',
    ]);
    expect(res.changes[1]).toMatchObject({
      path: '.hgsdlc/nodes/human-input/attempt-1/questions.md',
      is_artifact: true,
    });
  });

  it('loadDiff проксирует /gates/{id}/diff с path', async () => {
    apiRequest.mockResolvedValueOnce({ patch: 'p', original_content: 'o', modified_content: 'm' });
    const ds = createGateCodeDataSource('gate-1');
    const res = await ds.loadDiff('docs/x.md');
    expect(apiRequest).toHaveBeenCalledWith('/gates/gate-1/diff?path=docs%2Fx.md');
    expect(res.modified_content).toBe('m');
  });

  it('loadDiff помечает isForm: true, когда modified_content — human-form JSON', async () => {
    const formContent = JSON.stringify({ kind: 'human-form', fields: [] });
    apiRequest.mockResolvedValueOnce({ patch: '', original_content: '', modified_content: formContent });
    const ds = createGateCodeDataSource('gate-1');
    const res = await ds.loadDiff('docs/form.json');
    expect(res.isForm).toBe(true);
  });

  it('loadDiff не помечает isForm для обычного текстового содержимого', async () => {
    apiRequest.mockResolvedValueOnce({ patch: '', original_content: '', modified_content: 'plain text\n' });
    const ds = createGateCodeDataSource('gate-1');
    const res = await ds.loadDiff('docs/plain.md');
    expect(res.isForm).toBe(false);
  });

  it('loadFile наследует isForm из loadDiff (гейт не имеет отдельного /file)', async () => {
    const formContent = JSON.stringify({ kind: 'human-form', fields: [] });
    apiRequest.mockResolvedValueOnce({ patch: '', original_content: '', modified_content: formContent });
    const ds = createGateCodeDataSource('gate-1');
    const res = await ds.loadFile('docs/form.json');
    expect(res.isForm).toBe(true);
  });

  it('submitBuffer шлёт submit-input с base64 и expected_gate_version', async () => {
    apiRequest.mockResolvedValueOnce({});
    const ds = createGateCodeDataSource('gate-1');
    await ds.submitBuffer({
      expectedGateVersion: 5,
      comment: 'from workbench',
      edits: [{ artifactKey: 'spec', path: 'docs/spec.md', scope: 'run', content: 'EDITED\n' }],
    });
    const [path, opts] = apiRequest.mock.calls.at(-1);
    expect(path).toBe('/gates/gate-1/submit-input');
    expect(opts.method).toBe('POST');
    const body = JSON.parse(opts.body);
    expect(body.expected_gate_version).toBe(5);
    expect(body.comment).toBe('from workbench');
    expect(body.artifacts[0]).toMatchObject({ artifact_key: 'spec', path: 'docs/spec.md', scope: 'run' });
    expect(atob(body.artifacts[0].content_base64)).toBe('EDITED\n');
  });
});
