import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { render, screen, waitFor, fireEvent } from '@testing-library/react';
import { Modal } from 'antd';
import HumanGatePanel from './HumanGatePanel.jsx';
import { apiRequest } from '../../api/request.js';

// Характеризация пробелов, отмеченных ревью Фазы 4: approve / ask-chat / takeover
// (start + continue + no-new-commits conflict + empty-diff) / rework keep-vs-discard +
// session_policy. Гейт уже рендерит CodeChangesWorkbench (Фаза 4) — см.
// HumanGatePanel.jsx:31-32,841-855 (import CodeChangesWorkbench/createGateCodeDataSource,
// editMode="buffered").

// jsdom не реализует scrollIntoView, а чат-drawer скроллит к последнему сообщению —
// локальная заглушка (не трогаем общий test-setup.js ради одного теста).
if (!window.HTMLElement.prototype.scrollIntoView) {
  window.HTMLElement.prototype.scrollIntoView = () => {};
}

const authState = { user: { roles: ['TEAM_MEMBER', 'PRODUCT_OWNER'] }, loading: false };

vi.mock('../../api/request.js', () => ({ apiRequest: vi.fn() }));
vi.mock('../../auth/AuthContext.jsx', () => ({ useAuth: () => authState }));
vi.mock('../../theme/ThemeContext.jsx', () => ({ useThemeMode: () => ({ isDark: false }) }));
vi.mock('@monaco-editor/react', () => ({
  __esModule: true,
  default: ({ value, onChange }) => (
    <textarea data-testid="editor" value={value ?? ''} onChange={(e) => onChange && onChange(e.target.value)} />
  ),
  DiffEditor: () => <div data-testid="diff-editor" />,
}));
vi.mock('../HumanFormViewer.jsx', () => ({
  default: () => <div>Human form viewer</div>, isHumanForm: () => null, validateHumanForm: () => null,
}));

// Modal.confirm — jsdom не рендерит его императивный портал предсказуемо; спаим метод и
// проверяем переданные пропы (title/okText/onOk), вызывая onOk напрямую, как сделал бы клик
// пользователя по "Continue anyway".

function baseGate(overrides = {}) {
  return {
    gate_id: 'gate-1', run_id: 'run-1', node_id: 'review', gate_kind: 'human_approval',
    status: 'awaiting_decision', assignee_role: 'PRODUCT_OWNER', resource_version: 3,
    payload: { user_instructions: 'Review.', human_input_artifacts: [] },
    ...overrides,
  };
}

function baseRun(overrides = {}) {
  return {
    run_id: 'run-1', status: 'waiting_gate', ai_session_mode: 'shared_run_session',
    ...overrides,
  };
}

function baseChanges(overrides = {}) {
  return {
    gate_id: 'gate-1', run_id: 'run-1', gate_kind: 'human_approval', status_label: 'Ready',
    git_changes: [{ path: 'src/a.js', status: 'modified', added: 1, removed: 0, is_binary: false }],
    git_summary: { files_changed: 1, added_lines: 1, removed_lines: 0, status_label: 'Ready' },
    focus_file_path: 'src/a.js', review_base_head_sha: 'b', review_head_sha: 'h',
    ...overrides,
  };
}

function mockGateApi({ gate = baseGate(), run = baseRun(), changes = baseChanges(), extra = {} } = {}) {
  const state = { calls: [] };
  apiRequest.mockImplementation(async (path, opts) => {
    state.calls.push([path, opts]);
    if (path === '/runs/run-1') return { ...run, current_gate: gate };
    if (path === '/gates/gate-1/changes') return changes;
    if (path.startsWith('/gates/gate-1/diff')) return { original_content: 'x', modified_content: 'y', patch: 'p' };
    if (path === '/gates/gate-1/chat' && !opts) return [];
    if (path === '/gates/gate-1/approve' && opts?.method === 'POST') { state.approve = JSON.parse(opts.body); return {}; }
    if (path === '/gates/gate-1/request-rework' && opts?.method === 'POST') { state.rework = JSON.parse(opts.body); return {}; }
    if (path === '/gates/gate-1/ask' && opts?.method === 'POST') { state.ask = JSON.parse(opts.body); return { answer: 'Because tests require it.' }; }
    if (path === '/gates/gate-1/takeover/start' && opts?.method === 'POST') { state.takeoverStart = JSON.parse(opts.body); return {}; }
    if (path === '/gates/gate-1/takeover/continue' && opts?.method === 'POST') {
      state.takeoverContinueCalls = state.takeoverContinueCalls || [];
      const body = JSON.parse(opts.body);
      state.takeoverContinueCalls.push(body);
      if (extra.continueBehavior) {
        return extra.continueBehavior(body, state);
      }
      return {};
    }
    throw new Error(`Unexpected API path: ${path}`);
  });
  return state;
}

