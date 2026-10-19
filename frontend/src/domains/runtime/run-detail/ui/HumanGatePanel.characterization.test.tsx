import { inputPermissionsFixture } from '../../gate/testing/inputPermissionsFixture';
import { reviewFixture } from '../../gate/testing/reviewFixtures';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { render, screen, waitFor, fireEvent, within } from '@testing-library/react';
import { HumanGatePanel } from './HumanGatePanel';
import { apiRequest } from '@shared/api/request';

const authState = { user: { roles: ['TEAM_MEMBER', 'PRODUCT_OWNER'] }, loading: false };

vi.mock('@shared/api/request', async () => {
  const actual = await vi.importActual<typeof import('@shared/api/request')>('@shared/api/request');
  return { ...actual, apiRequest: vi.fn() };
});
vi.mock('@shared/auth/AuthContext', () => ({ useAuth: () => authState }));
vi.mock('@shared/theme/ThemeContext', () => ({ useThemeMode: () => ({ isDark: false }) }));

// Monaco: default → editable textarea (эмулирует onChange артефакта); DiffEditor → div.
vi.mock('@monaco-editor/react', () => ({
  __esModule: true,
  default: ({ value, onChange }: { value?: string; onChange?: (v: string) => void }) => (
    <textarea data-testid="monaco-editor" value={value ?? ''}
      onChange={(e) => onChange && onChange(e.target.value)} />
  ),
  DiffEditor: () => <div data-testid="monaco-diff-editor" />,
}));

// Форма: isHumanForm → null (не форма, редактируем как обычный текст);
// validateHumanForm → null (валидна).
vi.mock('@shared/ui/HumanFormViewer', () => ({
  default: () => <div>Human form viewer</div>,
  isHumanForm: () => null,
  validateHumanForm: () => null,
}));

interface LastSubmit {
  value?: {
    expected_gate_version: number;
    artifacts: Array<{
      artifact_key: string;
      path: string;
      scope: string;
      content_base64: string;
    }>;
    comment: string;
  };
}

// Хелпер: мок API гейта human_input с одним editable-артефактом и changes,
// где один путь editable, а второй — нет (для проверки filterPaths).
function mockInputGate({ artifactContent = 'hello world\n' } = {}, store: LastSubmit): void {
  const run = {
    run_id: 'run-1', status: 'waiting_gate', ai_session_mode: 'shared_run_session',
    current_gate: {
      gate_id: 'gate-1', run_id: 'run-1', node_id: 'collect', gate_kind: 'human_input',
      status: 'awaiting_input', assignee_role: 'TEAM_MEMBER', resource_version: 3,
      payload: {
        user_instructions: 'Fill in the spec.',
        human_input_artifacts: [
          { artifact_key: 'spec', path: 'docs/spec.md', scope: 'run', required: true, content: artifactContent, workspace_path: 'docs/spec.md' },
        ],
      },
    },
  };
  const changes = {
    gate_id: 'gate-1', run_id: 'run-1', gate_kind: 'human_input',
    status_label: 'Awaiting input',
    git_changes: [
      { path: 'docs/spec.md', status: 'modified', added: 1, removed: 0, is_binary: false },
      { path: 'src/other.js', status: 'modified', added: 2, removed: 1, is_binary: false },
    ],
    git_summary: { files_changed: 2, added_lines: 3, removed_lines: 1, status_label: 'Awaiting input' },
    focus_file_path: 'docs/spec.md', review_base_head_sha: 'base', review_head_sha: 'head',
  };
  vi.mocked(apiRequest).mockImplementation(async (path, opts) => {
    if (path === '/runtime/gates/gate-1/review-comments') return [];
    if (path === '/runtime/gates/gate-1/review') return reviewFixture();
      if (path === '/runtime/gates/gate-1/permissions') return inputPermissionsFixture();
      if (path === '/runs/run-1') return run;
    if (path === '/gates/gate-1/changes') return changes;
    if (path.startsWith('/gates/gate-1/diff')) {
      return { original_content: 'hello\n', modified_content: artifactContent, patch: '@@ diff @@' };
    }
    if (path === '/gates/gate-1/submit-input' && opts?.method === 'POST') {
      store.value = JSON.parse(opts.body as string);
      return {};
    }
    throw new Error(`Unexpected API path: ${String(path)}`);
  });
}

