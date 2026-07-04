import { describe, it, expect, vi, beforeEach, afterEach } from 'vitest';
import { apiRequest } from '../../api/request.js';
import { createGateCodeDataSource } from './gateCodeDataSource.js';

vi.mock('../../api/request.js', () => ({ apiRequest: vi.fn() }));

describe('createGateCodeDataSource', () => {
  beforeEach(() => { apiRequest.mockReset(); });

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

  it('loadDiff роутит editable-артефакт на /artifact/diff (original=source, modified=current)', async () => {
    apiRequest.mockImplementation(async (path) => {
      if (path.startsWith('/gates/g1/artifact/diff')) {
        return { artifact_key: 'design', original_content: 'ORIG', modified_content: 'CUR', is_binary: false, too_large: false };
      }
      throw new Error(`unexpected ${path}`);
    });
    const ds = createGateCodeDataSource('g1', { runId: 'r1', artifacts: [{ key: 'design', path: 'docs/design.md' }] });
    const diff = await ds.loadDiff('docs/design.md');
    expect(apiRequest).toHaveBeenCalledWith(expect.stringContaining('/gates/g1/artifact/diff?key=design'));
    expect(diff.original_content).toBe('ORIG');
    expect(diff.modified_content).toBe('CUR');
  });

  it('loadDiff для НЕ-артефакта идёт в git /gates/{id}/diff', async () => {
    apiRequest.mockImplementation(async (path) => {
      if (path.startsWith('/gates/g1/diff')) {
        return { patch: '', original_content: 'a', modified_content: 'b', is_binary: false, too_large: false };
      }
      throw new Error(`unexpected ${path}`);
    });
    const ds = createGateCodeDataSource('g1', { runId: 'r1', artifacts: [{ key: 'design', path: 'docs/design.md' }] });
    await ds.loadDiff('src/other.js');
    expect(apiRequest).toHaveBeenCalledWith(expect.stringContaining('/gates/g1/diff?'));
  });

  it('loadChanges делает union git_changes + артефакты с флагом is_artifact и дедупом', async () => {
    apiRequest.mockResolvedValue({
      git_changes: [{ path: 'docs/design.md', status: 'modified' }, { path: 'src/other.js', status: 'modified' }],
      git_summary: { files_changed: 2 },
    });
    const ds = createGateCodeDataSource('g1', {
      runId: 'r1',
      artifacts: [{ key: 'design', path: 'docs/design.md' }, { key: 'spec', path: 'run/spec.md' }],
    });
    const { changes } = await ds.loadChanges();
    const design = changes.find((c) => c.path === 'docs/design.md');
    const spec = changes.find((c) => c.path === 'run/spec.md');
    const other = changes.find((c) => c.path === 'src/other.js');
    expect(design.is_artifact).toBe(true);       // git-change совпал с артефактом → помечен
    expect(spec.is_artifact).toBe(true);          // run-артефакт добавлен отдельной строкой
    expect(other.is_artifact).toBeFalsy();        // обычный git-change
    expect(changes.filter((c) => c.path === 'docs/design.md')).toHaveLength(1); // дедуп
  });
});