describe('HumanGatePanel — approve (characterization)', () => {
  beforeEach(() => { authState.user = { roles: ['TEAM_MEMBER', 'PRODUCT_OWNER'] }; apiRequest.mockReset(); });
  afterEach(() => { vi.clearAllMocks(); });

  it('Approve -> drawer -> Approve отправляет expected_gate_version, comment и reviewed_artifact_version_ids', async () => {
    const state = mockGateApi();
    const onResolved = vi.fn();
    render(<HumanGatePanel runId="run-1" gateId="gate-1" onResolved={onResolved} />);
    await screen.findByText('src/a.js');

    // Открыть Approve drawer (rail-кнопка "Approve").
    fireEvent.click(screen.getByRole('button', { name: 'Approve' }));

    // Ввести комментарий.
    const textarea = await screen.findByRole('textbox');
    fireEvent.change(textarea, { target: { value: 'Looks good' } });

    // Подтвердить в футере drawer'а — тоже кнопка "Approve" (вторая по счёту в DOM).
    const approveButtons = screen.getAllByRole('button', { name: 'Approve' });
    fireEvent.click(approveButtons[approveButtons.length - 1]);

    await waitFor(() => expect(state.approve).toBeTruthy());
    expect(state.approve).toEqual({
      expected_gate_version: 3,
      comment: 'Looks good',
      reviewed_artifact_version_ids: [],
    });
    await waitFor(() => expect(onResolved).toHaveBeenCalled());
  });
});

describe('HumanGatePanel — ask agent / chat (characterization)', () => {
  beforeEach(() => { authState.user = { roles: ['TEAM_MEMBER', 'PRODUCT_OWNER'] }; apiRequest.mockReset(); });
  afterEach(() => { vi.clearAllMocks(); });

  it('Ask Agent -> вопрос -> Send шлёт POST /gates/gate-1/ask и добавляет ответ агента в историю', async () => {
    const state = mockGateApi();
    render(<HumanGatePanel runId="run-1" gateId="gate-1" />);
    await screen.findByText('src/a.js');

    fireEvent.click(screen.getByRole('button', { name: /Ask Agent/i }));
    const input = await screen.findByPlaceholderText(/Ask about the changes/i);
    fireEvent.change(input, { target: { value: 'why did this change?' } });
    fireEvent.click(screen.getByRole('button', { name: /send/i }));

    await waitFor(() => expect(state.ask).toEqual({ question: 'why did this change?' }));
    expect(await screen.findByText('Because tests require it.')).toBeInTheDocument();
    // Вопрос пользователя тоже остаётся в истории.
    expect(screen.getByText('why did this change?')).toBeInTheDocument();
  });
});