function getChangedFilesList(): HTMLElement {
  const list = document.querySelector('.code-changed-files');
  if (!list) {
    throw new Error('Changed files list not found');
  }
  return list as HTMLElement;
}

function getChangedFileButton(path: string): HTMLElement {
  const button = getChangedFilesList().querySelector(`button[title="${path}"]`);
  if (!button) {
    throw new Error(`Changed file button not found: ${path}`);
  }
  return button as HTMLElement;
}

describe('HumanGatePanel — characterization (behavior to preserve)', () => {
  let lastSubmit: LastSubmit;
  beforeEach(() => {
    authState.user = { roles: ['TEAM_MEMBER', 'PRODUCT_OWNER'] };
    vi.mocked(apiRequest).mockReset();
    lastSubmit = {};
  });
  afterEach(() => { vi.clearAllMocks(); document.body.innerHTML = ''; });

  // NB: список файлов теперь рендерит общий CodeChangesWorkbench (ChangedFilesList),
  // который показывает ПОЛНЫЙ git-path, а не basename как старое basename-дерево гейта.
  // Поэтому селекторы — полные пути ('docs/spec.md' вместо 'spec.md'); функциональные
  // проверки (фильтрация, тело submit, base64, no-op) сохранены без изменений.

  it('human_input: по умолчанию вкладка Editable; Changes показывает только non-editable, action-бейдж остаётся только у editable', async () => {
    mockInputGate({}, lastSubmit);
    render(<HumanGatePanel runId="run-1" gateId="gate-1" />);
    // По умолчанию активна вкладка Editable: виден только editable-файл (ждёт действия),
    // не-editable файл скрыт (он доступен на вкладке Changes).
    await waitFor(() => expect(getChangedFileButton('docs/spec.md')).toBeInTheDocument());
    const specRow = getChangedFileButton('docs/spec.md');
    expect(within(specRow).queryByTestId('action-badge')).toBeInTheDocument();
    expect(getChangedFilesList().querySelector('button[title="src/other.js"]')).toBeNull();
    // Переключение на Changes показывает только прочие изменения; editable-файл остаётся
    // отдельным action-target на вкладке Editable и не дублируется в Changes.
    fireEvent.click(screen.getByText(/^Changes/));
    const otherRow = await waitFor(() => getChangedFileButton('src/other.js'));
    expect(within(otherRow).queryByTestId('action-badge')).toBeNull();
    expect(getChangedFilesList().querySelector('button[title="docs/spec.md"]')).toBeNull();
  });

  it('human_input: submit-input шлёт только изменённый артефакт с корректным base64', async () => {
    mockInputGate({}, lastSubmit);
    render(<HumanGatePanel runId="run-1" gateId="gate-1" />);
    // focus_file_path уже авто-открыт workbench'ом на загрузке (docs/spec.md встречается и в
    // списке файлов, и в шапке редактора) — кликаем по кнопке файла в списке однозначно.
    await waitFor(() => expect(document.querySelector('.code-changed-files')).toBeTruthy());
    fireEvent.click(getChangedFileButton('docs/spec.md'));
    fireEvent.click(await screen.findByText('Source'));
    // редактируем содержимое артефакта в замоканном Monaco (editable textarea в source-режиме)
    const editor = await screen.findByTestId('monaco-editor');
    fireEvent.change(editor, { target: { value: 'hello world EDITED\n' } });
    fireEvent.click(screen.getByRole('button', { name: /submit input/i }));
    await waitFor(() => expect(lastSubmit.value).toBeTruthy());
    const body = lastSubmit.value!;
    expect(body.expected_gate_version).toBe(3);
    expect(body.artifacts).toHaveLength(1);
    const art = body.artifacts[0];
    expect(art?.artifact_key).toBe('spec');
    expect(art?.path).toBe('docs/spec.md');
    expect(art?.scope).toBe('run');
    // base64 корректно декодируется обратно в отредактированный текст
    expect(art && atob(art.content_base64)).toBe('hello world EDITED\n');
    // comment фиксированный, задаётся самим компонентом (не пользователем)
    expect(body.comment).toBe('submitted from unified human gate');
  });

  it('human_input: submit без изменений не шлёт запрос (предупреждение)', async () => {
    mockInputGate({}, lastSubmit);
    render(<HumanGatePanel runId="run-1" gateId="gate-1" />);
    await waitFor(() => expect(getChangedFileButton('docs/spec.md')).toBeInTheDocument());
    fireEvent.click(screen.getByRole('button', { name: /submit input/i }));
    // submit-input не вызывался
    await waitFor(() => {
      const called = vi.mocked(apiRequest).mock.calls.some(([p]) => p === '/gates/gate-1/submit-input');
      expect(called).toBe(false);
    });
  });

  it('human_input: focus_file_path авто-выбирается и помечается просмотренным без ручного клика', async () => {
    mockInputGate({}, lastSubmit);
    render(<HumanGatePanel runId="run-1" gateId="gate-1" />);
    // focus_file_path ('docs/spec.md') авто-открывается на загрузке и сразу засчитывается
    // как просмотренный. Список теперь показывает все 2 файла (фильтр убран), поэтому прогресс
    // просмотра — "1/2" (авто-открыт один из двух).
    await waitFor(() => expect(getChangedFileButton('docs/spec.md')).toBeInTheDocument());
    await waitFor(() => {
      expect(screen.getByText('1/2')).toBeInTheDocument();
    });
  });

  it('human_input: run-scope editable artifact не показывает вкладку Run и открывается как editable Source', async () => {
    const artifactPath = '.hgsdlc/nodes/human-answer-questions/attempt-1/questions.md';
    const run = {
      run_id: 'run-1', status: 'waiting_gate', ai_session_mode: 'shared_run_session',
      current_gate: {
        gate_id: 'gate-1', run_id: 'run-1', node_id: 'human-answer-questions', gate_kind: 'human_input',
        status: 'awaiting_input', assignee_role: 'TEAM_MEMBER', resource_version: 3,
        payload: {
          user_instructions: 'Fill in questions.',
          human_input_artifacts: [
            { artifact_key: 'questions', path: 'questions.md', scope: 'run', required: true, content: 'questions\n', workspace_path: artifactPath },
          ],
        },
      },
    };
    const changes = {
      gate_id: 'gate-1', run_id: 'run-1', gate_kind: 'human_input',
      status_label: 'Awaiting input',
      git_changes: [],
      run_scope_changes: [
        { path: 'nodes/ai-clarifying-questions/attempt-1/questions.md', status: 'present', size_bytes: 10 },
      ],
      git_summary: { files_changed: 0, added_lines: 0, removed_lines: 0, status_label: 'Awaiting input' },
      focus_file_path: artifactPath, review_base_head_sha: 'base', review_head_sha: 'head',
    };
    vi.mocked(apiRequest).mockImplementation(async (path) => {
      if (path === '/runtime/gates/gate-1/review-comments') return [];
      if (path === '/runtime/gates/gate-1/review') return reviewFixture();
      if (path === '/runtime/gates/gate-1/permissions') return inputPermissionsFixture();
      if (path === '/runs/run-1') return run;
      if (path === '/gates/gate-1/changes') return changes;
      if (path.startsWith('/gates/gate-1/diff')) {
        return { original_content: '', modified_content: 'questions\n', patch: '' };
      }
      throw new Error(`Unexpected API path: ${String(path)}`);
    });

    render(<HumanGatePanel runId="run-1" gateId="gate-1" />);

    expect(await screen.findByText(artifactPath)).toBeInTheDocument();
    expect(screen.queryByText(/^Run \(/)).toBeNull();
    const editor = await screen.findByTestId('monaco-editor') as HTMLTextAreaElement;
    expect(editor.value).toBe('questions\n');
  });

  // Regression (баг починен в c86a6c2): файл открытый через openDiff (viewData из /gates/:id/diff
  // содержит patch/original_content/modified_content, но НИКОГДА content) — переключение на вкладку
  // Source внутри FileEditorPane не перезагружает файл (activeTab чисто локальный), поэтому Source
  // обязан фолбэчиться на modified_content. До фикса Source рендерил viewData.content (undefined)
  // → DiffViewer(mode="file", content=null) показывал плейсхолдер "Select a file to view" вместо
  // содержимого. Гейт human_approval — самый прямой путь: показывает ВСЕ changes (filterPaths=null)
  // и авто-фокусирует focus_file_path через openDiff (viewMode='diff', Diff-таб активен по умолчанию).
  it('human_approval: вкладка Source после авто-открытия через diff показывает modified_content, а не пусто (regression c86a6c2)', async () => {
    const run = {
      run_id: 'run-1', status: 'waiting_gate', ai_session_mode: 'shared_run_session',
      current_gate: {
        gate_id: 'gate-1', run_id: 'run-1', node_id: 'review', gate_kind: 'human_approval',
        status: 'awaiting_assignee_decision', assignee_role: '', resource_version: 1,
        payload: { user_instructions: 'Review the change.' },
      },
    };
    const changes = {
      gate_id: 'gate-1', run_id: 'run-1', gate_kind: 'human_approval',
      status_label: 'Awaiting decision',
      git_changes: [
        { path: 'src/app.js', status: 'modified', added: 1, removed: 1, is_binary: false },
      ],
      git_summary: { files_changed: 1, added_lines: 1, removed_lines: 1, status_label: 'Awaiting decision' },
      focus_file_path: 'src/app.js', review_base_head_sha: 'base', review_head_sha: 'head',
    };
    vi.mocked(apiRequest).mockImplementation(async (path) => {
      if (path === '/runtime/gates/gate-1/review-comments') return [];
      if (path === '/runtime/gates/gate-1/review') return reviewFixture();
      if (path === '/runtime/gates/gate-1/permissions') return inputPermissionsFixture();
      if (path === '/runs/run-1') return run;
      if (path === '/gates/gate-1/changes') return changes;
      if (path.startsWith('/gates/gate-1/diff')) {
        // Реальный контракт createGateCodeDataSource.loadDiff: НЕТ поля content.
        return { original_content: 'old\n', modified_content: 'CURRENT CONTENT LINE', patch: '@@ diff @@' };
      }
      throw new Error(`Unexpected API path: ${String(path)}`);
    });

    render(<HumanGatePanel runId="run-1" gateId="gate-1" />);

    // focus_file_path авто-открывается через openDiff → viewMode='diff' → вкладка Diff активна
    // по умолчанию (тумблер Diff/Source появляется в шапке редактора рядом с путём файла).
    // Пока Diff активен, Monaco DiffEditor (мок) в DOM, а textarea Source-редактора — ещё нет.
    await screen.findByText('src/app.js');
    expect(await screen.findByTestId('monaco-diff-editor')).toBeInTheDocument();
    expect(screen.queryByTestId('monaco-editor')).toBeNull();
    const sourceTab = await screen.findByRole('radio', { name: /^source$/i });

    // Переключаемся на Source — локальный activeTab, файл НЕ перезапрашивается.
    fireEvent.click(sourceTab);

    // Замоканный Monaco Editor рендерит value в textarea (data-testid="monaco-editor").
    const editor = await screen.findByTestId('monaco-editor') as HTMLTextAreaElement;
    expect(editor.value).toBe('CURRENT CONTENT LINE');
    expect(editor.value).not.toBe('');
  });

  it('IDE takeover auto-focuses a repo-prefixed modified file in Diff', async () => {
    const run = {
      run_id: 'run-1',
      status: 'human_takeover',
      ai_session_mode: 'shared_run_session',
      current_gate: {
        gate_id: 'gate-1',
        run_id: 'run-1',
        node_id: 'review',
        gate_kind: 'human_approval',
        status: 'takeover_in_progress',
        assignee_role: '',
        resource_version: 1,
        payload: { takeover_mode: 'ide', user_instructions: 'Review.' },
      },
    };
    const changes = {
      git_changes: [{
        repo_alias: 'repo',
        path: 'README.md',
        workspace_path: 'repo/README.md',
        status: 'modified',
        added: 1,
        removed: 1,
        is_binary: false,
      }],
      repositories: [{
        alias: 'repo',
        changes: [{
          repo_alias: 'repo',
          path: 'README.md',
          workspace_path: 'repo/README.md',
          status: 'modified',
          added: 1,
          removed: 1,
        }],
        files_changed: 1,
        added_lines: 1,
        removed_lines: 1,
      }],
      git_summary: { files_changed: 1, added_lines: 1, removed_lines: 1 },
      focus_file_path: 'README.md',
      review_base_head_sha: 'base',
      review_head_sha: 'head',
    };
    vi.mocked(apiRequest).mockImplementation(async (path) => {
      if (path === '/runtime/gates/gate-1/review-comments') return [];
      if (path === '/runtime/gates/gate-1/review') return reviewFixture();
      if (path === '/runtime/gates/gate-1/permissions') return inputPermissionsFixture();
      if (path === '/runs/run-1') return run;
      if (path === '/gates/gate-1/changes') return changes;
      if (String(path).startsWith('/gates/gate-1/diff?')) {
        return { patch: '@@', original_content: '# Old', modified_content: '# New' };
      }
      throw new Error(`Unexpected API path: ${String(path)}`);
    });

    render(<HumanGatePanel runId="run-1" gateId="gate-1" />);

    await screen.findByText('README.md');
    await waitFor(() => {
      expect(
        vi.mocked(apiRequest).mock.calls.some(([path]) =>
          String(path).startsWith('/gates/gate-1/diff?'),
        ),
      ).toBe(true);
    });
    await waitFor(
      () => expect(screen.queryByTestId('monaco-diff-editor')).toBeInTheDocument(),
      { timeout: 1000 },
    );
    expect(
      vi.mocked(apiRequest).mock.calls.some(([path]) =>
        String(path).includes('path=repo%2FREADME.md'),
      ),
    ).toBe(true);
  });

  it('human_approval: untracked focus_file_path открывается сразу в Source, а не в Diff', async () => {
    const run = {
      run_id: 'run-1', status: 'waiting_gate', ai_session_mode: 'shared_run_session',
      current_gate: {
        gate_id: 'gate-1', run_id: 'run-1', node_id: 'review', gate_kind: 'human_approval',
        status: 'awaiting_assignee_decision', assignee_role: '', resource_version: 1,
        payload: { user_instructions: 'Review the new file.' },
      },
    };
    const changes = {
      gate_id: 'gate-1', run_id: 'run-1', gate_kind: 'human_approval',
      status_label: 'Awaiting decision',
      git_changes: [
        { path: 'docs/new-spec.md', status: 'untracked', added: 12, removed: 0, is_binary: false },
      ],
      git_summary: { files_changed: 1, added_lines: 12, removed_lines: 0, status_label: 'Awaiting decision' },
      focus_file_path: 'docs/new-spec.md', review_base_head_sha: 'base', review_head_sha: 'head',
    };
    vi.mocked(apiRequest).mockImplementation(async (path) => {
      if (path === '/runtime/gates/gate-1/review-comments') return [];
      if (path === '/runtime/gates/gate-1/review') return reviewFixture();
      if (path === '/runtime/gates/gate-1/permissions') return inputPermissionsFixture();
      if (path === '/runs/run-1') return run;
      if (path === '/gates/gate-1/changes') return changes;
      if (path.startsWith('/gates/gate-1/diff')) {
        return { original_content: '', modified_content: '# New spec\n', patch: '' };
      }
      throw new Error(`Unexpected API path: ${String(path)}`);
    });

    render(<HumanGatePanel runId="run-1" gateId="gate-1" />);

    await screen.findByText('docs/new-spec.md');
    expect(await screen.findByTestId('monaco-editor')).toBeInTheDocument();
    expect(screen.queryByTestId('monaco-diff-editor')).toBeNull();
  });

  // Часть C дизайна run-console gate UX: карточка «Node instruction» дублировала
  // вкладку Node Instruction в NodeDetailPanel — убрана из встроенного гейта.
  it('не рендерит карточку «Node instruction» (дублировала NodeDetailPanel)', async () => {
    mockInputGate({}, lastSubmit);
    render(<HumanGatePanel runId="run-1" gateId="gate-1" />);
    await waitFor(() => expect(getChangedFileButton('docs/spec.md')).toBeInTheDocument());
    expect(screen.queryByText('Node instruction')).toBeNull();
    expect(screen.queryByText('Fill in the spec.')).toBeNull();
  });
});
