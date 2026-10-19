import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { render, screen, waitFor, fireEvent } from '@testing-library/react';
import { Modal } from 'antd';
import { HumanGatePanel } from './HumanGatePanel';
import { apiRequest } from '@shared/api/request';
import { i18n, message } from '@shared/index';
import { activeReviewFixture, reviewFixture } from '../../gate/testing/reviewFixtures';
import type { GateReview } from '../../gate/model/reviewTypes';
import { MemoryRouter } from 'react-router-dom';
import { RequirePermission } from '@shared/rbac/guards';

// Характеризация пробелов, отмеченных ревью Фазы 4: approve / ask-chat / takeover
// (start + continue + no-new-commits conflict + empty-diff) / rework keep-vs-discard +
// session_policy. Гейт уже рендерит CodeChangesWorkbench (Фаза 4) — см. GatePanel.tsx.

// jsdom не реализует scrollIntoView, а чат-drawer скроллит к последнему сообщению —
// локальная заглушка (не трогаем общий test-setup ради одного теста).
if (!window.HTMLElement.prototype.scrollIntoView) {
  window.HTMLElement.prototype.scrollIntoView = (): void => {};
}

const authState = { token: 'session', user: { roles: ['TEAM_MEMBER', 'PRODUCT_OWNER'] } as { roles: string[]; permissions?: Record<string, boolean> }, loading: false };

vi.mock('@shared/api/request', async () => {
  const actual = await vi.importActual<typeof import('@shared/api/request')>('@shared/api/request');
  return { ...actual, apiRequest: vi.fn() };
});
vi.mock('@shared/auth/AuthContext', () => ({ useAuth: () => authState }));
vi.mock('@shared/theme/ThemeContext', () => ({ useThemeMode: () => ({ isDark: false }) }));
vi.mock('@monaco-editor/react', () => ({
  __esModule: true,
  default: ({ value, onChange }: { value?: string; onChange?: (v: string) => void }) => (
    <textarea data-testid="editor" value={value ?? ''}
      onChange={(e) => onChange && onChange(e.target.value)} />
  ),
  DiffEditor: () => <div data-testid="diff-editor" />,
}));
vi.mock('@shared/ui/HumanFormViewer', () => ({
  default: () => <div>Human form viewer</div>,
  isHumanForm: () => null,
  validateHumanForm: () => null,
}));

// Modal.confirm — jsdom не рендерит его императивный портал предсказуемо; spy'им метод и
// проверяем переданные пропы (title/okText/onOk), вызывая onOk напрямую, как сделал бы клик
// пользователя по "Continue anyway".

type GateOverrides = Record<string, unknown>;
type RunOverrides = Record<string, unknown>;
type ChangesOverrides = Record<string, unknown>;

function baseGate(overrides: GateOverrides = {}): Record<string, unknown> {
  return {
    gate_id: 'gate-1', run_id: 'run-1', node_id: 'review', gate_kind: 'human_approval',
    status: 'awaiting_assignee_decision', assignee_role: 'PRODUCT_OWNER', resource_version: 3,
    payload: { user_instructions: 'Review.', human_input_artifacts: [] },
    ...overrides,
  };
}

function baseRun(overrides: RunOverrides = {}): Record<string, unknown> {
  return {
    run_id: 'run-1', status: 'waiting_gate', ai_session_mode: 'shared_run_session',
    ...overrides,
  };
}

function baseChanges(overrides: ChangesOverrides = {}): Record<string, unknown> {
  return {
    gate_id: 'gate-1', run_id: 'run-1', gate_kind: 'human_approval', status_label: 'Ready',
    git_changes: [{ path: 'src/a.js', status: 'modified', added: 1, removed: 0, is_binary: false }],
    git_summary: { files_changed: 1, added_lines: 1, removed_lines: 0, status_label: 'Ready' },
    focus_file_path: 'src/a.js', review_base_head_sha: 'b', review_head_sha: 'h',
    ...overrides,
  };
}

interface MockState {
  calls: Array<[string, unknown]>;
  approve?: { expected_gate_version: number; comment: string; reviewed_artifact_version_ids: string[] };
  rework?: { keep_changes: boolean; session_policy: string; instruction: string; comment: string };
  takeoverStart?: { expected_gate_version: number; comment: string | null; takeover_mode: string };
  takeoverContinueCalls?: Array<{ expected_gate_version: number; comment: string | null; expected_remote_head_sha: string | null; allow_unchanged_takeover: boolean; completion_mode: 'approve_and_continue' | 'return_to_gate' }>;
}