describe('HumanGatePanel — takeover (characterization)', () => {
  let confirmSpy;
  beforeEach(() => {
    authState.user = { roles: ['TEAM_MEMBER', 'PRODUCT_OWNER'] };
    apiRequest.mockReset();
    confirmSpy = vi.spyOn(Modal, 'confirm').mockImplementation(() => {});
  });
  afterEach(() => { confirmSpy.mockRestore(); vi.clearAllMocks(); });

  it('canStartTakeover (awaiting_decision + waiting_gate): Human Takeover -> Start takeover шлёт POST /takeover/start', async () => {
    const state = mockGateApi({
      gate: baseGate({ status: 'awaiting_decision' }),
      run: baseRun({ status: 'waiting_gate' }),
    });
    render(<HumanGatePanel runId="run-1" gateId="gate-1" />);
    await screen.findByText('src/a.js');

    expect(screen.getByRole('button', { name: 'Human Takeover' })).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: /^End Takeover$/i })).not.toBeInTheDocument();

    fireEvent.click(screen.getByRole('button', { name: 'Human Takeover' }));
    expect(await screen.findByText('Browser Editor')).toBeInTheDocument();
    expect(screen.getByText('External IDE')).toBeInTheDocument();
    fireEvent.click(screen.getByText('Browser Editor'));
    fireEvent.click(await screen.findByRole('button', { name: 'Start takeover' }));

    await waitFor(() => expect(state.takeoverStart).toBeTruthy());
    expect(state.takeoverStart).toEqual({ expected_gate_version: 3, comment: null, takeover_mode: 'local' });
  });

  it('isTakeoverInProgress (gate.status takeover_in_progress): End Takeover -> continue шлёт POST /takeover/continue', async () => {
    const state = mockGateApi({
      gate: baseGate({ status: 'takeover_in_progress' }),
      run: baseRun({ status: 'human_takeover' }),
    });
    render(<HumanGatePanel runId="run-1" gateId="gate-1" />);
    await screen.findByText('src/a.js');

    expect(screen.queryByRole('button', { name: 'Human Takeover' })).not.toBeInTheDocument();
    expect(screen.getByRole('button', { name: /^End Takeover$/i })).toBeInTheDocument();
    // Pull Diff доступен во время takeover.
    expect(screen.getByRole('button', { name: /Pull Diff/i })).toBeInTheDocument();

    fireEvent.click(screen.getByRole('button', { name: /^End Takeover$/i }));
    const drawerEndTakeoverButtons = await waitFor(() => {
      const buttons = screen.getAllByRole('button', { name: /^End Takeover$/i });
      expect(buttons.length).toBeGreaterThan(1);
      return buttons;
    });
    fireEvent.click(drawerEndTakeoverButtons[drawerEndTakeoverButtons.length - 1]);

    await waitFor(() => expect(state.takeoverContinueCalls).toHaveLength(1));
    expect(state.takeoverContinueCalls[0]).toEqual({
      expected_gate_version: 3,
      comment: null,
      expected_remote_head_sha: null,
      allow_unchanged_takeover: false,
    });
  });

  it('takeover continue конфликт "no new commits" -> Modal.confirm -> повтор с allow_unchanged_takeover: true', async () => {
    const state = mockGateApi({
      gate: baseGate({ status: 'takeover_in_progress' }),
      run: baseRun({ status: 'human_takeover' }),
      extra: {
        continueBehavior: (body) => {
          if (!body.allow_unchanged_takeover) {
            throw new Error('conflict: Takeover branch has no new commits to continue');
          }
          return {};
        },
      },
    });
    render(<HumanGatePanel runId="run-1" gateId="gate-1" />);
    await screen.findByText('src/a.js');

    fireEvent.click(screen.getByRole('button', { name: /^End Takeover$/i }));
    const drawerEndTakeoverButtons = await waitFor(() => {
      const buttons = screen.getAllByRole('button', { name: /^End Takeover$/i });
      expect(buttons.length).toBeGreaterThan(1);
      return buttons;
    });
    fireEvent.click(drawerEndTakeoverButtons[drawerEndTakeoverButtons.length - 1]);

    // Первый вызов бросает конфликт -> компонент должен вызвать Modal.confirm вместо message.error.
    await waitFor(() => expect(state.takeoverContinueCalls).toHaveLength(1));
    expect(state.takeoverContinueCalls[0].allow_unchanged_takeover).toBe(false);
    await waitFor(() => expect(confirmSpy).toHaveBeenCalledTimes(1));
    const confirmArgs = confirmSpy.mock.calls[0][0];
    expect(confirmArgs.title).toBe('No new remote commits found');
    expect(confirmArgs.okText).toBe('Continue anyway');

    // Симулируем клик по "Continue anyway", вызывая переданный onOk (как это сделал бы antd).
    await confirmArgs.onOk();

    await waitFor(() => expect(state.takeoverContinueCalls).toHaveLength(2));
    expect(state.takeoverContinueCalls[1]).toMatchObject({ allow_unchanged_takeover: true });
  });

  it('empty-diff во время takeover показывает Empty-состояние вместо workbench', async () => {
    mockGateApi({
      gate: baseGate({ status: 'takeover_in_progress' }),
      run: baseRun({ status: 'human_takeover' }),
      changes: baseChanges({
        git_changes: [],
        git_summary: { files_changed: 0, added_lines: 0, removed_lines: 0, status_label: 'Ready' },
      }),
    });
    render(<HumanGatePanel runId="run-1" gateId="gate-1" />);

    expect(await screen.findByText('Diff is empty for now')).toBeInTheDocument();
    expect(screen.queryByTestId('diff-editor')).not.toBeInTheDocument();
  });

  it('takeover с run-scope changes без git changes показывает Run-файл вместо empty-state', async () => {
    mockGateApi({
      gate: baseGate({
        status: 'takeover_in_progress',
        payload: { user_instructions: 'Review.', takeover_mode: 'local', human_input_artifacts: [] },
      }),
      run: baseRun({
        status: 'human_takeover',
        current_node_id: 'review',
        flow_snapshot: {
          nodes: [
            {
              id: 'review',
              produced_artifacts: [{ scope: 'run', path: 'report.md', required: true }],
            },
          ],
        },
      }),
      changes: baseChanges({
        git_changes: [],
        run_scope_changes: [
          { path: 'nodes/review/attempt-1/report.md', status: 'present', size_bytes: 6 },
        ],
        git_summary: { files_changed: 1, added_lines: 0, removed_lines: 0, status_label: 'Review local takeover changes' },
        focus_file_path: '',
      }),
    });

    render(<HumanGatePanel runId="run-1" gateId="gate-1" />);

    expect(await screen.findByText('.hgsdlc/nodes/review/attempt-1/report.md')).toBeInTheDocument();
    expect(screen.queryByText('Diff is empty for now')).not.toBeInTheDocument();
  });
});

