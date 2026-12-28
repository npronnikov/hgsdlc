// Слитный сьют: 7 исходных файлов (рецепт merge-suites v2 + канонический мок-харнесс).

import { describe, it, expect, vi, beforeEach, afterEach } from 'vitest';
import { encodeBase64 } from './api/base64';
import { apiRequest, apiRequestBlob } from '@shared/api/request';
import { createGateCodeDataSource } from './api/gateCodeDataSource';
import { createRunCodeDataSource } from './api/runCodeDataSource';
import { baseName, changeStatusMeta, diffBaseLabel, formatChangeStat, sortTreeNodes } from './model/codeReview';
import type { CodeChange, CodeTreeNode } from './model/types';
import { dbmlToMermaid } from './model/dbmlToMermaid';
import { discussionPaneWidth, filePaneWidth } from './model/paneWidths';
import { matchesSelection, textInRange } from './model/selectionContext';
import { selectionContext } from '../gate/testing/commentFixtures';

vi.mock('@shared/api/request', () => ({
  apiRequest: vi.fn(),
  apiRequestBlob: vi.fn(),
  UNAUTHORIZED_EVENT: 'auth:unauthorized',
}));

describe('base64.test', () => {
describe('encodeBase64', () => {
  it('кодирует ASCII', () => {
    expect(encodeBase64('hello')).toBe(btoa('hello'));
  });
  it('кодирует UTF-8 (кириллица) без потерь', () => {
    const src = 'Привет, мир\n';
    // декодируем обратно через TextDecoder на байтах atob
    const bytes = Uint8Array.from(atob(encodeBase64(src)), (c) => c.charCodeAt(0));
    expect(new TextDecoder().decode(bytes)).toBe(src);
  });
});
});