interface MockOptions {
  review?: GateReview;
  gate?: ReturnType<typeof baseGate>;
  run?: ReturnType<typeof baseRun>;
  changes?: ReturnType<typeof baseChanges>;
  extra?: {
    startBehavior?: (body: NonNullable<MockState['takeoverStart']>, state: MockState) => unknown;
    continueBehavior?: (body: MockState['takeoverContinueCalls'] extends Array<infer T> ? T : never, state: MockState) => unknown;
  };
}

function mockGateApi(options: MockOptions = {}): MockState {
  const gate = options.gate ?? baseGate();
  const run = options.run ?? baseRun();
  const changes = options.changes ?? baseChanges();
  const extra = options.extra ?? {};
  let review = options.review ?? reviewFixture({ phase: String(gate.status).toUpperCase() as GateReview['phase'] });
  const state: MockState = { calls: [] };
  vi.mocked(apiRequest).mockImplementation(async (path, opts) => {
    state.calls.push([String(path), opts]);
    if (path === '/runs/run-1') return { ...run, current_gate: gate };
    if (path === '/runtime/gates/gate-1/review-comments') return [];
    if (path === '/runtime/gates/gate-1/review') return review;
    if (path === '/runtime/gates/gate-1/start-review') {
      const body = JSON.parse(String(opts?.body));
      review = activeReviewFixture({ initial_verdict: body.initial_verdict, initial_decision_payload: body.rework ?? { comment: body.comment }, permissions: { ...review.permissions, can_approve: false, can_rework: false, can_start_review: false, can_takeover: false, can_review_decide: false } });
      return review;
    }
    if (path === '/gates/gate-1/changes') return changes;
    if (path.startsWith('/gates/gate-1/diff')) return { original_content: 'x', modified_content: 'y', patch: 'p' };
    if (path === '/gates/gate-1/approve' && opts?.method === 'POST') {
      state.approve = JSON.parse(opts.body as string);
      review = { ...review, phase: 'APPROVED' };
      return { status: 'approved' };
    }
    if (path === '/gates/gate-1/request-rework' && opts?.method === 'POST') {
      state.rework = JSON.parse(opts.body as string);
      review = { ...review, phase: 'REWORK_REQUESTED' };
      return { status: 'rework_requested' };
    }
    if (path === '/gates/gate-1/takeover/start' && opts?.method === 'POST') {
      const body = JSON.parse(opts.body as string) as NonNullable<MockState['takeoverStart']>;
      state.takeoverStart = body;
      if (extra.startBehavior) {
        return extra.startBehavior(body, state);
      }
      return {};
    }
    if (path === '/gates/gate-1/takeover/continue' && opts?.method === 'POST') {
      state.takeoverContinueCalls = state.takeoverContinueCalls || [];
      const body = JSON.parse(opts.body as string);
      state.takeoverContinueCalls.push(body);
      if (extra.continueBehavior) {
        const result = await extra.continueBehavior(body as never, state);
        if ((result as { status?: string })?.status) return result;
      }
      const approved = body.completion_mode === 'approve_and_continue';
      review = { ...review, phase: approved ? 'APPROVED' : 'AWAITING_ASSIGNEE_DECISION' };
      return { status: approved ? 'approved' : 'awaiting_assignee_decision' };
    }
    throw new Error(`Unexpected API path: ${String(path)}`);
  });
  return state;
}

async function openGateMenuItem(label: string | RegExp) {
  fireEvent.click(await screen.findByRole('button', { name: i18n.t('gate.review.actions') }));
  const menuLabel = label === 'Rework' || String(label) === '/^rework$/i' ? 'Send for rework' : label;
  fireEvent.click(await screen.findByText(menuLabel));
}

