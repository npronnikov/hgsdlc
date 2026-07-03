import { describe, it, expect, vi, beforeEach } from 'vitest';
import { apiRequest } from '../../api/request.js';
import { createGateCodeDataSource } from './gateCodeDataSource.js';

vi.mock('../../api/request.js', () => ({ apiRequest: vi.fn() }));

describe('createGateCodeDataSource', () => {
  beforeEach(() => apiRequest.mockReset());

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
});