describe('HumanGatePanel — rework keep-vs-discard / session_policy (characterization)', () => {
  beforeEach(() => { authState.user = { roles: ['TEAM_MEMBER', 'PRODUCT_OWNER'] }; apiRequest.mockReset(); });
  afterEach(() => { vi.clearAllMocks(); });

  it('Discard: переключение Switch на "Discard" шлёт keep_changes: false и session_policy: new_session', async () => {
    const state = mockGateApi({
      gate: baseGate({
        payload: {
          user_instructions: 'Review.',
          human_input_artifacts: [],
          rework_discard_available: true,
        },
      }),
    });
    render(<HumanGatePanel runId="run-1" gateId="gate-1" />);
    await screen.findByText('src/a.js');

    fireEvent.click(screen.getByRole('button', { name: /^rework$/i }));
    // Свитч по умолчанию — keep changes (checked).
    const switchEl = await screen.findByRole('switch');
    expect(switchEl).toBeChecked();
    fireEvent.click(switchEl);
    expect(switchEl).not.toBeChecked();

    const textareas = screen.getAllByRole('textbox');
    fireEvent.change(textareas[0], { target: { value: 'discard and redo' } });
    fireEvent.click(screen.getByRole('button', { name: /request rework/i }));

    await waitFor(() => expect(state.rework).toBeTruthy());
    expect(state.rework.keep_changes).toBe(false);
    // discard всегда шлёт session_policy new_session (сброс сессии), независимо от run mode.
    expect(state.rework.session_policy).toBe('new_session');
  });

  it('isolated_attempt_sessions + keep changes: показывает селектор session policy, по умолчанию new_session', async () => {
    const state = mockGateApi({
      run: baseRun({ ai_session_mode: 'isolated_attempt_sessions' }),
    });
    render(<HumanGatePanel runId="run-1" gateId="gate-1" />);
    await screen.findByText('src/a.js');

    fireEvent.click(screen.getByRole('button', { name: /^rework$/i }));
    // Селектор session policy виден (keep changes по умолчанию true + isolated mode).
    const combo = await screen.findByRole('combobox');
    expect(combo).toBeInTheDocument();

    const textareas = screen.getAllByRole('textbox');
    fireEvent.change(textareas[0], { target: { value: 'please tweak' } });
    fireEvent.click(screen.getByRole('button', { name: /request rework/i }));

    await waitFor(() => expect(state.rework).toBeTruthy());
    expect(state.rework.keep_changes).toBe(true);
    expect(state.rework.session_policy).toBe('new_session');
  });

  it('shared_run_session + keep changes: session policy фиксирована (селектор скрыт), resume_previous_session', async () => {
    const state = mockGateApi({
      run: baseRun({ ai_session_mode: 'shared_run_session' }),
    });
    render(<HumanGatePanel runId="run-1" gateId="gate-1" />);
    await screen.findByText('src/a.js');

    fireEvent.click(screen.getByRole('button', { name: /^rework$/i }));
    // Селектор не рендерится для shared_run_session — фиксированная политика.
    expect(screen.queryByRole('combobox')).not.toBeInTheDocument();
    expect(screen.getByText('Session mode is fixed at run level.')).toBeInTheDocument();

    const textareas = screen.getAllByRole('textbox');
    fireEvent.change(textareas[0], { target: { value: 'please tweak again' } });
    fireEvent.click(screen.getByRole('button', { name: /request rework/i }));

    await waitFor(() => expect(state.rework).toBeTruthy());
    expect(state.rework.keep_changes).toBe(true);
    expect(state.rework.session_policy).toBe('resume_previous_session');
  });
});