describe('HumanGatePanel — approve (characterization)', () => {
  beforeEach(async () => {
    await i18n.changeLanguage('en');
    authState.user = { roles: ['TEAM_MEMBER', 'PRODUCT_OWNER'] };
    vi.mocked(apiRequest).mockReset();
  });
  afterEach(() => { vi.clearAllMocks(); });

  it('Approve -> drawer -> Approve отправляет expected_gate_version, comment и reviewed_artifact_version_ids', async () => {
    const state = mockGateApi();
    const onResolved = vi.fn();
    render(<HumanGatePanel runId="run-1" gateId="gate-1" onResolved={onResolved} />);
    await screen.findByText('src/a.js');

    // Открыть Approve drawer (rail-кнопка "Approve").
    await openGateMenuItem('Approve');

    // Ввести комментарий.
    const textarea = await screen.findByTestId('gate-approve-comment');
    fireEvent.change(textarea, { target: { value: 'Looks good' } });

    fireEvent.click(screen.getByTestId('gate-approve-confirm'));

    await waitFor(() => expect(state.approve).toBeTruthy());
    expect(state.approve).toEqual({
      expected_gate_version: 3,
      comment: 'Looks good',
      reviewed_artifact_version_ids: [],
    });
    await waitFor(() => expect(onResolved).toHaveBeenCalled());
    expect(state.calls.some(([path, opts]) => path.endsWith('/review-comments') && (opts as { method?: string })?.method === 'POST')).toBe(false);
  });
});