describe('gateCodeDataSource.test', () => {
describe('createGateCodeDataSource', () => {
  beforeEach(() => {
    vi.mocked(apiRequest).mockReset();
    vi.mocked(apiRequestBlob).mockReset();
    localStorage.setItem('authToken', 'TOKEN123');
  });

  afterEach(() => {
    localStorage.removeItem('authToken');
  });

  describe('loadRaw', () => {
    it('в v2 ходит через apiRequestBlob на /runs/{runId}/file/raw (исправление auth-bypass: v1 звал сырой fetch)', async () => {
      const blob = new Blob(['<svg></svg>'], { type: 'image/svg+xml' });
      vi.mocked(apiRequestBlob).mockResolvedValue(blob);

      const ds = createGateCodeDataSource('gate-1', { runId: 'run-1' });
      const result = await ds.loadRaw!('docs/demo/logo.svg');

      expect(apiRequestBlob).toHaveBeenCalledWith(
        '/runs/run-1/file/raw?path=docs%2Fdemo%2Flogo.svg',
      );
      expect(result).toBe(blob);
    });

    it('бросает ошибку при не-ok ответе', async () => {
      vi.mocked(apiRequestBlob).mockRejectedValue(new Error('not_found: File not found'));

      const ds = createGateCodeDataSource('gate-1', { runId: 'run-1' });
      await expect(ds.loadRaw!('missing.svg')).rejects.toThrow(/not_found/);
    });

    it('rejects loadRaw без runId (гейт не имеет своего /raw эндпоинта)', async () => {
      const ds = createGateCodeDataSource('gate-1');
      await expect(ds.loadRaw!('missing.svg')).rejects.toThrow(/runId is required/);
    });
  });

  it('loadChanges маппит git_changes/git_summary в общий контракт', async () => {
    vi.mocked(apiRequest).mockResolvedValueOnce({
      git_changes: [{ path: 'a.md', status: 'modified', added: 1, removed: 0, is_binary: false }],
      run_scope_changes: [{ path: 'nodes/ai/attempt-1/report.md', status: 'present', size_bytes: 6 }],
      git_summary: { files_changed: 1, added_lines: 1, removed_lines: 0, status_label: 'Ready' },
      focus_file_path: 'a.md',
      review_base_head_sha: 'base',
      review_head_sha: 'head',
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
    vi.mocked(apiRequest).mockResolvedValueOnce({
      repositories: [
        {
          alias: 'main',
          changes: [
            {
              path: 'README.md',
              workspace_path: 'main/README.md',
              status: 'modified',
              added: 1,
              removed: 0,
            },
          ],
          files_changed: 1,
          added_lines: 1,
          removed_lines: 0,
        },
        {
          alias: 'api',
          changes: [
            {
              path: 'src/App.java',
              workspace_path: 'api/src/App.java',
              status: 'added',
              added: 10,
              removed: 0,
            },
          ],
          files_changed: 1,
          added_lines: 10,
          removed_lines: 0,
        },
      ],
      git_summary: { files_changed: 2, added_lines: 11, removed_lines: 0, status_label: 'Ready' },
    });

    const ds = createGateCodeDataSource('gate-1');
    const result = await ds.loadChanges();

    expect(result.changes?.map((change) => change.repo_alias)).toEqual(['main', 'api']);
    expect(result.repositories?.map((repository) => repository.alias)).toEqual(['main', 'api']);
    expect(result.repositories?.[1]?.changes[0]).toMatchObject({
      repo_alias: 'api',
      repo_path: 'src/App.java',
      path: 'api/src/App.java',
    });
  });

  it('normalizes repo-relative focus_file_path to the matching workspace path', async () => {
    vi.mocked(apiRequest).mockResolvedValueOnce({
      git_changes: [
        {
          repo_alias: 'repo',
          path: 'README.md',
          workspace_path: 'repo/README.md',
          status: 'modified',
        },
      ],
      git_summary: { files_changed: 1, added_lines: 1, removed_lines: 1 },
      focus_file_path: 'README.md',
    });

    const result = await createGateCodeDataSource('gate-1').loadChanges();

    expect(result.changes?.[0]?.path).toBe('repo/README.md');
    expect(result.focusFilePath).toBe('repo/README.md');
  });

  it('loadChanges добавляет editable artifacts отдельно от git_changes', async () => {
    vi.mocked(apiRequest).mockResolvedValueOnce({
      git_changes: [{ path: 'src/a.js', status: 'modified', added: 1, removed: 0, is_binary: false }],
      git_summary: { files_changed: 1, added_lines: 1, removed_lines: 0, status_label: 'Ready' },
    });
    const ds = createGateCodeDataSource('gate-1', {
      artifacts: [{ path: '.hgsdlc/nodes/human-input/attempt-1/questions.md', key: 'questions' }],
    });
    const res = await ds.loadChanges();
    expect(res.files_changed).toBe(1);
    expect(res.changes?.map((item) => item.path)).toEqual([
      'src/a.js',
      '.hgsdlc/nodes/human-input/attempt-1/questions.md',
    ]);
    expect(res.changes?.[1]).toMatchObject({
      path: '.hgsdlc/nodes/human-input/attempt-1/questions.md',
      is_artifact: true,
    });
  });

  it('loadDiff проксирует /gates/{id}/diff с path', async () => {
    vi.mocked(apiRequest).mockResolvedValueOnce({
      patch: 'p',
      original_content: 'o',
      modified_content: 'm',
    });
    const ds = createGateCodeDataSource('gate-1');
    const res = await ds.loadDiff('docs/x.md');
    expect(apiRequest).toHaveBeenCalledWith('/gates/gate-1/diff?path=docs%2Fx.md');
    expect(res.modified_content).toBe('m');
  });

  it.each([
    ['styles.css', 'css'],
    ['logo.SVG', 'xml'],
    ['index.html', 'html'],
    ['details.htm', 'html'],
  ])('provides the Monaco language for %s in Gate Source', async (path, language) => {
    vi.mocked(apiRequest).mockResolvedValue({ modified_content: 'content' });
    const ds = createGateCodeDataSource('gate-1');
    expect(await ds.loadFile(path)).toMatchObject({ language });
  });

  it('loadDiff помечает isForm: true, когда modified_content — human-form JSON', async () => {
    const formContent = JSON.stringify({ kind: 'human-form', fields: [] });
    vi.mocked(apiRequest).mockResolvedValueOnce({
      patch: '',
      original_content: '',
      modified_content: formContent,
    });
    const ds = createGateCodeDataSource('gate-1');
    const res = await ds.loadDiff('docs/form.json');
    expect(res.isForm).toBe(true);
  });

  it('loadDiff не помечает isForm для обычного текстового содержимого', async () => {
    vi.mocked(apiRequest).mockResolvedValueOnce({
      patch: '',
      original_content: '',
      modified_content: 'plain text\n',
    });
    const ds = createGateCodeDataSource('gate-1');
    const res = await ds.loadDiff('docs/plain.md');
    expect(res.isForm).toBe(false);
  });

  it('loadFile наследует isForm из loadDiff (гейт не имеет отдельного /file)', async () => {
    const formContent = JSON.stringify({ kind: 'human-form', fields: [] });
    vi.mocked(apiRequest).mockResolvedValueOnce({
      patch: '',
      original_content: '',
      modified_content: formContent,
    });
    const ds = createGateCodeDataSource('gate-1');
    const res = await ds.loadFile('docs/form.json');
    expect(res.isForm).toBe(true);
  });

  it('loadFile preserves the explicit deleted placeholder returned by the gate diff API', async () => {
    vi.mocked(apiRequest).mockResolvedValueOnce({
      patch: '',
      original_content: '',
      modified_content: '',
      is_deleted: true,
    });
    const ds = createGateCodeDataSource('gate-1');

    const res = await ds.loadFile('.hgsdlc/nodes/review/attempt-1/removed.md');

    expect(res).toMatchObject({ content: '', deleted: true });
  });

  it('submits the edit buffer with its version and a UUID key', async () => {
    const receipt = { command_id: 'command-1', next_run_status: 'queued' };
    vi.mocked(apiRequest).mockResolvedValueOnce(receipt);
    const ds = createGateCodeDataSource('gate-1');
    await expect(ds.submitBuffer!({
      expectedGateVersion: 5,
      comment: 'from workbench',
      edits: [{ artifactKey: 'spec', path: 'docs/spec.md', scope: 'run', content: 'EDITED\n' }],
    })).resolves.toEqual(receipt);
    const [path, opts] = vi.mocked(apiRequest).mock.calls.at(-1)!;
    expect(path).toBe('/gates/gate-1/submit-input');
    expect(opts?.method).toBe('POST');
    expect(new Headers(opts?.headers).get('Idempotency-Key') ?? '')
      .toMatch(/^[a-f0-9]{8}-(?:[a-f0-9]{4}-){3}[a-f0-9]{12}$/);
    const body = JSON.parse((opts as { body: string }).body);
    expect(body.expected_gate_version).toBe(5);
    expect(body.comment).toBe('from workbench');
    expect(body.artifacts[0]).toMatchObject({
      artifact_key: 'spec',
      path: 'docs/spec.md',
      scope: 'run',
    });
    expect(atob(body.artifacts[0].content_base64)).toBe('EDITED\n');
  });
});

it('preserves concrete repository/path/revisions for diff and Source, without fabricated artifact context', async () => {
  const metadata = { repository_alias: 'backend', file_path: 'src/a.ts', base_sha: 'a'.repeat(40), head_sha: 'b'.repeat(40), is_working_tree: true };
  vi.mocked(apiRequest).mockResolvedValue({ ...metadata, original_content: 'old', modified_content: 'new' });
  const source = createGateCodeDataSource('gate-1');
  expect(await source.loadDiff('backend/src/a.ts')).toMatchObject(metadata);
  expect(await source.loadFile('backend/src/a.ts')).toMatchObject({ ...metadata, content: 'new', original_content: 'old' });
  vi.mocked(apiRequest).mockResolvedValue({ original_content: '', modified_content: 'artifact' });
  expect((await source.loadDiff('.hgsdlc/report.md')).repository_alias).toBeUndefined();
});
});

describe('runCodeDataSource.test', () => {
describe('runCodeDataSource', () => {
  const runId = 'run-1';

  beforeEach(() => {
    vi.mocked(apiRequest).mockReset();
    vi.mocked(apiRequestBlob).mockReset();
    localStorage.setItem('authToken', 'TOKEN123');
  });

  afterEach(() => {
    localStorage.removeItem('authToken');
  });

  it('loadRaw: в v2 ходит через apiRequestBlob (исправление auth-bypass: v1 звал сырой fetch)', async () => {
    const blob = new Blob(['binary-bytes'], { type: 'image/png' });
    vi.mocked(apiRequestBlob).mockResolvedValue(blob);

    const ds = createRunCodeDataSource(runId);
    const result = await ds.loadRaw!('assets/logo.png');

    expect(apiRequestBlob).toHaveBeenCalledWith('/runs/run-1/file/raw?path=assets%2Flogo.png');
    expect(result).toBe(blob);
  });

  it('бросает ошибку при не-ok ответе', async () => {
    vi.mocked(apiRequestBlob).mockRejectedValue(new Error('not_found: File not found'));

    const ds = createRunCodeDataSource(runId);
    await expect(ds.loadRaw!('missing.png')).rejects.toThrow(/not_found/);
  });

  it('preserves repository change groups from run changes response', async () => {
    vi.mocked(apiRequest).mockResolvedValueOnce({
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
    expect(result.repositories?.map((repository) => repository.alias)).toEqual(['main', 'api']);
    expect(result.repositories?.[1]?.changes[0]).toMatchObject({
      repo_alias: 'api',
      path: 'api/src/App.java',
      repo_path: 'src/App.java',
    });
  });

  it('в мульти-репо рабочим путём делает workspace_path (alias/repoRelative), repo-relative сохраняет в repo_path', async () => {
    vi.mocked(apiRequest).mockResolvedValueOnce({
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

    expect(result.changes?.[0]).toMatchObject({
      repo_alias: 'main',
      path: 'main/src/demo/Sample.java',
      repo_path: 'src/demo/Sample.java',
    });
  });
});
});

describe('codeReview.test', () => {
describe('codeReview helpers', () => {
  it('changeStatusMeta maps known statuses and falls back', () => {
    expect(changeStatusMeta('modified')?.short).toBe('M');
    expect(changeStatusMeta('untracked')?.short).toBe('U');
    expect(changeStatusMeta(null)).toBeNull();
    expect(changeStatusMeta('weird')?.short).toBe('•');
  });

  it('formatChangeStat renders +/- and handles binary/zero', () => {
    expect(formatChangeStat({ added: 5, removed: 2 } as CodeChange)).toBe('+5 −2');
    expect(formatChangeStat({ added: 3, removed: 0 } as CodeChange)).toBe('+3');
    expect(formatChangeStat({ added: 0, removed: 0 } as CodeChange)).toBe('');
    expect(formatChangeStat({ is_binary: true } as CodeChange)).toBe('binary');
  });

  it('diffBaseLabel describes the baseline', () => {
    expect(diffBaseLabel('run_base')).toBe('Since run start');
    expect(diffBaseLabel('head')).toBe('Since last commit');
    expect(diffBaseLabel('other')).toBe('');
  });

  it('sortTreeNodes puts directories first then alphabetical', () => {
    const sorted = sortTreeNodes<CodeTreeNode>([
      { name: 'Zed.java', kind: 'file', path: 'Zed.java' },
      { name: 'src', kind: 'dir', path: 'src' },
      { name: 'app', kind: 'dir', path: 'app' },
      { name: 'README.md', kind: 'file', path: 'README.md' },
    ]).map((n) => n.name);
    expect(sorted).toEqual(['app', 'src', 'README.md', 'Zed.java']);
  });

  it('baseName extracts the final path segment', () => {
    expect(baseName('src/main/App.java')).toBe('App.java');
    expect(baseName('README.md')).toBe('README.md');
    expect(baseName('dir/')).toBe('dir');
  });
});
});

describe('dbmlToMermaid.test', () => {
describe('dbmlToMermaid', () => {
  it('конвертирует простые таблицы и связь в mermaid erDiagram', () => {
    const dbml = `
Table users {
  id int [pk]
  email varchar
}

Table posts {
  id int [pk]
  user_id int
  title varchar
}

Ref: posts.user_id > users.id
`;
    const { chart, warnings } = dbmlToMermaid(dbml);
    expect(chart).toMatch(/^erDiagram/);
    expect(chart).toContain('users');
    expect(chart).toContain('posts');
    expect(chart).toContain('||--o{');
    expect(warnings).toEqual([]);
  });

  it('невалидный DBML бросает понятную ошибку, а не падает молча', () => {
    expect(() => dbmlToMermaid('Table { garbage')).toThrow(/DBML parse error/);
  });

  it('enum-блоки игнорируются с предупреждением, но не роняют преобразование', () => {
    const dbml = `
Enum status {
  active
  inactive
}

Table users {
  id int [pk]
  status status
}
`;
    const { chart, warnings } = dbmlToMermaid(dbml);
    expect(chart).toMatch(/^erDiagram/);
    expect(chart).toContain('users');
    expect(warnings.some((w) => /enum/i.test(w))).toBe(true);
  });

  it('помечает unique-поля маркером UK и предупреждает про composite index', () => {
    const dbml = `
Table members {
  id int [pk]
  email varchar [unique]
  org_id int

  indexes {
    (org_id, email)
  }
}
`;
    const { chart, warnings } = dbmlToMermaid(dbml);
    expect(chart).toMatch(/^erDiagram/);
    expect(chart).toContain('UK');
    expect(warnings.some((w) => /index/i.test(w))).toBe(true);
  });
});
});

describe('paneWidths.test', () => {
describe('bounded gate auxiliary panes', () => {
  it('reserves usable code and file widths at every desktop resize limit', () => {
    for (const available of [900, 1000, 1440]) {
      const discussion = discussionPaneWidth(available, 600, true);
      const files = filePaneWidth(available - discussion, 640);
      expect(available - discussion - files).toBeGreaterThanOrEqual(240);
      expect(files).toBeGreaterThanOrEqual(180);
    }
  });
  it('uses the measured narrow container width for a bounded discussion overlay', () => {
    expect(discussionPaneWidth(390, 600, true)).toBe(390);
    expect(discussionPaneWidth(720, 600, true)).toBe(720);
  });
});
});

describe('selectionContext.test', () => {
describe('saved range and snippet matching', () => {
  it('extracts a multiline selection with the same columns and EOL as its source', () => {
    const range = { startLineNumber: 1, startColumn: 2, endLineNumber: 2, endColumn: 3 };
    expect(textInRange('first\nsecond', range)).toBe('irst\nse');
    expect(textInRange('first\r\nsecond', range)).toBe('irst\r\nse');
  });
  it.each([
    { startLineNumber: 0 }, { startColumn: -1 }, { endLineNumber: 2 }, { endColumn: 5 },
    { endColumn: 1 }, { startLineNumber: 2, endLineNumber: 1 },
  ])('rejects invalid or changed bounds rather than clamping onto current content (%j)', (range) => {
    expect(textInRange('old', { ...selectionContext.range, ...range })).toBeNull();
  });
  it('rejects a different snippet at the same working-tree HEAD commit and range', () => {
    const selection = { ...selectionContext, diffSide: 'HEAD' as const };
    const context = { ...selectionContext, originalContent: 'old', modifiedContent: 'new', visibleSides: ['HEAD' as const] };
    expect(matchesSelection(selection, context)).toBe(false);
    expect(matchesSelection(selection, { ...context, modifiedContent: 'old' })).toBe(true);
  });
});
});