describe('HumanGatePanel — takeover (characterization)', () => {
  let confirmSpy: ReturnType<typeof vi.spyOn>;
  let errorFromSpy: ReturnType<typeof vi.spyOn>;
  beforeEach(async () => {
    await i18n.changeLanguage('en');
    authState.user = { roles: ['TEAM_MEMBER', 'PRODUCT_OWNER'] };
    vi.mocked(apiRequest).mockReset();
    // antd Modal.confirm типизирован своей ModalFunc; приводим к общей MockInstance.
    confirmSpy = vi.spyOn(Modal, 'confirm') as unknown as ReturnType<typeof vi.spyOn>;
    confirmSpy.mockImplementation(() => null as never);
    errorFromSpy = vi.spyOn(message, 'errorFrom').mockImplementation(() => {});
  });
  afterEach(() => {
    confirmSpy.mockRestore();
    errorFromSpy.mockRestore();
    vi.clearAllMocks();
  });

  it('canStartTakeover (awaiting_decision + waiting_gate): Human Takeover -> Start takeover шлёт POST /takeover/start', async () => {
    const state = mockGateApi({
      gate: baseGate({ status: 'awaiting_assignee_decision' }),
      run: baseRun({ status: 'waiting_gate' }),
    });
    const onTakeoverStarted = vi.fn();
    render(
      <HumanGatePanel
        runId="run-1"
        gateId="gate-1"
        onTakeoverStarted={onTakeoverStarted}
      />,
    );
    await screen.findByText('src/a.js');

    expect(screen.getByRole('button', { name: 'Actions' })).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: /^End Takeover$/i })).not.toBeInTheDocument();

    await openGateMenuItem('Human Takeover');
    expect(await screen.findByText('Browser Editor')).toBeInTheDocument();
    expect(screen.getByText('External IDE')).toBeInTheDocument();
    fireEvent.click(screen.getByText('Browser Editor'));
    fireEvent.click(await screen.findByRole('button', { name: 'Start takeover' }));

    await waitFor(() => expect(state.takeoverStart).toBeTruthy());
    expect(state.takeoverStart).toEqual({ expected_gate_version: 3, comment: null, takeover_mode: 'local' });
    await waitFor(() => expect(onTakeoverStarted).toHaveBeenCalledWith({ mode: 'local' }));
  });

  it('ошибка запуска Browser Editor не публикует событие takeover started', async () => {
    const state = mockGateApi({
      gate: baseGate({ status: 'awaiting_assignee_decision' }),
      run: baseRun({ status: 'waiting_gate' }),
      extra: {
        startBehavior: () => {
          throw new Error('takeover start failed');
        },
      },
    });
    const onTakeoverStarted = vi.fn();
    render(
      <HumanGatePanel
        runId="run-1"
        gateId="gate-1"
        onTakeoverStarted={onTakeoverStarted}
      />,
    );
    await screen.findByText('src/a.js');

    await openGateMenuItem('Human Takeover');
    fireEvent.click(await screen.findByText('Browser Editor'));
    fireEvent.click(await screen.findByRole('button', { name: 'Start takeover' }));

    await waitFor(() => expect(state.takeoverStart).toBeTruthy());
    expect(onTakeoverStarted).not.toHaveBeenCalled();
  });

  it('isTakeoverInProgress (gate.status takeover_in_progress): End Takeover -> continue шлёт POST /takeover/continue', async () => {
    const state = mockGateApi({
      gate: baseGate({
        status: 'takeover_in_progress',
        payload: { user_instructions: 'Review.', takeover_mode: 'ide', human_input_artifacts: [] },
      }),
      run: baseRun({ status: 'human_takeover' }),
    });
    const onResolved = vi.fn();
    render(<HumanGatePanel runId="run-1" gateId="gate-1" onResolved={onResolved} />);
    await screen.findByText('src/a.js');

    expect(screen.queryByRole('button', { name: 'Human Takeover' })).not.toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Actions' })).toBeInTheDocument();
    // Pull Diff доступен во время takeover.
    expect(screen.getByRole('button', { name: /Pull Diff/i })).toBeInTheDocument();

    await openGateMenuItem(/^End Takeover$/i);
    fireEvent.click(await screen.findByText('End and approve'));
    expect(await screen.findByText('End takeover and approve')).toBeInTheDocument();
    expect(screen.getByText('Flow will continue')).toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: 'End and approve' }));

    await waitFor(() => expect(state.takeoverContinueCalls).toHaveLength(1));
    expect(state.takeoverContinueCalls?.[0]).toEqual({
      expected_gate_version: 3,
      comment: null,
      expected_remote_head_sha: null,
      allow_unchanged_takeover: false,
      completion_mode: 'approve_and_continue',
    });
    // Legacy-направление форка: обычный конец уходит через onResolved.
    await waitFor(() => expect(onResolved).toHaveBeenCalled());
  });

  it('Browser Editor takeover скрывает Pull Diff', async () => {
    mockGateApi({
      gate: baseGate({
        status: 'takeover_in_progress',
        payload: { user_instructions: 'Review.', takeover_mode: 'local', human_input_artifacts: [] },
      }),
      run: baseRun({ status: 'human_takeover' }),
    });
    render(<HumanGatePanel runId="run-1" gateId="gate-1" />);
    await screen.findByText('src/a.js');

    expect(screen.queryByRole('button', { name: /Pull Diff/i })).not.toBeInTheDocument();
  });

  it('takeover continue конфликт "no new commits" -> Modal.confirm -> повтор с allow_unchanged_takeover: true', async () => {
    const state = mockGateApi({
      gate: baseGate({ status: 'takeover_in_progress' }),
      run: baseRun({ status: 'human_takeover' }),
      extra: {
        continueBehavior: (body: { allow_unchanged_takeover: boolean }) => {
          if (!body.allow_unchanged_takeover) {
            throw new Error('conflict: Takeover branch has no new commits to continue');
          }
          return {};
        },
      },
    });
    render(<HumanGatePanel runId="run-1" gateId="gate-1" />);
    await screen.findByText('src/a.js');

    await openGateMenuItem(/^End Takeover$/i);
    fireEvent.click(await screen.findByText('End and approve'));
    fireEvent.click(await screen.findByRole('button', { name: 'End and approve' }));

    // Первый вызов бросает конфликт -> компонент должен вызвать Modal.confirm вместо message.error.
    await waitFor(() => expect(state.takeoverContinueCalls).toHaveLength(1));
    expect(state.takeoverContinueCalls?.[0]?.allow_unchanged_takeover).toBe(false);
    await waitFor(() => expect(confirmSpy).toHaveBeenCalledTimes(1));
    const confirmArgs = confirmSpy.mock.calls[0]?.[0] as {
      title: string;
      content: string;
      okText: string;
      onOk: () => Promise<void>;
    };
    expect(confirmArgs.title).toBe('No new remote commits found');
    expect(confirmArgs.content).toBe(
      'The takeover branch has no new remote commits since takeover started. Continue and approve anyway?',
    );
    expect(confirmArgs.okText).toBe('Continue and approve anyway');
    expect(errorFromSpy).not.toHaveBeenCalled();

    // Симулируем клик по явному подтверждению, вызывая переданный onOk (как это сделал бы antd).
    await confirmArgs.onOk();

    await waitFor(() => expect(state.takeoverContinueCalls).toHaveLength(2));
    expect(state.takeoverContinueCalls?.[1]).toMatchObject({
      allow_unchanged_takeover: true,
      completion_mode: 'approve_and_continue',
    });
  });

  it('End without approval (dropdown) шлёт return_to_gate и сохраняет mode в retry', async () => {
    const state = mockGateApi({
      gate: baseGate({ status: 'takeover_in_progress' }),
      run: baseRun({ status: 'human_takeover' }),
      extra: {
        continueBehavior: (body: { allow_unchanged_takeover: boolean }) => {
          if (!body.allow_unchanged_takeover) {
            throw new Error('conflict: Takeover branch has no new commits to continue');
          }
          return {};
        },
      },
    });
    const onResolved = vi.fn();
    render(<HumanGatePanel runId="run-1" gateId="gate-1" onResolved={onResolved} />);
    await screen.findByText('src/a.js');

    // Пункт "End without approval" в выпадашке End Takeover открывает ту же панель.
    await openGateMenuItem(i18n.t('gate.endTakeover'));
    fireEvent.click(await screen.findByText('End without approval'));
    expect(await screen.findByText('End takeover without approval')).toBeInTheDocument();
    expect(screen.getByText('Gate will remain open')).toBeInTheDocument();
    fireEvent.change(screen.getByLabelText('Expected remote HEAD SHA'), {
      target: { value: 'cccccccccccccccccccccccccccccccccccccccc' },
    });
    fireEvent.change(screen.getByLabelText('Comment'), {
      target: { value: 'Preserve these return options' },
    });
    fireEvent.click(screen.getByRole('button', { name: 'Return to review' }));

    await waitFor(() => expect(state.takeoverContinueCalls).toHaveLength(1));
    expect(state.takeoverContinueCalls?.[0]).toEqual({
      expected_gate_version: 3,
      comment: 'Preserve these return options',
      expected_remote_head_sha: 'cccccccccccccccccccccccccccccccccccccccc',
      allow_unchanged_takeover: false,
      completion_mode: 'return_to_gate',
    });

    // Конфликт "no new commits" -> явное подтверждение возврата повторяет тот же completion mode.
    await waitFor(() => expect(confirmSpy).toHaveBeenCalledTimes(1));
    const confirmArgs = confirmSpy.mock.calls[0]?.[0] as {
      content: string;
      okText: string;
      onOk: () => Promise<void>;
    };
    expect(confirmArgs.content).toBe(
      'The takeover branch has no new remote commits since takeover started. End takeover and return to review anyway?',
    );
    expect(confirmArgs.okText).toBe('End takeover anyway');
    expect(errorFromSpy).not.toHaveBeenCalled();
    const runLoadsBefore = state.calls.filter(([path]) => path === '/runs/run-1').length;
    await confirmArgs.onOk();

    await waitFor(() => expect(state.takeoverContinueCalls).toHaveLength(2));
    expect(state.takeoverContinueCalls?.[1]).toEqual({
      expected_gate_version: 3,
      comment: 'Preserve these return options',
      expected_remote_head_sha: 'cccccccccccccccccccccccccccccccccccccccc',
      allow_unchanged_takeover: true,
      completion_mode: 'return_to_gate',
    });

    // Гейт остаётся открытым: обновляем панель (GET run), НЕ уходим через onResolved.
    await waitFor(() =>
      expect(state.calls.filter(([path]) => path === '/runs/run-1').length).toBeGreaterThan(runLoadsBefore),
    );
    expect(onResolved).not.toHaveBeenCalled();
  });

  it('failed return-to-review completion displays the explicit end-takeover error', async () => {
    const failure = new Error('takeover completion failed');
    const state = mockGateApi({
      gate: baseGate({ status: 'takeover_in_progress' }),
      run: baseRun({ status: 'human_takeover' }),
      extra: {
        continueBehavior: () => {
          throw failure;
        },
      },
    });
    render(<HumanGatePanel runId="run-1" gateId="gate-1" />);
    await screen.findByText('src/a.js');
    const runLoadsBefore = state.calls.filter(([path]) => path === '/runs/run-1').length;

    await openGateMenuItem(i18n.t('gate.endTakeover'));
    fireEvent.click(await screen.findByText('End without approval'));
    fireEvent.click(await screen.findByRole('button', { name: 'Return to review' }));

    await waitFor(() => expect(state.takeoverContinueCalls).toHaveLength(1));
    await waitFor(() => expect(errorFromSpy).toHaveBeenCalledWith(failure, 'Failed to end takeover'));
    await waitFor(() =>
      expect(state.calls.filter(([path]) => path === '/runs/run-1').length).toBeGreaterThan(runLoadsBefore),
    );
  });

  it('failed approve-and-continue completion uses the shared end-takeover error and refreshes', async () => {
    const failure = new Error('approve completion failed');
    const state = mockGateApi({
      gate: baseGate({ status: 'takeover_in_progress' }),
      run: baseRun({ status: 'human_takeover' }),
      extra: {
        continueBehavior: () => {
          throw failure;
        },
      },
    });
    const onResolved = vi.fn();
    render(<HumanGatePanel runId="run-1" gateId="gate-1" onResolved={onResolved} />);
    await screen.findByText('src/a.js');
    const runLoadsBefore = state.calls.filter(([path]) => path === '/runs/run-1').length;

    await openGateMenuItem(/^End Takeover$/i);
    fireEvent.click(await screen.findByText('End and approve'));
    fireEvent.click(await screen.findByRole('button', { name: 'End and approve' }));

    await waitFor(() => expect(state.takeoverContinueCalls).toHaveLength(1));
    await waitFor(() => expect(errorFromSpy).toHaveBeenCalledWith(failure, 'Failed to end takeover'));
    await waitFor(() =>
      expect(state.calls.filter(([path]) => path === '/runs/run-1').length).toBeGreaterThan(runLoadsBefore),
    );
    expect(onResolved).not.toHaveBeenCalled();
  });

  it('forced unchanged retry preserves every option and reports retry failure without resolving', async () => {
    const forcedRetryFailure = new Error('forced retry failed');
    const state = mockGateApi({
      gate: baseGate({ status: 'takeover_in_progress' }),
      run: baseRun({ status: 'human_takeover' }),
      extra: {
        continueBehavior: (body: { allow_unchanged_takeover: boolean }) => {
          if (!body.allow_unchanged_takeover) {
            throw new Error('conflict: Takeover branch has no new commits to continue');
          }
          throw forcedRetryFailure;
        },
      },
    });
    const onResolved = vi.fn();
    render(<HumanGatePanel runId="run-1" gateId="gate-1" onResolved={onResolved} />);
    await screen.findByText('src/a.js');

    await openGateMenuItem(i18n.t('gate.endTakeover'));
    fireEvent.click(await screen.findByText('End without approval'));
    fireEvent.change(screen.getByLabelText('Expected remote HEAD SHA'), {
      target: { value: 'dddddddddddddddddddddddddddddddddddddddd' },
    });
    fireEvent.change(screen.getByLabelText('Comment'), {
      target: { value: 'Retry with all original options' },
    });
    fireEvent.click(screen.getByRole('button', { name: 'Return to review' }));

    await waitFor(() => expect(confirmSpy).toHaveBeenCalledTimes(1));
    expect(errorFromSpy).not.toHaveBeenCalled();
    const confirmArgs = confirmSpy.mock.calls[0]?.[0] as { onOk: () => Promise<void> };
    const runLoadsBeforeRetry = state.calls.filter(([path]) => path === '/runs/run-1').length;
    await confirmArgs.onOk();

    await waitFor(() => expect(state.takeoverContinueCalls).toHaveLength(2));
    expect(state.takeoverContinueCalls?.[1]).toEqual({
      expected_gate_version: 3,
      comment: 'Retry with all original options',
      expected_remote_head_sha: 'dddddddddddddddddddddddddddddddddddddddd',
      allow_unchanged_takeover: true,
      completion_mode: 'return_to_gate',
    });
    await waitFor(() =>
      expect(errorFromSpy).toHaveBeenCalledWith(forcedRetryFailure, 'Failed to end takeover'),
    );
    await waitFor(() =>
      expect(state.calls.filter(([path]) => path === '/runs/run-1').length).toBeGreaterThan(runLoadsBeforeRetry),
    );
    expect(onResolved).not.toHaveBeenCalled();
  });

  it('renders Russian return outcome and retry confirmation copy', async () => {
    await i18n.changeLanguage('ru');
    mockGateApi({
      gate: baseGate({ status: 'takeover_in_progress' }),
      run: baseRun({ status: 'human_takeover' }),
      extra: {
        continueBehavior: (body: { allow_unchanged_takeover: boolean }) => {
          if (!body.allow_unchanged_takeover) {
            throw new Error('conflict: Takeover branch has no new commits to continue');
          }
          return {};
        },
      },
    });
    render(<HumanGatePanel runId="run-1" gateId="gate-1" />);
    await screen.findByText('src/a.js');

    await openGateMenuItem(i18n.t('gate.endTakeover'));
    fireEvent.click(await screen.findByText('Завершить без одобрения'));
    expect(await screen.findByText('Завершить перехват без одобрения')).toBeInTheDocument();
    expect(screen.getByText('Гейт останется открытым')).toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: 'Вернуться к проверке' }));

    await waitFor(() => expect(confirmSpy).toHaveBeenCalledTimes(1));
    const confirmArgs = confirmSpy.mock.calls[0]?.[0] as {
      title: string;
      content: string;
      okText: string;
    };
    expect(confirmArgs.title).toBe('Новые удалённые коммиты не найдены');
    expect(confirmArgs.content).toBe(
      'Ветка перехвата не содержит новых удалённых коммитов с момента начала перехвата. Всё равно завершить перехват и вернуться к проверке?',
    );
    expect(confirmArgs.okText).toBe('Всё равно завершить перехват');
    expect(errorFromSpy).not.toHaveBeenCalled();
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
  beforeEach(async () => {
    await i18n.changeLanguage('en');
    authState.user = { roles: ['TEAM_MEMBER', 'PRODUCT_OWNER'] };
    vi.mocked(apiRequest).mockReset();
  });
  afterEach(() => { vi.clearAllMocks(); });

  it('keeps gate select portals inside the retained permission boundary and preserves the instruction on restore', async () => {
    mockGateApi({ run: baseRun({ ai_session_mode: 'isolated_attempt_sessions' }) });
    authState.user.permissions = { run_list: true };
    const View = () => <MemoryRouter><RequirePermission permission="run_list"><HumanGatePanel runId="run-1" gateId="gate-1" /></RequirePermission></MemoryRouter>;
    const { rerender, container } = render(<View />);
    await screen.findByText('src/a.js');
    await openGateMenuItem(/^rework$/i);
    fireEvent.change(screen.getByTestId('gate-rework-instruction'), { target: { value: 'Retained gate instruction' } });
    fireEvent.mouseDown(await screen.findByRole('combobox'));
    const dropdown = await waitFor(() => {
      const element = document.querySelector<HTMLElement>('.ant-select-dropdown');
      expect(element).toBeVisible();
      return element!;
    });
    expect(container).toContainElement(dropdown);
    authState.user.permissions = {};
    rerender(<View />);
    expect(dropdown).not.toBeVisible();
    expect(screen.getByTestId('gate-rework-instruction')).not.toBeVisible();
    authState.user.permissions = { run_list: true };
    rerender(<View />);
    expect(screen.getByTestId('gate-rework-instruction')).toHaveValue('Retained gate instruction');
  });

  it('Discard: clearing Keep changes sends keep_changes: false and session_policy: new_session', async () => {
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

    await openGateMenuItem(/^rework$/i);
    const switchEl = await screen.findByRole('checkbox', { name: 'Keep changes' });
    expect(switchEl).toBeChecked();
    fireEvent.click(switchEl);
    expect(switchEl).not.toBeChecked();

    fireEvent.change(screen.getByTestId('gate-rework-instruction'), { target: { value: 'discard and redo' } });
    fireEvent.click(screen.getByRole('button', { name: /send for rework/i }));

    await waitFor(() => expect(state.rework).toBeTruthy());
    expect(state.rework?.keep_changes).toBe(false);
    // discard всегда шлёт session_policy new_session (сброс сессии), независимо от run mode.
    expect(state.rework?.session_policy).toBe('new_session');
  });

  it('isolated_attempt_sessions + keep changes: показывает селектор session policy, по умолчанию new_session', async () => {
    const state = mockGateApi({
      run: baseRun({ ai_session_mode: 'isolated_attempt_sessions' }),
    });
    render(<HumanGatePanel runId="run-1" gateId="gate-1" />);
    await screen.findByText('src/a.js');

    await openGateMenuItem(/^rework$/i);
    // Селектор session policy виден (keep changes по умолчанию true + isolated mode).
    const combo = await screen.findByRole('combobox');
    expect(combo).toBeInTheDocument();

    fireEvent.change(screen.getByTestId('gate-rework-instruction'), { target: { value: 'please tweak' } });
    fireEvent.click(screen.getByRole('button', { name: /send for rework/i }));

    await waitFor(() => expect(state.rework).toBeTruthy());
    expect(state.rework?.keep_changes).toBe(true);
    expect(state.rework?.session_policy).toBe('new_session');
  });

  it('shared_run_session + keep changes: session policy фиксирована (селектор скрыт), resume_previous_session', async () => {
    const state = mockGateApi({
      run: baseRun({ ai_session_mode: 'shared_run_session' }),
    });
    render(<HumanGatePanel runId="run-1" gateId="gate-1" />);
    await screen.findByText('src/a.js');

    await openGateMenuItem(/^rework$/i);
    // Селектор не рендерится для shared_run_session — фиксированная политика.
    expect(screen.queryByRole('combobox')).not.toBeInTheDocument();
    expect(screen.getByText('Session mode is fixed at run level.')).toBeInTheDocument();

    fireEvent.change(screen.getByTestId('gate-rework-instruction'), { target: { value: 'please tweak again' } });
    fireEvent.click(screen.getByRole('button', { name: /send for rework/i }));

    await waitFor(() => expect(state.rework).toBeTruthy());
    expect(state.rework?.keep_changes).toBe(true);
    expect(state.rework?.session_policy).toBe('resume_previous_session');
  });
});


describe('HumanGatePanel optional role review', () => {
  beforeEach(async () => { await i18n.changeLanguage('en'); vi.mocked(apiRequest).mockReset(); });
  it.each(['approve', 'rework'] as const)('keeps direct %s and optionally starts one review in its own action panel', async (action) => {
    const review = reviewFixture(); review.permissions.can_start_review = true;
    const state = mockGateApi({ review });
    const onResolved = vi.fn();
    render(<HumanGatePanel runId="run-1" gateId="gate-1" onResolved={onResolved} />);
    await screen.findByText('src/a.js');
    await openGateMenuItem(action === 'approve' ? 'Approve' : 'Rework');
    if (action === 'rework') fireEvent.change(screen.getByTestId('gate-rework-instruction'), { target: { value: 'fix' } });
    fireEvent.click(await screen.findByRole('button', { name: 'Send for review' }));
    fireEvent.click(screen.getByRole('button', { name: 'Approval participants' }));
    await screen.findByRole('img', { name: 'QA: Pending' });
    expect(onResolved).not.toHaveBeenCalled();
    const start = state.calls.find(([path]) => path.endsWith('/start-review'));
    expect(JSON.parse(String((start?.[1] as { body: string }).body))).toMatchObject({ initial_verdict: action.toUpperCase() });
    expect(screen.queryByRole('button', { name: /send for review/i })).toBeNull();
    expect(screen.queryByRole('button', { name: 'Human Takeover' })).toBeNull();
  });
  it('does not offer optional start without configured reviewer permission', async () => {
    mockGateApi();
    render(<HumanGatePanel runId="run-1" gateId="gate-1" />);
    await openGateMenuItem('Approve');
    expect(screen.queryByRole('button', { name: /send for review/i })).toBeNull();
  });
});


it('does not resolve takeover from requested completion mode without an actual final receipt', async () => {
  await i18n.changeLanguage('en');
  vi.mocked(apiRequest).mockReset();
  mockGateApi({ gate: baseGate({ status: 'takeover_in_progress' }),
    run: baseRun({ status: 'human_takeover' }),
    extra: { continueBehavior: () => ({ status: 'takeover_in_progress' }) } });
  const onResolved = vi.fn();
  render(<HumanGatePanel runId="run-1" gateId="gate-1" onResolved={onResolved} />);
  await openGateMenuItem(/^End Takeover$/i);
  fireEvent.click(await screen.findByText('End and approve'));
  fireEvent.click(await screen.findByRole('button', { name: 'End and approve' }));
  await waitFor(() => expect(vi.mocked(apiRequest).mock.calls.some(([p]) => p.endsWith('/takeover/continue'))).toBe(true));
  await waitFor(() => expect(screen.queryByText('End takeover and approve')).toBeNull());
  expect(onResolved).not.toHaveBeenCalled();
});
