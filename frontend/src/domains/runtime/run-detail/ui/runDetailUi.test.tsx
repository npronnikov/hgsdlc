// Слитный сьют: 11 исходных файлов (рецепт merge-suites v2 + канонический мок-харнесс).

import { useEffect, useRef, StrictMode } from 'react';
import type { ComponentType } from 'react';
import { beforeEach, vi, afterEach, describe, expect, it } from 'vitest';
import { apiRequest } from '@shared/api/request';
import { i18n, message } from '@shared/index';
import type { CodeChangesWorkbenchProps } from '../../code/ui/CodeChangesWorkbench';
import { inputPermissionsFixture } from '../../gate/testing/inputPermissionsFixture';
import { reviewFixture, activeReviewFixture } from '../../gate/testing/reviewFixtures';
import { fireEvent, render, screen, waitFor, within, act } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { HumanGatePanel } from './HumanGatePanel';
import { App, Modal } from 'antd';
import type { GateReview } from '../../gate/model/reviewTypes';
import { MemoryRouter } from 'react-router-dom';
import { RequirePermission } from '@shared/rbac/guards';
import { NodeDetailPanel } from './NodeDetailPanel';
import { NodeLogViewer } from './NodeLogViewer';
import { NodeLogJumpControl } from './NodeLogJumpControl';
import { NodeExecDuration } from './NodeExecDuration';
import { RunCodeEditor } from './RunCodeEditor';
import { RunInfoTab } from './RunInfoTab';
import { ExternalGatePanel } from './ExternalGatePanel';

// ХАРНЕСС слияния run-detail/ui: канонические моки по рецепту gate-домена.
// Каждый модуль, который мокал хотя бы один исходник, получает здесь единственную
// фабрику; пер-describe семантика — через назначение дублей в beforeEach describe'а.


// jsdom не реализует scrollIntoView, а чат-drawer GatePanel скроллит к последнему
// сообщению — локальная заглушка (не трогаем общий test-setup ради одного сьюта).
if (!window.HTMLElement.prototype.scrollIntoView) {
  window.HTMLElement.prototype.scrollIntoView = (): void => {};
}

// apiRequest: единый vi.fn на файл; тот же инстанс пробрасывается в баррель
// @shared/index (gateApi.ts и code/* импортируют apiRequest именно через баррель).
const requestMock = vi.hoisted(() => ({ apiRequest: vi.fn() }));
vi.mock('@shared/api/request', async () => {
  const actual = await vi.importActual<typeof import('@shared/api/request')>('@shared/api/request');
  return { ...actual, apiRequest: requestMock.apiRequest };
});

// useAuth: мутабельный authState (супершейп четырёх исходных HumanGatePanel-сьютов).
// Файловый beforeEach сбрасывает в дефолт, describe переопределяет поля под себя.
const authState = vi.hoisted(() => ({
  token: '',
  user: null as null | { roles: string[]; permissions?: Record<string, boolean> },
  loading: false,
  roleCatalog: undefined as undefined | { roles: Array<{ id: string; label: string }> },
}));
vi.mock('@shared/auth/AuthContext', async () => {
  const actual = await vi.importActual<typeof import('@shared/auth/AuthContext')>('@shared/auth/AuthContext');
  return { ...actual, useAuth: () => authState as unknown as ReturnType<typeof actual.useAuth> };
});

// ThemeContext: isDark = false, как в исходных сьютах (полная форма значения).
vi.mock('@shared/theme/ThemeContext', async () => {
  const actual = await vi.importActual<typeof import('@shared/theme/ThemeContext')>('@shared/theme/ThemeContext');
  return {
    ...actual,
    useThemeMode: () => ({
      mode: 'light', isDark: false, setMode: vi.fn(), toggleMode: vi.fn(),
    }) as ReturnType<typeof actual.useThemeMode>,
  };
});

// HumanFormViewer: «не форма / валидна» — фабрика идентична во всех четырёх исходниках.
vi.mock('@shared/ui/HumanFormViewer', async () => {
  const actual = await vi.importActual<typeof import('@shared/ui/HumanFormViewer')>('@shared/ui/HumanFormViewer');
  return {
    ...actual,
    default: () => <div>Human form viewer</div>,
    isHumanForm: () => null,
    validateHumanForm: () => null,
  };
});

// Баррель @shared/index. Исходные HumanGatePanel-сьюты баррель НЕ мокали: его реэкспорты
// пробрасывали стабы исходных модулей в гейт-код (gateApi/useGate/useGateActions берут
// apiRequest/useAuth/isHumanForm именно отсюда). NodeDetailPanel.copy.test наоборот мокал
// сам баррель (message/useRunHooksPolling/useThemeMode). Харнесс совмещает оба поведения:
// спред актуала + те же стабы на реэкспортируемых именах + заглушки NodeDetailPanel.copy.
const mocks = vi.hoisted(() => ({ messageSuccess: vi.fn(), messageErrorFrom: vi.fn() }));
vi.mock('@shared/index', async () => {
  const actual = await vi.importActual<typeof import('@shared/index')>('@shared/index');
  return {
    ...actual,
    apiRequest: requestMock.apiRequest,
    useAuth: () => authState as unknown as ReturnType<typeof actual.useAuth>,
    message: { ...actual.message, success: mocks.messageSuccess, errorFrom: mocks.messageErrorFrom },
    HumanFormViewer: () => <div>Human form viewer</div>,
    isHumanForm: () => null,
    validateHumanForm: () => null,
    useRunHooksPolling: () => ({ outboundRecords: [], loading: false }),
    useThemeMode: () => ({ mode: 'light', isDark: false, setMode: vi.fn(), toggleMode: vi.fn() }),
  };
});

// Monaco: исходные фабрики давали три разных набора стабов (div-заглушки
// HumanGatePanel.test; интерактивные textarea 'editor'/'diff-editor' у actions+rework;
// textarea 'monaco-editor'/'monaco-diff-editor' у characterization) плюс фейковый
// редактор NodeLogViewer. Сменные дубли; файловый beforeEach ставит characterization-вариант.
type MonacoStubProps = {
  value?: string;
  onChange?: (value: string) => void;
  onMount?: (instance: unknown, monaco: unknown) => void;
};
const monacoMock = vi.hoisted(() => ({
  Editor: null as null | ComponentType<MonacoStubProps>,
  DiffEditor: null as null | ComponentType<MonacoStubProps>,
}));
const MonacoEditorStub = ({ value, onChange }: MonacoStubProps) => (
  <textarea data-testid="monaco-editor" value={value ?? ''}
    onChange={(e) => onChange && onChange(e.target.value)} />
);
const MonacoDiffStub = () => <div data-testid="monaco-diff-editor" />;
const PlainEditorStub = () => <div data-testid="monaco-editor" />;
const ActionEditorStub = ({ value, onChange }: MonacoStubProps) => (
  <textarea data-testid="editor" value={value ?? ''}
    onChange={(e) => onChange && onChange(e.target.value)} />
);
const ActionDiffStub = () => <div data-testid="diff-editor" />;
// Локальный monaco-бандл в jsdom не грузим: гейт обёрток открывается сразу
vi.mock('@shared/lib/monacoBootstrap', () => ({
  ensureMonaco: () => Promise.resolve({}),
  isMonacoReady: () => true,
}));
vi.mock('@monaco-editor/react', () => ({
  __esModule: true,
  default: (props: MonacoStubProps) => {
    const Stub = monacoMock.Editor ?? MonacoEditorStub;
    return <Stub {...props} />;
  },
  DiffEditor: (props: MonacoStubProps) => {
    const Stub = monacoMock.DiffEditor ?? MonacoDiffStub;
    return <Stub {...props} />;
  },
}));

// Чужой код-баррель @domains/runtime/code: importActual-spread обязателен — остальным
// сьютам нужны настоящие matches*/нормализации. CodeChangesWorkbench — сменный дубль:
// по умолчанию настоящий (HumanGatePanel-сьюты рендерят реальный workbench), RunCodeEditor
// назначает захватывающий стаб. createRunCodeDataSource — vi.fn с пустым источником,
// как в исходном RunCodeEditor-сьюте.
const workbenchMock = vi.hoisted(() => ({ Component: null as null | ComponentType<CodeChangesWorkbenchProps> }));
type WorkbenchPropsLike = {
  editMode?: string;
  defaultPanel?: string;
  showFullTree?: boolean;
  refreshKey?: number;
  backgroundRefreshEnabled?: boolean;
};
let lastWorkbenchProps: WorkbenchPropsLike | null = null;
vi.mock('@domains/runtime/code', async () => {
  const actual = await vi.importActual<typeof import('@domains/runtime/code')>('@domains/runtime/code');
  return {
    ...actual,
    createRunCodeDataSource: vi.fn(() => ({}) as unknown as ReturnType<typeof actual.createRunCodeDataSource>),
    CodeChangesWorkbench: (props: CodeChangesWorkbenchProps) => {
      const Stub = workbenchMock.Component ?? actual.CodeChangesWorkbench;
      return <Stub {...props} />;
    },
  };
});
const RunCodeWorkbenchStub = (props: CodeChangesWorkbenchProps) => {
  lastWorkbenchProps = props as unknown as WorkbenchPropsLike;
  return <div data-testid="workbench-mock">{String(lastWorkbenchProps?.refreshKey)}</div>;
};

// useNodeExecutionLog (мокует только NodeLogViewer-сьют) и машинерия его фейкового
// Monaco-редактора: мутируемые `logs`/`editor` живут на уровне модуля — их читают
// и vi.mock-фабрика, и describe, и сам стаб.
const logs = vi.hoisted(() => ({ stdout: '', stderr: '', running: true, ready: true }));
vi.mock('../hooks/useNodeExecutionLog', () => ({
  useNodeExecutionLog: ({ source = 'stdout' }: { source?: 'stdout' | 'stderr' }) =>
    ({ content: logs[source], running: logs.running }),
}));

function event<T>() {
  const listeners = new Set<(value: T) => void>();
  return {
    listen: (handler: (value: T) => void) => { listeners.add(handler); return { dispose: () => listeners.delete(handler) }; },
    emit: (value: T) => listeners.forEach(handler => handler(value)),
    listeners,
  };
}

// The wrapper applies readonly controlled value in a passive effect. Model resets
// emit size/scroll events and reset selection; spies alone would miss this bug.
function fakeEditor() {
  const scroll = event<{ scrollTopChanged: boolean; scrollHeightChanged: boolean }>();
  const size = event<{ contentHeightChanged: boolean; contentWidthChanged: boolean }>();
  const layout = event<{ height: number; width: number }>();
  const dispose = event<void>();
  let height = 200;
  let width = 400;
  let scrollHeight = 200;
  let top = 0;
  let selection = 0;
  const api = {
    onDidScrollChange: scroll.listen,
    onDidContentSizeChange: size.listen,
    onDidLayoutChange: layout.listen,
    onDidDispose: dispose.listen,
    getScrollTop: () => top,
    getScrollHeight: () => scrollHeight,
    getLayoutInfo: () => ({ height, width, verticalScrollbarWidth: 14 }),
    focus: vi.fn(),
    getOption: () => 20,
    getModel: () => ({}),
    saveViewState: () => ({ top, selection }),
    restoreViewState: (state: { top: number; selection: number }) => { selection = state.selection; api.setScrollTop(state.top); },
    setScrollTop: (next: number, notify = true) => {
      const prev = top;
      top = Math.max(0, Math.min(next, scrollHeight - height));
      if (notify && top !== prev) scroll.emit({ scrollTopChanged: true, scrollHeightChanged: false });
    },
    scrollHorizontally: () => scroll.emit({ scrollTopChanged: false, scrollHeightChanged: false }),
    update: (value: string) => {
      scrollHeight = Math.max(height, value.length * 2);
      size.emit({ contentHeightChanged: true, contentWidthChanged: false });
      top = 0;
      selection = 0;
      scroll.emit({ scrollTopChanged: true, scrollHeightChanged: true });
      // A reset can also emit a scroll-only event after size notification.
      scroll.emit({ scrollTopChanged: true, scrollHeightChanged: false });
    },
    resize: (nextHeight: number, nextWidth = width) => {
      height = nextHeight;
      width = nextWidth;
      // Monaco clamps scrollTop on viewport resize even if scrollHeight is unchanged.
      api.setScrollTop(top);
      layout.emit({ height, width });
    },
    grow: (extra: number) => {
      scrollHeight += extra;
      size.emit({ contentHeightChanged: true, contentWidthChanged: false });
      scroll.emit({ scrollTopChanged: false, scrollHeightChanged: true });
    },
    select: (value: number) => { selection = value; },
    selection: () => selection,
    dispose: () => dispose.emit(),
    listenerCount: () => scroll.listeners.size + size.listeners.size + layout.listeners.size + dispose.listeners.size,
  };
  return api;
}

let editor: ReturnType<typeof fakeEditor>;

const MockEditor = ({ value, onMount }: { value: string; onMount?: (instance: unknown, monaco: unknown) => void }) => {
  const callback = useRef(onMount);
  useEffect(() => {
    if (!logs.ready) return;
    editor = fakeEditor();
    editor.update(value);
    callback.current?.(editor, { editor: { ScrollType: { Immediate: 1 }, EditorOption: { lineHeight: 67 } } });
    return () => editor.dispose();
    // Match the real wrapper: content changes do not remount the editor.
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [logs.ready]);
  useEffect(() => { if (logs.ready) editor.update(value); }, [value]);
  return <div data-testid="monaco-value">{value}</div>;
};

// Файловый сброс: дефолты харнесса (значения соответствуют состоянию свежего
// исходного файла перед его beforeEach), describe переопределяет поверх.
beforeEach(async () => {
  authState.token = '';
  authState.user = { roles: ['TEAM_MEMBER', 'PRODUCT_OWNER'] };
  authState.loading = false;
  authState.roleCatalog = undefined;
  monacoMock.Editor = MonacoEditorStub;
  monacoMock.DiffEditor = MonacoDiffStub;
  workbenchMock.Component = null;
  lastWorkbenchProps = null;
  vi.mocked(apiRequest).mockReset();
  await i18n.changeLanguage('en');
});

describe('HumanGatePanel.test', () => {
// Состояние исходного модуля: roleCatalog для лейблов ролей + non-interactive Monaco-заглушки.
beforeEach(() => {
  authState.user = { roles: ['TEAM_MEMBER'] };
  authState.roleCatalog = { roles: [{ id: 'PRODUCT_OWNER', label: 'Product Owner' }] };
  monacoMock.Editor = PlainEditorStub;
  monacoMock.DiffEditor = MonacoDiffStub;
});











function buildRunResponse({ gateKind = 'human_approval' } = {}): Record<string, unknown> {
  return {
    run_id: 'run-1',
    status: 'waiting_gate',
    current_gate: {
      gate_id: 'gate-1',
      run_id: 'run-1',
      node_execution_id: 'node-exec-1',
      node_id: 'review-change',
      gate_kind: gateKind,
      status: gateKind === 'human_input' ? 'awaiting_input' : 'awaiting_assignee_decision',
      assignee_role: 'PRODUCT_OWNER',
      resource_version: 0,
      payload: {
        user_instructions: 'Review snapshot changes.',
        human_input_artifacts: [],
      },
    },
  };
}

describe('HumanGatePanel role-aware warnings', () => {
  beforeEach(() => {
    authState.user = { roles: ['TEAM_MEMBER'] };
    vi.mocked(apiRequest).mockReset();
  });

  afterEach(() => {
    vi.clearAllMocks();
  });

  it('keeps approval view available while server permissions deny mutation', async () => {
    vi.mocked(apiRequest).mockImplementation(async (path) => {
      if (path === '/runtime/gates/gate-1/review-comments') return [];
      if (path === '/runtime/gates/gate-1/review') { const review = reviewFixture(); review.permissions = { ...review.permissions, can_approve: false, can_rework: false, can_takeover: false }; return review; }
      if (path === '/runs/run-1') {
        return buildRunResponse({ gateKind: 'human_approval' });
      }
      if (path === '/gates/gate-1/changes') {
        return {
          git_changes: [],
          git_summary: { files_changed: 0, added_lines: 0, removed_lines: 0, status_label: 'Ready' },
        };
      }
      throw new Error(`Unexpected API path: ${String(path)}`);
    });

    render(<HumanGatePanel runId="run-1" gateId="gate-1" />);

    fireEvent.click(await screen.findByRole('button', { name: 'Participants' }));
    expect(await screen.findByRole('img', { name: 'PRODUCT_OWNER: Pending' })).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Approve' })).not.toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Human Takeover' })).not.toBeInTheDocument();
  });

  it('shows an inline warning when the server denies input read and submit despite matching actor role', async () => {
    authState.user = { roles: ['PRODUCT_OWNER'] };
    vi.mocked(apiRequest).mockImplementation(async (path) => {
      if (path === '/runtime/gates/gate-1/review-comments') return [];
      if (path === '/runtime/gates/gate-1/review') { const review = reviewFixture(); review.permissions = { ...review.permissions, can_approve: false, can_rework: false, can_takeover: false }; return review; }
      if (path === '/runtime/gates/gate-1/permissions') return inputPermissionsFixture({ gate_version: 0,
        permissions: { can_view_code: false, can_submit: false, can_rework: false } });
      if (path === '/runs/run-1') {
        return buildRunResponse({ gateKind: 'human_input' });
      }
      if (path === '/gates/gate-1/changes') {
        return {
          git_changes: [],
          git_summary: { files_changed: 0, added_lines: 0, removed_lines: 0, status_label: 'Awaiting input' },
        };
      }
      throw new Error(`Unexpected API path: ${String(path)}`);
    });

    render(<HumanGatePanel runId="run-1" gateId="gate-1" />);

    expect(await screen.findByText('This gate is waiting for Product Owner input')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Actions' })).not.toBeInTheDocument();
  });
});
});

describe('HumanGatePanel.actions.test', () => {
// Характеризация пробелов, отмеченных ревью Фазы 4: approve / ask-chat / takeover
// (start + continue + no-new-commits conflict + empty-diff) / rework keep-vs-discard +
// session_policy. Гейт уже рендерит CodeChangesWorkbench (Фаза 4) — см. GatePanel.tsx.

// jsdom не реализует scrollIntoView — заглушка уже стоит в харнессе файла.

// Состояние исходного модуля: token + интерактивные стабы 'editor'/'diff-editor'.
beforeEach(() => {
  authState.token = 'session';
  monacoMock.Editor = ActionEditorStub;
  monacoMock.DiffEditor = ActionDiffStub;
});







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
  files?: Record<string, string>;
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
    if (path.startsWith('/gates/gate-1/diff')) {
      const file = new URL(path, 'http://localhost').searchParams.get('path') ?? '';
      return { original_content: 'x', modified_content: options.files?.[file] ?? 'y', patch: 'p' };
    }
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
  const item = await screen.findByText(label);
  if (item.closest('[role="menuitem"]')?.getAttribute('aria-haspopup') === 'true') {
    await userEvent.hover(item);
  } else {
    fireEvent.click(item);
  }
}

describe('HumanGatePanel — approval Run artifacts', () => {
  const draft = '.hgsdlc/nodes/draft/attempt-1/report.md';
  const status = '.hgsdlc/nodes/draft/attempt-1/status.json';
  const previous = '.hgsdlc/nodes/final/attempt-1/report.md';
  const final = '.hgsdlc/nodes/final/attempt-2/report.md';
  const notes = '.hgsdlc/nodes/final/attempt-2/notes.md';
  const files = { [draft]: 'Draft', [previous]: 'Old report', [final]: 'Ready for review', [notes]: 'Notes' };
  const runChanges = (...paths: string[]) => paths.map(path => ({ path: path.slice('.hgsdlc/'.length), status: 'present' }));
  const fileList = () => within(screen.getByRole('region', { name: 'Files' }));
  const reference = (path: string, required: boolean) => ({
    scope: 'run', source_node_id: 'final', path: '/workspace/' + path, workspace_path: path, required,
  });

  it.each([false, true])('opens only the exact referenced attempt regardless of API order (reverse=%s)', async (reverse) => {
    const changes = runChanges(draft, status, previous, final);
    const state = mockGateApi({
      files,
      gate: baseGate({ payload: { execution_context_artifacts: [reference(final, true)] } }),
      changes: baseChanges({ git_changes: [], focus_file_path: null, run_scope_changes: reverse ? changes.reverse() : changes }),
    });
    await act(async () => { render(<HumanGatePanel runId="run-1" gateId="gate-1" />); });

    expect(await screen.findByTestId('editor')).toHaveValue('Ready for review');
    expect(state.calls.filter(([url]) => url.startsWith('/gates/gate-1/diff')).map(([url]) =>
      new URL(url, 'http://localhost').searchParams.get('path'))).toEqual([final]);
    expect(fileList().getByText(final)).toBeInTheDocument();
    for (const hidden of [draft, status, previous]) expect(fileList().queryByText(hidden)).toBeNull();

    const all = screen.getByRole('checkbox', { name: 'All Run artifacts' });
    fireEvent.click(all);
    expect(fileList().getByText(status)).toBeInTheDocument();
    expect(fileList().getByText(previous)).toBeInTheDocument();
    await act(async () => { fireEvent.click(fileList().getByText(draft)); });
    expect(screen.getByTestId('editor')).toHaveValue('Draft');
    await act(async () => { fireEvent.click(all); });
    expect(fileList().queryByText(draft)).toBeNull();
    expect(screen.getByTestId('editor')).toHaveValue('Ready for review');
  });

  it.each([true, false])('lists references in context order and prefers the first required over Git focus (required=%s)', async (required) => {
    mockGateApi({
      files,
      gate: baseGate({ payload: { execution_context_artifacts: [
        { scope: 'project', path: '/workspace/main/report.md', required: true },
        reference(notes, false), reference(final, required),
      ] } }),
      changes: baseChanges({ run_scope_changes: runChanges(final, draft, notes) }),
    });
    await act(async () => { render(<HumanGatePanel runId="run-1" gateId="gate-1" />); });

    expect(await screen.findByTestId('editor')).toHaveValue(required ? 'Ready for review' : 'Notes');
    expect(fileList().getAllByTitle(/^\.hgsdlc\/nodes\/.+\.md$/).map(el => el.title)).toEqual([notes, final]);
    fireEvent.click(fileList().getByText('Changes'));
    expect(fileList().getByText('src/a.js')).toBeInTheDocument();
  });

  it('restores the submitted report when leaving All Run artifacts after opening a Git file', async () => {
    mockGateApi({
      files: { ...files, 'main/report.md': 'Git draft' },
      gate: baseGate({ payload: { execution_context_artifacts: [reference(final, true)] } }),
      changes: baseChanges({
        git_changes: [{ path: 'main/report.md', status: 'added' }],
        focus_file_path: 'main/report.md', run_scope_changes: runChanges(draft, final),
      }),
    });
    render(<HumanGatePanel runId="run-1" gateId="gate-1" />);
    expect(await screen.findByTestId('editor')).toHaveValue('Ready for review');
    fireEvent.click(fileList().getByRole('checkbox', { name: 'All Run artifacts' }));
    fireEvent.click(fileList().getByText('Changes'));
    await act(async () => { fireEvent.click(fileList().getByText('main/report.md')); });
    expect(screen.getByTestId('editor')).toHaveValue('Git draft');
    fireEvent.click(fileList().getByText('Artifacts'));
    await act(async () => { fireEvent.click(fileList().getByRole('checkbox', { name: 'All Run artifacts' })); });
    expect(screen.getByTestId('editor')).toHaveValue('Ready for review');
  });

  it('preserves active takeover diff focus when the approval artifact is unchanged', async () => {
    mockGateApi({
      run: baseRun({ status: 'human_takeover' }),
      gate: baseGate({ status: 'takeover_in_progress', payload: {
        takeover_mode: 'ide', execution_context_artifacts: [reference(final, true)],
      } }),
      changes: baseChanges({ run_scope_changes: [] }),
    });
    render(<HumanGatePanel runId="run-1" gateId="gate-1" />);
    await screen.findByRole('region', { name: 'Files' });
    expect(fileList().queryByText('Some artifacts submitted for approval are unavailable.')).toBeNull();
    expect(await screen.findByTestId('diff-editor')).toBeInTheDocument();
  });

  it.each([false, true])('chooses by reference order before deduplicating the list (legacy=%s)', async (legacy) => {
    const references = [reference(notes, false), reference(final, true), reference(notes, true)];
    mockGateApi({
      files,
      gate: baseGate({ payload: { execution_context_artifacts: legacy
        ? references.map(({ source_node_id, path }) => ({ source_node_id, path }))
        : references } }),
      run: baseRun({ flow_snapshot: { nodes: [{ id: 'review', execution_context: references.map(ref => ({
        type: 'artifact_ref', node_id: 'final', scope: 'run', path: ref.path.split('/').pop(), required: ref.required,
      })) }] } }),
      changes: baseChanges({ run_scope_changes: runChanges(notes, final) }),
    });
    render(<HumanGatePanel runId="run-1" gateId="gate-1" />);
    expect(await screen.findByTestId('editor')).toHaveValue('Ready for review');
    expect(fileList().getAllByTitle(/^\.hgsdlc\/nodes\/.+\.md$/).map(el => el.title)).toEqual([notes, final]);
    expect(fileList().queryByText('Some artifacts submitted for approval are unavailable.')).toBeNull();
  });

  it.each([
    ['report.md', 'artifact_ref'], ['./report.md', 'artifact_ref'], ['**/report.md', 'artifact_ref'],
    ['report.md', 'ARTIFACT_REF'], ['report.md', 'artifact-ref'],
  ])('resolves required %s with type %s in older Gate payloads', async (path, type) => {
    mockGateApi({
      files,
      gate: baseGate({ payload: { execution_context_artifacts: [
        { source_node_id: 'final', path: '/workspace/' + notes },
        { source_node_id: 'final', path: '/workspace/' + final },
      ] } }),
      run: baseRun({ flow_snapshot: { nodes: [{ id: 'review', execution_context: [
        { type: 'artifact_ref', node_id: 'final', scope: 'run', path: 'notes.md', required: false },
        { type, node_id: 'final', scope: 'run', path, required: true },
      ] }] } }),
      changes: baseChanges({ git_changes: [], focus_file_path: null, run_scope_changes: runChanges(previous, notes, final) }),
    });
    await act(async () => { render(<HumanGatePanel runId="run-1" gateId="gate-1" />); });

    expect(await screen.findByTestId('editor')).toHaveValue('Ready for review');
    expect(fileList().queryByText(previous)).toBeNull();
  });

  it('warns when the source attempt is missing without opening a different report', async () => {
    const state = mockGateApi({
      files,
      gate: baseGate({ payload: { execution_context_artifacts: [reference(final, true)] } }),
      changes: baseChanges({ git_changes: [], focus_file_path: null, run_scope_changes: runChanges(draft, previous) }),
    });
    await act(async () => { render(<HumanGatePanel runId="run-1" gateId="gate-1" />); });
    expect(await screen.findByText('Some artifacts submitted for approval are unavailable.')).toBeInTheDocument();
    expect(state.calls.filter(([url]) => url.startsWith('/gates/gate-1/diff'))).toEqual([]);
    expect(fileList().queryByText(previous)).toBeNull();
    const all = screen.getByRole('checkbox', { name: 'All Run artifacts' });
    fireEvent.click(all);
    expect(fileList().getByText(previous)).toBeInTheDocument();
    expect(screen.queryByTestId('editor')).toBeNull();
    await act(async () => { fireEvent.click(fileList().getByText(previous)); });
    expect(screen.getByTestId('editor')).toHaveValue('Old report');
    fireEvent.click(all);
    expect(screen.queryByTestId('editor')).toBeNull();
  });

  it('does not open a draft if the Run context could not be resolved', async () => {
    mockGateApi({
      files,
      gate: baseGate({ payload: { execution_context_artifacts: [] } }),
      run: baseRun({ flow_snapshot: { nodes: [{ id: 'review', execution_context: [
        { type: 'artifact_ref', node_id: 'final', scope: 'run', path: 'report.md', required: false },
      ] }] } }),
      changes: baseChanges({ git_changes: [], focus_file_path: null, run_scope_changes: runChanges(draft) }),
    });
    render(<HumanGatePanel runId="run-1" gateId="gate-1" />);
    expect(await screen.findByText('Some artifacts submitted for approval are unavailable.')).toBeInTheDocument();
    expect(fileList().queryByText(draft)).toBeNull();
    expect(screen.queryByTestId('editor')).toBeNull();
  });

  it('does not substitute optional notes for a deleted required report', async () => {
    mockGateApi({
      files,
      gate: baseGate({ payload: { execution_context_artifacts: [reference(notes, false), reference(final, true)] } }),
      changes: baseChanges({ git_changes: [], focus_file_path: null, run_scope_changes: [
        ...runChanges(notes), { path: final, status: 'deleted' },
      ] }),
    });
    await act(async () => { render(<HumanGatePanel runId="run-1" gateId="gate-1" />); });
    await screen.findByText('Some artifacts submitted for approval are unavailable.');
    expect(fileList().getByText(notes)).toBeInTheDocument();
    expect(screen.queryByTestId('editor')).toBeNull();
  });

  it('keeps the existing Run list and focus for project-only context', async () => {
    const state = mockGateApi({
      files,
      gate: baseGate({ payload: { execution_context_artifacts: [{ scope: 'project', path: '/workspace/main/report.md' }] } }),
      changes: baseChanges({ git_changes: [], focus_file_path: null, run_scope_changes: runChanges(draft, final) }),
    });
    await act(async () => { render(<HumanGatePanel runId="run-1" gateId="gate-1" />); });

    expect(await screen.findByTestId('editor')).toHaveValue('Draft');
    expect(state.calls.filter(([url]) => url.startsWith('/gates/gate-1/diff'))).toHaveLength(1);
    expect(fileList().getByText(final)).toBeInTheDocument();
    expect(fileList().queryByText('All Run artifacts')).toBeNull();
  });

  it.each([false, true])('ignores a Run-like project path in a legacy context (mixed=%s)', async (mixed) => {
    const projectPath = 'docs/fixtures/' + final;
    mockGateApi({
      files,
      gate: baseGate({ payload: { execution_context_artifacts: [
        { source_node_id: 'final', path: '/workspace/main/' + projectPath },
        ...(mixed ? [{ source_node_id: 'final', path: '/workspace/' + notes }] : []),
      ] } }),
      run: baseRun({ flow_snapshot: { nodes: [{ id: 'review', execution_context: [
        { type: 'artifact_ref', node_id: 'final', scope: 'project', path: projectPath, required: true },
        ...(mixed ? [{ type: 'artifact_ref', node_id: 'final', scope: 'run', path: 'notes.md', required: false }] : []),
      ] }] } }),
      changes: baseChanges({ git_changes: [], focus_file_path: null, run_scope_changes: runChanges(draft, final, notes) }),
    });
    render(<HumanGatePanel runId="run-1" gateId="gate-1" />);
    expect(await screen.findByTestId('editor')).toHaveValue(mixed ? 'Notes' : 'Draft');
    expect(!!fileList().queryByText('All Run artifacts')).toBe(mixed);
  });

  it.each(['', 'final'])('does not consume a Run declaration for a legacy project file from "%s"', async (producer) => {
    const projectPath = 'docs/fixtures/' + previous;
    mockGateApi({
      files,
      gate: baseGate({ payload: { execution_context_artifacts: [
        { source_node_id: producer, path: '/workspace/main/' + projectPath },
        { source_node_id: 'final', path: '/workspace/' + final },
      ] } }),
      run: baseRun({ flow_snapshot: { nodes: [{ id: 'review', execution_context: [
        { type: 'artifact_ref', node_id: producer || undefined, scope: 'project', path: projectPath, required: true },
        { type: 'artifact_ref', node_id: 'final', scope: 'run', path: 'report.md', required: true },
      ] }] } }),
      changes: baseChanges({ run_scope_changes: producer ? runChanges(previous, final) : runChanges(final) }),
    });
    render(<HumanGatePanel runId="run-1" gateId="gate-1" />);
    expect(await screen.findByTestId('editor')).toHaveValue('Ready for review');
    expect(fileList().queryByText(previous)).toBeNull();
    expect(fileList().queryByText('Some artifacts submitted for approval are unavailable.')).toBeNull();
  });
});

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
    await openGateMenuItem(/^End Takeover$/i);
    fireEvent.click(await screen.findByText('End and approve'));
    expect(await screen.findByText('End takeover and approve')).toBeInTheDocument();
    expect(screen.getByText('Push your commits to the branch below. We will fetch them, create an approval commit, and continue the flow.')).toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: 'Fetch changes and approve' }));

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
      gate: baseGate({
        status: 'takeover_in_progress',
        payload: { user_instructions: 'Review.', takeover_mode: 'ide', human_input_artifacts: [] },
      }),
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
    fireEvent.click(await screen.findByRole('button', { name: 'Fetch changes and approve' }));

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
      gate: baseGate({
        status: 'takeover_in_progress',
        payload: { user_instructions: 'Review.', takeover_mode: 'ide', human_input_artifacts: [] },
      }),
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
      gate: baseGate({
        status: 'takeover_in_progress',
        payload: { user_instructions: 'Review.', takeover_mode: 'ide', human_input_artifacts: [] },
      }),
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
    fireEvent.click(await screen.findByRole('button', { name: 'Fetch changes and approve' }));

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
      gate: baseGate({
        status: 'takeover_in_progress',
        payload: { user_instructions: 'Review.', takeover_mode: 'ide', human_input_artifacts: [] },
      }),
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
    fireEvent.click(await screen.findByText('Завершить и вернуться к проверке'));
    expect(await screen.findByText('Завершить редактирование и вернуться к проверке')).toBeInTheDocument();
    expect(screen.getByText('Гейт останется открытым')).toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: 'Завершить и вернуться к проверке' }));

    await waitFor(() => expect(confirmSpy).toHaveBeenCalledTimes(1));
    const confirmArgs = confirmSpy.mock.calls[0]?.[0] as {
      title: string;
      content: string;
      okText: string;
    };
    expect(confirmArgs.title).toBe('Новые удалённые коммиты не найдены');
    expect(confirmArgs.content).toBe(
      'В рабочей ветке нет новых удалённых коммитов с начала редактирования. Всё равно завершить и вернуться к проверке?',
    );
    expect(confirmArgs.okText).toBe('Всё равно завершить и вернуться к проверке');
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
    authState.user!.permissions = { run_list: true };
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
    authState.user!.permissions = {};
    rerender(<View />);
    expect(dropdown).not.toBeVisible();
    expect(screen.getByTestId('gate-rework-instruction')).not.toBeVisible();
    authState.user!.permissions = { run_list: true };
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
    const switchEl = await screen.findByRole('switch', { name: 'Changes handling policy' });
    expect(switchEl).toBeChecked();
    fireEvent.click(switchEl);
    expect(switchEl).not.toBeChecked();

    fireEvent.change(screen.getByTestId('gate-rework-instruction'), { target: { value: 'discard and redo' } });
    fireEvent.click(screen.getByTestId('gate-rework-confirm'));

    await waitFor(() => expect(state.rework).toBeTruthy());
    expect(state.rework?.keep_changes).toBe(false);
    // discard всегда шлёт session_policy new_session (сброс сессии), независимо от run mode.
    expect(state.rework?.session_policy).toBe('new_session');
  });

  it.each([
    { scenario: 'resumes an available session by default', available: true, chooseNew: false, expected: 'resume_previous_session' },
    { scenario: 'honors an explicit new session', available: true, chooseNew: true, expected: 'new_session' },
    { scenario: 'starts a new session when resume is unavailable', available: false, chooseNew: false, expected: 'new_session' },
  ])('approval rework in isolated attempts $scenario', async ({ available, chooseNew, expected }) => {
    const state = mockGateApi({
      run: baseRun({ ai_session_mode: 'isolated_attempt_sessions' }),
      review: reviewFixture({ rework_resume_available: available }),
    });
    render(<HumanGatePanel runId="run-1" gateId="gate-1" />);
    await screen.findByText('src/a.js');

    await openGateMenuItem(/^rework$/i);
    expect(await screen.findByText(available ? 'Resume Previous Session' : 'Start New Session')).toBeVisible();
    if (chooseNew) {
      fireEvent.mouseDown(screen.getByRole('combobox', { name: 'Coding agent session' }));
      fireEvent.click(await screen.findByText('Start New Session'));
    }
    if (!available) expect(screen.queryByRole('combobox')).not.toBeInTheDocument();

    fireEvent.change(screen.getByTestId('gate-rework-instruction'), { target: { value: 'please tweak' } });
    fireEvent.click(screen.getByTestId('gate-rework-confirm'));

    await waitFor(() => expect(state.rework).toMatchObject({ keep_changes: true, session_policy: expected }));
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
    fireEvent.click(screen.getByTestId('gate-rework-confirm'));

    await waitFor(() => expect(state.rework).toBeTruthy());
    expect(state.rework?.keep_changes).toBe(true);
    expect(state.rework?.session_policy).toBe('resume_previous_session');
  });
});


describe('HumanGatePanel optional role review', () => {
  beforeEach(async () => { await i18n.changeLanguage('en'); vi.mocked(apiRequest).mockReset(); });
  it.each(['approve', 'rework'] as const)('keeps direct %s and optionally starts one review in its own action panel', async (action) => {
    const review = reviewFixture({ rework_resume_available: true }); review.permissions.can_start_review = true;
    const state = mockGateApi({ review, run: baseRun({ ai_session_mode: 'isolated_attempt_sessions' }) });
    const onResolved = vi.fn();
    render(<HumanGatePanel runId="run-1" gateId="gate-1" onResolved={onResolved} />);
    await screen.findByText('src/a.js');
    if (action === 'approve') {
      // «Approve» — подменю: старт ревью выбирается вариантом, drawer подтверждается одной кнопкой Ok
      await openGateMenuItem('Approve');
      fireEvent.click(await screen.findByTestId('gate-approve-review-open'));
      fireEvent.click(screen.getByTestId('gate-approve-confirm'));
    } else {
      await openGateMenuItem('Rework');
      fireEvent.click(await screen.findByTestId('gate-rework-review-open'));
      fireEvent.change(screen.getByTestId('gate-rework-instruction'), { target: { value: 'fix' } });
      fireEvent.click(screen.getByTestId('gate-rework-confirm'));
    }
    fireEvent.click(screen.getByRole('button', { name: 'Participants' }));
    await screen.findByRole('img', { name: 'QA: Pending' });
    expect(onResolved).not.toHaveBeenCalled();
    const start = state.calls.find(([path]) => path.endsWith('/start-review'));
    const body = JSON.parse(String((start?.[1] as { body: string }).body));
    expect(body.initial_verdict).toBe(action.toUpperCase());
    if (action === 'rework') expect(body.rework.session_policy).toBe('resume_previous_session');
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
  mockGateApi({ gate: baseGate({
    status: 'takeover_in_progress',
    payload: { user_instructions: 'Review.', takeover_mode: 'ide', human_input_artifacts: [] },
  }),
    run: baseRun({ status: 'human_takeover' }),
    extra: { continueBehavior: () => ({ status: 'takeover_in_progress' }) } });
  const onResolved = vi.fn();
  render(<HumanGatePanel runId="run-1" gateId="gate-1" onResolved={onResolved} />);
  await openGateMenuItem(/^End Takeover$/i);
  fireEvent.click(await screen.findByText('End and approve'));
  fireEvent.click(await screen.findByRole('button', { name: 'Fetch changes and approve' }));
  await waitFor(() => expect(vi.mocked(apiRequest).mock.calls.some(([p]) => p.endsWith('/takeover/continue'))).toBe(true));
  await waitFor(() => expect(screen.queryByText('End takeover and approve')).toBeNull());
  expect(onResolved).not.toHaveBeenCalled();
});
});

describe('HumanGatePanel.characterization.test', () => {
// Стабы characterization-варианта ('monaco-editor'/'monaco-diff-editor', интерактивный
// textarea-редактор) — это дефолт харнесса; user выставляет beforeEach ниже.





// Monaco: default → editable textarea (эмулирует onChange артефакта); DiffEditor → div.


// Форма: isHumanForm → null (не форма, редактируем как обычный текст);
// validateHumanForm → null (валидна).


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
  // NB: без ручного document.body.innerHTML='' — как в rework-describe ниже: обнуление
  // innerHTML гонится с cleanup-эффектами antd-порталов (notification/Select) на unmount
  // и под нагрузкой роняет тесты «NotFoundError: node to be removed is not a child».
  // Глобальный cleanup() из test-setup.js (afterEach) размонтирует дерево корректно.
  afterEach(() => { vi.clearAllMocks(); });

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
    fireEvent.click(screen.getByRole('button', { name: 'Actions' }));
    fireEvent.click(await screen.findByRole('menuitem', { name: /submit input/i }));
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
    fireEvent.click(screen.getByRole('button', { name: 'Actions' }));
    fireEvent.click(await screen.findByRole('menuitem', { name: /submit input/i }));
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
});

describe('HumanGatePanel.rework.test', () => {
// Исходная фабрика файла давала стабы 'editor'/'diff-editor' (как в actions); user
// выставляет beforeEach ниже.
beforeEach(() => {
  monacoMock.Editor = ActionEditorStub;
  monacoMock.DiffEditor = ActionDiffStub;
});







const lastRework: { value?: unknown } = {};

function mockApprovalGate(): void {
  const run = {
    run_id: 'run-1', status: 'waiting_gate', ai_session_mode: 'shared_run_session',
    current_gate: {
      gate_id: 'gate-1', run_id: 'run-1', node_id: 'review', gate_kind: 'human_approval',
      status: 'awaiting_assignee_decision', assignee_role: 'PRODUCT_OWNER', resource_version: 2,
      payload: { user_instructions: 'Review.', human_input_artifacts: [] },
    },
  };
  const changes = {
    gate_id: 'gate-1', run_id: 'run-1', gate_kind: 'human_approval', status_label: 'Ready',
    git_changes: [{ path: 'src/a.js', status: 'modified', added: 1, removed: 0, is_binary: false }],
    git_summary: { files_changed: 1, added_lines: 1, removed_lines: 0, status_label: 'Ready' },
    focus_file_path: 'src/a.js', review_base_head_sha: 'b', review_head_sha: 'h',
  };
  vi.mocked(apiRequest).mockImplementation(async (path, opts) => {
    if (path === '/runtime/gates/gate-1/review-comments') return [];
    if (path === '/runtime/gates/gate-1/review') return reviewFixture();
      if (path === '/runs/run-1') return run;
    if (path === '/gates/gate-1/changes') return changes;
    if (path.startsWith('/gates/gate-1/diff')) return { original_content: 'x', modified_content: 'y', patch: 'p' };
    if (path === '/gates/gate-1/request-rework' && opts?.method === 'POST') {
      lastRework.value = JSON.parse(opts.body as string);
      return {};
    }
    throw new Error(`Unexpected: ${String(path)}`);
  });
}

describe('HumanGatePanel — rework requests (behavior to preserve)', () => {
  beforeEach(() => {
    authState.user = { roles: ['TEAM_MEMBER', 'PRODUCT_OWNER'] };
    vi.mocked(apiRequest).mockReset();
  });
  // NB: без ручного document.body.innerHTML='' — тут открывается antd Drawer (портал в body),
  // и обнуление innerHTML гонится с собственным cleanup-эффектом портала на unmount, вызывая
  // "NotFoundError: node to be removed is not a child of this node" в jsdom. Глобальный
  // cleanup() из test-setup.js (afterEach) уже размонтирует дерево корректно.
  afterEach(() => { vi.clearAllMocks(); lastRework.value = undefined; });

  it('Rework drawer шлёт request-rework с keep_changes и instruction', async () => {
    mockApprovalGate();
    render(<HumanGatePanel runId="run-1" gateId="gate-1" />);
    await screen.findByText('src/a.js');
    fireEvent.click(screen.getByRole('button', { name: 'Actions' }));
    fireEvent.click(await screen.findByRole('menuitem', { name: /^rework$/i }));
    const ta = await screen.findByTestId('gate-rework-instruction');
    fireEvent.change(ta, { target: { value: 'please fix imports' } });
    fireEvent.click(screen.getByTestId('gate-rework-confirm'));
    await waitFor(() => expect(lastRework.value).toBeTruthy());
    const rework = lastRework.value as { instruction: string; keep_changes: boolean; review_comments_included: boolean };
    expect(rework.instruction).toBe('please fix imports');
    expect(rework.keep_changes).toBe(true);
    expect(rework.review_comments_included).toBe(true);
  });
});
});

describe('NodeDetailPanel.copy.test', () => {
describe('NodeDetailPanel user request copy', () => {
  // NB: document.body.innerHTML='' убран — гонка с antd notification-порталом
  // (rc-notification Wrapper) давала NotFoundError под нагрузкой; глобальный
  // cleanup() из test-setup.js размонтирует корректно.
  afterEach(() => {
    vi.restoreAllMocks();
    vi.clearAllMocks();
  });

  it('keeps publication in Run Console but allows Flow Debug to hide it', () => {
    const run = { status: 'running', feature_request: 'Debug the draft' };
    const view = render(<NodeDetailPanel nodeModel={null} runId="run-1" run={run} />);
    expect(screen.getByRole('tab', { name: 'Publish' })).toBeInTheDocument();
    view.rerender(<NodeDetailPanel nodeModel={null} runId="run-1" run={run} showPublicationTab={false} />);
    expect(screen.queryByRole('tab', { name: 'Publish' })).not.toBeInTheDocument();
  });

  it('falls back to execCommand when Clipboard API is unavailable', async () => {
    Object.defineProperty(navigator, 'clipboard', { configurable: true, value: undefined });
    const execCommand = vi.fn().mockReturnValue(true);
    Object.defineProperty(document, 'execCommand', { configurable: true, value: execCommand });

    render(
      <NodeDetailPanel
        nodeModel={null}
        runId="run-1"
        run={{
          status: 'running',
          feature_request: 'Ship the fallback copy path',
        }}
      />,
    );

    fireEvent.click(screen.getByRole('button', { name: 'Copy full user request' }));

    await waitFor(
      () => expect(mocks.messageSuccess).toHaveBeenCalledWith('User request copied'),
      { timeout: 500 },
    );
    expect(execCommand).toHaveBeenCalledWith('copy');
    expect(mocks.messageErrorFrom).not.toHaveBeenCalled();
  });

  it('errors when neither Clipboard API nor execCommand can copy', async () => {
    Object.defineProperty(navigator, 'clipboard', { configurable: true, value: undefined });
    const execCommand = vi.fn().mockReturnValue(false);
    Object.defineProperty(document, 'execCommand', { configurable: true, value: execCommand });

    render(
      <NodeDetailPanel
        nodeModel={null}
        runId="run-1"
        run={{
          status: 'running',
          feature_request: 'Ship the fallback copy path',
        }}
      />,
    );

    fireEvent.click(screen.getByRole('button', { name: 'Copy full user request' }));

    await waitFor(
      () => expect(mocks.messageErrorFrom).toHaveBeenCalledWith(
        expect.objectContaining({ message: 'Clipboard API is unavailable' }),
        'Failed to copy user request',
      ),
      { timeout: 500 },
    );
    expect(mocks.messageSuccess).not.toHaveBeenCalled();
  });
});
});

describe('NodeDetailPanel external gate summary', () => {
  it('shows the complete step summary JSON for the selected execution', () => {
    const summary = {
      step_id: 'external-gate',
      status: 'done',
      route: 'on_rework',
      actions: ['3 tests failed'],
      reason: { code: 'JENKINS_TEST_FAILURE', tests: { failed: 3 } },
      provider_extra: { verdict: 'retry' },
    };

    render(
      <NodeDetailPanel
        nodeModel={{ id: 'external-gate', nodeKind: 'external_gate' }}
        nodeExecution={{
          node_execution_id: 'selected-attempt',
          node_id: 'external-gate',
          attempt_no: 2,
          status: 'succeeded',
          step_summary_json: JSON.stringify(summary),
        }}
        runId="run-1"
        activeTabKey="summary"
      />,
    );

    expect(screen.getByTestId('monaco-editor')).toHaveValue(JSON.stringify(summary, null, 2));
    expect(screen.queryByTestId('external-gate-summary')).not.toBeInTheDocument();
  });

  it('shows an external gate summary without adapter reason', () => {
    const summary = { step_id: 'external-gate', route: 'on_timeout' };
    render(
      <NodeDetailPanel
        nodeModel={{ id: 'external-gate', nodeKind: 'external_gate' }}
        nodeExecution={{ node_execution_id: 'attempt-1', step_summary_json: JSON.stringify(summary) }}
        activeTabKey="summary"
      />,
    );

    expect(screen.getByTestId('monaco-editor')).toHaveValue(JSON.stringify(summary, null, 2));
  });

  it('shows raw content with a warning when an external gate summary is invalid JSON', () => {
    render(
      <NodeDetailPanel
        nodeModel={{ id: 'external-gate', nodeKind: 'external_gate' }}
        nodeExecution={{ node_execution_id: 'attempt-1', step_summary_json: '{broken' }}
        activeTabKey="summary"
      />,
    );

    expect(screen.getByText('Summary is not valid JSON. Showing raw content.')).toBeInTheDocument();
    expect(screen.getByTestId('monaco-editor')).toHaveValue('{broken');
  });

  it('shows an unavailable message when an external gate has no summary', () => {
    render(
      <NodeDetailPanel
        nodeModel={{ id: 'external-gate', nodeKind: 'external_gate' }}
        nodeExecution={{ node_execution_id: 'attempt-1', step_summary_json: null }}
        activeTabKey="summary"
      />,
    );

    expect(screen.getByText('Step summary is not available for this execution.')).toBeInTheDocument();
    expect(screen.queryByTestId('monaco-editor')).not.toBeInTheDocument();
  });

  it('does not duplicate the adapter response as a standalone Info card', () => {
    render(
      <NodeDetailPanel
        nodeModel={{ id: 'external-gate', nodeKind: 'external_gate' }}
        nodeExecution={{
          node_execution_id: 'attempt-1',
          node_id: 'external-gate',
          attempt_no: 1,
          status: 'succeeded',
          step_summary_json: JSON.stringify({ reason: { code: 'ADAPTER_RESULT' } }),
        }}
        runId="run-1"
        activeTabKey="info"
      />,
    );

    expect(screen.queryByTestId('external-gate-summary')).not.toBeInTheDocument();
  });

  it('keeps parsed test counts in the external gate Info rows', async () => {
    vi.mocked(apiRequest).mockImplementation(async (path) => {
      if (path === '/runs/run-1/external-gates?nodeExecutionId=attempt-1') {
        return [{
          id: 'gate-execution-1', node_id: 'external-gate', adapter_id: 'jenkins@test',
          provider_type: 'jenkins', completion_mode: 'polling', status: 'resolved',
          deadline_at: '2026-10-30T12:00:00Z', external_phase: null, external_locator: null,
          poll_count: 1, route: 'on_rework', error_code: null,
          step_summary: { reason: { tests: { passed: 125, failed: 3, skipped: 2 } } },
        }];
      }
      if (path === '/external-gates/executions/gate-execution-1/exchanges') return [];
      throw new Error(`Unexpected API path: ${String(path)}`);
    });

    render(
      <NodeDetailPanel
        nodeModel={{ id: 'external-gate', nodeKind: 'external_gate' }}
        nodeExecution={{ node_execution_id: 'attempt-1', node_id: 'external-gate', attempt_no: 1 }}
        runId="run-1"
        activeTabKey="info"
      />,
    );

    expect(await screen.findByText('passed: 125')).toBeInTheDocument();
    expect(screen.getByText('failed: 3')).toBeInTheDocument();
    expect(screen.getByText('skipped: 2')).toBeInTheDocument();
    expect(screen.queryByTestId('external-gate-summary')).not.toBeInTheDocument();
  });

  it('requests external gate data for the selected node execution', async () => {
    vi.mocked(apiRequest).mockImplementation(async (path) => {
      if (String(path).startsWith('/runs/run-1/external-gates')) return [];
      throw new Error(`Unexpected API path: ${String(path)}`);
    });

    render(
      <NodeDetailPanel
        nodeModel={{ id: 'external-gate', nodeKind: 'external_gate' }}
        nodeExecution={{ node_execution_id: 'attempt-2', attempt_no: 2 }}
        runId="run-1"
        activeTabKey="info"
      />,
    );

    await waitFor(() => expect(apiRequest).toHaveBeenCalled());
    expect(apiRequest).toHaveBeenCalledWith(
      '/runs/run-1/external-gates?nodeExecutionId=attempt-2',
      { signal: expect.any(AbortSignal) },
    );
  });

  it('hides the previous attempt while a newly selected gate is loading', async () => {
    vi.mocked(apiRequest).mockImplementation(async (path) => {
      if (path === '/runs/run-1/external-gates?nodeExecutionId=attempt-1') {
        return [{
          id: 'gate-execution-1', node_id: 'external-gate', adapter_id: 'jenkins@test',
          provider_type: 'jenkins', completion_mode: 'polling', status: 'resolved',
          deadline_at: '2026-10-30T12:00:00Z', external_phase: null, external_locator: null,
          poll_count: 1, route: 'on_success', error_code: null,
        }];
      }
      if (path === '/runs/run-1/external-gates?nodeExecutionId=attempt-2') {
        return new Promise(() => {});
      }
      if (path === '/external-gates/executions/gate-execution-1/exchanges') return [];
      throw new Error(`Unexpected API path: ${String(path)}`);
    });
    const nodeModel = { id: 'external-gate', nodeKind: 'external_gate' };
    const { rerender } = render(
      <NodeDetailPanel nodeModel={nodeModel}
        nodeExecution={{ node_execution_id: 'attempt-1', attempt_no: 1 }}
        runId="run-1" activeTabKey="info" />,
    );
    await screen.findByTestId('external-gate-panel');

    rerender(
      <NodeDetailPanel nodeModel={nodeModel}
        nodeExecution={{ node_execution_id: 'attempt-2', attempt_no: 2 }}
        runId="run-1" activeTabKey="info" />,
    );

    expect(screen.queryByTestId('external-gate-panel')).not.toBeInTheDocument();
  });
});

describe('ExternalGatePanel exchange responses', () => {
  it('reads the final gate status and exchanges after the run becomes inactive', async () => {
    let status = 'polling';
    vi.mocked(apiRequest).mockImplementation(async (path) => {
      if (path === '/runs/run-1/external-gates?nodeExecutionId=attempt-2') {
        return [{ id: 'gate-execution-2', adapter_id: 'jenkins@test', provider_type: 'jenkins', completion_mode: 'polling',
          status, deadline_at: '2026-10-30T12:00:00Z', poll_count: 1 }];
      }
      if (path === '/external-gates/executions/gate-execution-2/exchanges') {
        return status === 'resolved' ? [{ id: 'exchange-1', sequence_no: 1, direction: 'INBOUND',
          exchange_type: 'CALLBACK', observation: 'ACCEPTED', request_url: 'https://example.test/callback', created_at: '2026-10-30T11:00:00Z' }] : [];
      }
      throw new Error(`Unexpected API path: ${String(path)}`);
    });
    const { rerender } = render(<App><ExternalGatePanel runId="run-1" nodeExecutionId="attempt-2" active /></App>);
    await screen.findByText('jenkins@test');
    status = 'resolved';
    rerender(<App><ExternalGatePanel runId="run-1" nodeExecutionId="attempt-2" active={false} /></App>);
    await screen.findByText('resolved');
    await screen.findByText('ACCEPTED');
  });

  it('opens the stored response from its exchange row in a modal', async () => {
    const rawResponse = '{"ok":true,"nested":{"count":2}}';
    vi.mocked(apiRequest).mockImplementation(async (path) => {
      if (path === '/runs/run-1/external-gates?nodeExecutionId=attempt-2') {
        return [{
          id: 'gate-execution-2', node_id: 'external-gate', adapter_id: 'jenkins@test',
          provider_type: 'jenkins', completion_mode: 'polling', status: 'resolved',
          deadline_at: '2026-10-30T12:00:00Z', external_phase: null, external_locator: null,
          poll_count: 1, route: 'on_success', error_code: null,
        }];
      }
      if (path === '/external-gates/executions/gate-execution-2/exchanges') {
        return [
          {
            id: 'exchange-1', sequence_no: 1, direction: 'OUTBOUND',
            exchange_type: 'EVIDENCE_CONSOLE', duplicate_count: 0,
            request_method: 'GET', request_url: 'https://jenkins.example/job/1/console',
            request_body: 'stored request body', response_code: 200,
            response_body: rawResponse, observation: 'TERMINAL',
            error_code: null, duration_ms: 10, created_at: '2026-10-30T11:00:00Z',
          },
          {
            id: 'exchange-2', sequence_no: 2, direction: 'INBOUND',
            exchange_type: 'CALLBACK', duplicate_count: 0,
            request_method: 'POST', request_url: 'https://hgsdlc.example/callback',
            request_body: 'callback request', response_code: null,
            response_body: null, observation: 'ACCEPTED',
            error_code: null, duration_ms: null, created_at: '2026-10-30T11:01:00Z',
          },
        ];
      }
      throw new Error(`Unexpected API path: ${String(path)}`);
    });

    render(<App><ExternalGatePanel runId="run-1" nodeExecutionId="attempt-2" active={false} /></App>);

    await screen.findByText('CALLBACK');
    const shortenedType = screen.getByText('EVIDENCE_...');
    expect(shortenedType).toHaveAttribute('title', 'EVIDENCE_CONSOLE');
    expect(screen.getAllByRole('button', { name: 'Show response' })).toHaveLength(1);
    expect(screen.queryByText(rawResponse)).not.toBeInTheDocument();
    expect(screen.queryByText('stored request body')).not.toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: 'Show response' }));
    const dialog = screen.getByRole('dialog');
    expect(dialog.querySelector('pre.code-block')?.textContent).toBe('{\n  "ok": true,\n  "nested": {\n    "count": 2\n  }\n}');
    const responseCopyButton = within(dialog).getByRole('button', { name: 'Copy stored response body' });
    expect(responseCopyButton.closest('.external-gate-body-viewer')).toBeInTheDocument();
    expect(responseCopyButton.querySelector('.anticon-copy')).toBeInTheDocument();
    expect(dialog.querySelector('.ant-modal-footer')).not.toContainElement(responseCopyButton);

    const clipboardDescriptor = Object.getOwnPropertyDescriptor(navigator, 'clipboard');
    const writeText = vi.fn().mockResolvedValue(undefined);
    Object.defineProperty(navigator, 'clipboard', {
      configurable: true,
      value: { writeText },
    });
    try {
      fireEvent.click(within(dialog).getByRole('button', { name: 'Copy stored response body' }));
      await waitFor(() => expect(writeText).toHaveBeenCalledWith(rawResponse));
    } finally {
      if (clipboardDescriptor) {
        Object.defineProperty(navigator, 'clipboard', clipboardDescriptor);
      } else {
        Reflect.deleteProperty(navigator, 'clipboard');
      }
    }
    fireEvent.click(within(dialog).getByText('Close'));
    await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument());

    fireEvent.click(within(screen.getByRole('row', { name: /EVIDENCE_\.\.\./ })).getByRole('button', { name: 'Show request' }));
    const requestDialog = screen.getByRole('dialog');
    expect(within(requestDialog).getByText('stored request body')).toBeInTheDocument();
    expect(within(requestDialog).queryByText(rawResponse)).not.toBeInTheDocument();
    expect(within(requestDialog).getByRole('button', { name: 'Copy stored request body' }).closest('.external-gate-body-viewer')).toBeInTheDocument();
  });
});

describe('NodeLogViewer.test', () => {
// Машерина фейкового редактора (event/fakeEditor/MockEditor/editor/logs) — в харнессе файла.

let frames: Map<number, FrameRequestCallback>;
let nextFrame: number;
function flushFrame() {
  act(() => {
    const callbacks = [...frames.values()];
    frames.clear();
    callbacks.forEach(callback => callback(0));
  });
}
const props = { runId: 'run-1', nodeExecutionId: 'attempt-1', monacoTheme: 'vs' };

beforeEach(() => {
  monacoMock.Editor = MockEditor as unknown as ComponentType<MonacoStubProps>;
  Object.assign(logs, { stdout: 'initial '.repeat(100), stderr: '', running: true, ready: true });
  frames = new Map();
  nextFrame = 0;
  vi.stubGlobal('requestAnimationFrame', (callback: FrameRequestCallback) => { frames.set(++nextFrame, callback); return nextFrame; });
  vi.stubGlobal('cancelAnimationFrame', (id: number) => frames.delete(id));
});
afterEach(() => { vi.unstubAllGlobals(); vi.useRealTimers(); });

describe('NodeLogViewer following', () => {
  it.each(['run', 'node', 'source'] as const)('cancels a pending tooltip when the %s changes', async boundary => {
    vi.useFakeTimers({ toFake: ['setTimeout', 'clearTimeout'] });
    logs.stderr = 'stderr '.repeat(100);
    const view = render(<NodeLogViewer {...props} />);
    flushFrame();
    act(() => editor.setScrollTop(80));
    const target = screen.getByRole('button', { name: 'Jump to end of log' });
    fireEvent.mouseEnter(target);
    await act(async () => { await vi.advanceTimersByTimeAsync(1500); });
    if (boundary === 'source') fireEvent.click(screen.getByText('Stderr'));
    else view.rerender(<NodeLogViewer {...props} {...(boundary === 'run' ? { runId: 'run-2' } : { nodeExecutionId: 'attempt-2' })} />);
    flushFrame();
    act(() => editor.setScrollTop(80));
    expect(screen.getByRole('button', { name: 'Jump to end of log' })).not.toBe(target);
    await act(async () => { await vi.advanceTimersByTimeAsync(3000); });
    expect(screen.queryByRole('tooltip')).not.toBeInTheDocument();
  });

  it.each([1, 5, 20, 21])('pauses on the first upward movement of %i pixels', (distance) => {
    render(<NodeLogViewer {...props} />);
    flushFrame();
    const position = editor.getScrollTop() - distance;
    act(() => editor.setScrollTop(position));
    flushFrame();
    expect(editor.getScrollTop()).toBe(position);
    expect(screen.getByRole('button', { name: 'Jump to end of log' })).toBeVisible();
  });

  it('keeps successive small upward movements within the end region', () => {
    render(<NodeLogViewer {...props} />);
    flushFrame();
    const bottom = editor.getScrollTop();
    for (const distance of [1, 3, 5]) {
      act(() => editor.setScrollTop(bottom - distance));
      flushFrame();
      expect(editor.getScrollTop()).toBe(bottom - distance);
      expect(screen.getByRole('button', { name: 'Jump to end of log' })).toBeVisible();
    }
  });

  it('resumes only at the actual end without snapping on downward movement', () => {
    render(<NodeLogViewer {...props} />);
    flushFrame();
    const bottom = editor.getScrollTop();
    act(() => editor.setScrollTop(bottom - 100));
    act(() => editor.setScrollTop(bottom - 50));
    flushFrame();
    expect(editor.getScrollTop()).toBe(bottom - 50);
    expect(screen.getByRole('button', { name: 'Jump to end of log' })).toBeVisible();
    act(() => editor.setScrollTop(bottom - 20));
    flushFrame();
    expect(editor.getScrollTop()).toBe(bottom - 20);
    expect(screen.getByRole('button', { name: 'Jump to end of log' })).toBeVisible();
    act(() => editor.setScrollTop(bottom - 5));
    act(() => editor.scrollHorizontally());
    flushFrame();
    expect(editor.getScrollTop()).toBe(bottom - 5);
    expect(screen.getByRole('button', { name: 'Jump to end of log' })).toBeVisible();
    act(() => editor.setScrollTop(bottom - 4));
    flushFrame();
    expect(editor.getScrollTop()).toBe(bottom - 4);
    expect(screen.getByRole('button', { name: 'Jump to end of log' })).toBeVisible();
    act(() => editor.setScrollTop(bottom));
    flushFrame();
    expect(editor.getScrollTop()).toBe(bottom);
    expect(screen.queryByRole('button', { name: 'Jump to end of log' })).not.toBeInTheDocument();
  });

  it('cancels pending following on a tiny upward step and preserves history through updates', () => {
    const view = render(<NodeLogViewer {...props} />);
    flushFrame();
    const position = editor.getScrollTop() - 1;
    act(() => editor.grow(1));
    expect(frames.size).toBe(1);
    act(() => { editor.setScrollTop(position); editor.select(42); });
    expect(frames.size).toBe(0);
    flushFrame();
    for (let i = 0; i < 2; i++) {
      logs.stdout += 'more '.repeat(100);
      view.rerender(<NodeLogViewer {...props} />);
      flushFrame();
      expect(editor.getScrollTop()).toBe(position);
      expect(editor.selection()).toBe(42);
      expect(screen.getByRole('button', { name: 'Jump to end of log' })).toBeVisible();
    }
  });

  it('recognizes an upward step after restoring history without a scroll notification', () => {
    const view = render(<NodeLogViewer {...props} />);
    flushFrame();
    const position = editor.getScrollTop() - 5;
    act(() => editor.setScrollTop(position));
    vi.spyOn(editor, 'restoreViewState').mockImplementation(state => {
      editor.select(state.selection);
      editor.setScrollTop(state.top, false);
    });
    logs.stdout += 'a';
    view.rerender(<NodeLogViewer {...props} />);
    act(() => editor.setScrollTop(position - 1));
    flushFrame();
    expect(editor.getScrollTop()).toBe(position - 1);
    expect(screen.getByRole('button', { name: 'Jump to end of log' })).toBeVisible();
  });

  it.each(['update', 'resize', 'identity', 'source', 'remount', 'button'] as const)(
    'recognizes the first small upward step after %s', async (boundary) => {
      const view = render(<NodeLogViewer {...props} />);
      flushFrame();
      if (boundary === 'update') {
        logs.stdout += 'more'.repeat(100);
        view.rerender(<NodeLogViewer {...props} />);
      } else if (boundary === 'resize') {
        await act(async () => { editor.resize(150); });
      } else if (boundary === 'identity') {
        view.rerender(<NodeLogViewer {...props} nodeExecutionId="attempt-2" />);
      } else if (boundary === 'source') {
        logs.stderr = 'error '.repeat(200);
        view.rerender(<NodeLogViewer {...props} />);
        fireEvent.click(screen.getByText('Stderr'));
      } else if (boundary === 'remount') {
        logs.ready = false;
        view.rerender(<NodeLogViewer {...props} />);
        logs.ready = true;
        view.rerender(<NodeLogViewer {...props} />);
      } else {
        act(() => editor.setScrollTop(80));
        fireEvent.click(screen.getByRole('button', { name: 'Jump to end of log' }));
      }
      flushFrame();
      expect(screen.queryByRole('button', { name: 'Jump to end of log' })).not.toBeInTheDocument();
      const position = editor.getScrollTop() - 1;
      act(() => editor.setScrollTop(position));
      flushFrame();
      expect(editor.getScrollTop()).toBe(position);
      expect(screen.getByRole('button', { name: 'Jump to end of log' })).toBeVisible();
    },
  );

  it('opens at the bottom and follows large chunks including final output', () => {
    const view = render(<NodeLogViewer {...props} />);
    flushFrame();
    expect(editor.getScrollTop()).toBe(editor.getScrollHeight() - 200);
    for (let i = 0; i < 3; i++) {
      logs.stdout += 'chunk '.repeat(500);
      logs.running = i < 2;
      view.rerender(<NodeLogViewer {...props} />);
      flushFrame();
      expect(editor.getScrollTop()).toBe(editor.getScrollHeight() - 200);
    }
  });

  it('preserves reading position and selection across readonly model resets', () => {
    const view = render(<NodeLogViewer {...props} />);
    flushFrame();
    act(() => { editor.setScrollTop(120); editor.select(42); });
    logs.stdout += 'more '.repeat(500);
    view.rerender(<NodeLogViewer {...props} />);
    flushFrame();
    expect(editor.getScrollTop()).toBe(120);
    expect(editor.selection()).toBe(42);
  });

  it('cancels a pending tail movement when the user scrolls up', () => {
    const view = render(<NodeLogViewer {...props} />);
    flushFrame();
    logs.stdout += 'more'.repeat(300);
    view.rerender(<NodeLogViewer {...props} />);
    act(() => editor.setScrollTop(120));
    flushFrame();
    expect(editor.getScrollTop()).toBe(120);
    expect(screen.getByRole('button', { name: 'Jump to end of log' })).toBeVisible();
  });

  it('resumes with the button and by manually returning to the bottom', () => {
    const view = render(<NodeLogViewer {...props} />);
    flushFrame();
    act(() => editor.setScrollTop(80));
    fireEvent.click(screen.getByRole('button', { name: 'Jump to end of log' }));
    flushFrame();
    expect(editor.getScrollTop()).toBe(editor.getScrollHeight() - 200);
    act(() => { editor.setScrollTop(80); editor.setScrollTop(editor.getScrollHeight()); });
    logs.stdout += 'more'.repeat(100);
    view.rerender(<NodeLogViewer {...props} />);
    flushFrame();
    expect(editor.getScrollTop()).toBe(editor.getScrollHeight() - 200);
    expect(screen.queryByRole('button', { name: 'Jump to end of log' })).not.toBeInTheDocument();
  });

  it('corrects after late wrapping and resize, but leaves paused history alone', () => {
    render(<NodeLogViewer {...props} />);
    flushFrame();
    act(() => { editor.grow(500); editor.resize(100); });
    flushFrame();
    expect(editor.getScrollTop()).toBe(editor.getScrollHeight() - 100);
    act(() => { editor.setScrollTop(80); editor.resize(150); editor.grow(100); });
    flushFrame();
    expect(editor.getScrollTop()).toBe(80);
  });

  it('waits for a hidden editor to become visible', () => {
    render(<NodeLogViewer {...props} />);
    act(() => editor.resize(0, 0));
    flushFrame();
    expect(editor.getScrollTop()).toBe(0);
    act(() => editor.resize(200, 400));
    flushFrame();
    expect(editor.getScrollTop()).toBe(editor.getScrollHeight() - 200);
  });

  it('does not resume paused following when a taller viewport clamps to the bottom', () => {
    const view = render(<NodeLogViewer {...props} />);
    flushFrame();
    act(() => editor.setScrollTop(editor.getScrollHeight() - 300));
    act(() => editor.resize(400));
    flushFrame();
    expect(screen.queryByRole('button', { name: 'Jump to end of log' })).not.toBeInTheDocument();
    const position = editor.getScrollTop();
    logs.stdout += 'new '.repeat(500);
    view.rerender(<NodeLogViewer {...props} />);
    flushFrame();
    expect(editor.getScrollTop()).toBe(position);
    expect(screen.getByRole('button', { name: 'Jump to end of log' })).toBeVisible();
  });

  it('opens a completed log at its end then scrolls freely without snapping or following resize', () => {
    logs.running = false;
    const view = render(<NodeLogViewer {...props} />);
    flushFrame();
    const bottom = editor.getScrollTop();
    expect(bottom).toBe(editor.getScrollHeight() - 200);
    act(() => editor.setScrollTop(bottom - 40));
    act(() => editor.setScrollTop(bottom - 20));
    flushFrame();
    expect(editor.getScrollTop()).toBe(bottom - 20);
    expect(screen.getByRole('button', { name: 'Jump to end of log' })).toBeVisible();
    act(() => editor.setScrollTop(bottom));
    flushFrame();
    expect(screen.queryByRole('button', { name: 'Jump to end of log' })).not.toBeInTheDocument();
    act(() => editor.resize(150));
    flushFrame();
    expect(editor.getScrollTop()).toBe(bottom);
    const jump = screen.getByRole('button', { name: 'Jump to end of log' });
    expect(jump).toHaveTextContent('');
    fireEvent.click(jump);
    flushFrame();
    expect(editor.focus).toHaveBeenCalledOnce();
    expect(editor.getScrollTop()).toBe(editor.getScrollHeight() - 150);
    expect(screen.queryByRole('button', { name: 'Jump to end of log' })).not.toBeInTheDocument();
    expect(view.container.querySelector('.node-detail-log-controls')).toBeNull();
  });

  it('ports source controls to the tab header and cleans them up on unmount', () => {
    logs.stderr = 'error '.repeat(100);
    const host = document.createElement('div');
    document.body.appendChild(host);
    const view = render(<NodeLogViewer {...props} controlsContainer={host} />);
    flushFrame();
    expect(host.textContent).toContain('Stderr');
    expect(view.container.querySelector('.node-detail-log-controls')).toBeNull();
    act(() => editor.setScrollTop(100));
    const jump = screen.getByRole('button', { name: 'Jump to end of log' });
    expect(view.container.querySelector('.node-detail-log-editor')).toContainElement(jump);
    view.unmount();
    expect(host).toBeEmptyDOMElement();
    host.remove();
  });

  it('recognizes the first manual scroll after a resize that did not move the viewport', async () => {
    render(<NodeLogViewer {...props} />);
    flushFrame();
    act(() => editor.setScrollTop(120));
    await act(async () => { editor.resize(100); });
    act(() => editor.setScrollTop(editor.getScrollHeight()));
    flushFrame();
    expect(screen.queryByRole('button', { name: 'Jump to end of log' })).not.toBeInTheDocument();
    act(() => editor.grow(300));
    flushFrame();
    expect(editor.getScrollTop()).toBe(editor.getScrollHeight() - 100);
  });

  it('opens loaded content when Monaco mounts late', () => {
    logs.ready = false;
    const view = render(<NodeLogViewer {...props} />);
    logs.ready = true;
    view.rerender(<NodeLogViewer {...props} />);
    flushFrame();
    expect(editor.getScrollTop()).toBe(editor.getScrollHeight() - 200);
  });

  it('resets following for a different attempt or run', () => {
    const view = render(<NodeLogViewer {...props} />);
    flushFrame();
    act(() => editor.setScrollTop(80));
    view.rerender(<NodeLogViewer {...props} nodeExecutionId="attempt-2" />);
    flushFrame();
    expect(editor.getScrollTop()).toBe(editor.getScrollHeight() - 200);
    act(() => editor.setScrollTop(80));
    view.rerender(<NodeLogViewer {...props} runId="run-2" />);
    flushFrame();
    expect(editor.getScrollTop()).toBe(editor.getScrollHeight() - 200);
  });

  it('opens each source at the end and ignores updates to the inactive source', () => {
    logs.stderr = 'stderr '.repeat(100);
    const view = render(<NodeLogViewer {...props} />);
    flushFrame();
    act(() => editor.setScrollTop(80));
    logs.stderr += 'inactive '.repeat(100);
    view.rerender(<NodeLogViewer {...props} />);
    flushFrame();
    expect(editor.getScrollTop()).toBe(80);
    fireEvent.click(screen.getByText('Stderr'));
    flushFrame();
    expect(editor.getScrollTop()).toBe(editor.getScrollHeight() - 200);
    expect(screen.getByTestId('monaco-value')).toHaveTextContent('stderr');
  });

  it('cleans up subscriptions and scheduled movement in StrictMode', () => {
    const view = render(<StrictMode><NodeLogViewer {...props} /></StrictMode>);
    flushFrame();
    expect(editor.getScrollTop()).toBe(editor.getScrollHeight() - 200);
    act(() => editor.grow(200));
    view.unmount();
    expect(frames.size).toBe(0);
    expect(editor.listenerCount()).toBe(0);
  });
});
});

describe('NodeLogJumpControl.test', () => {
const label = 'Jump to end of log';
const props = { visible: true, scrollbarWidth: 14, label, onJump: vi.fn(), onFocusEditor: vi.fn() };
const button = () => screen.getByRole('button', { name: label });
const advance = async (ms: number) => { await act(async () => { await vi.advanceTimersByTimeAsync(ms); }); };

beforeEach(() => { vi.useFakeTimers(); vi.clearAllMocks(); });
afterEach(() => { vi.clearAllTimers(); vi.useRealTimers(); });

describe('NodeLogJumpControl', () => {
  it('waits two seconds and restarts the delay after leaving', async () => {
    render(<NodeLogJumpControl {...props} />);
    fireEvent.mouseEnter(button());
    await advance(1999);
    expect(screen.queryByRole('tooltip')).not.toBeInTheDocument();
    fireEvent.mouseLeave(button());
    await advance(2000);
    expect(screen.queryByRole('tooltip')).not.toBeInTheDocument();
    fireEvent.mouseEnter(button());
    await advance(1999);
    expect(screen.queryByRole('tooltip')).not.toBeInTheDocument();
    await advance(1);
    expect(screen.getByRole('tooltip')).toHaveTextContent(label);
  });

  it('retains the element but excludes hidden controls from interaction and restores editor focus', () => {
    const view = render(<NodeLogJumpControl {...props} />);
    const target = button();
    target.focus();
    expect(target.tabIndex).toBe(0);
    view.rerender(<NodeLogJumpControl {...props} visible={false} />);
    expect(target).toBeInTheDocument();
    expect(target).toHaveAttribute('aria-hidden', 'true');
    expect(target).toHaveAttribute('aria-disabled', 'true');
    expect(target.tabIndex).toBe(-1);
    fireEvent.click(target);
    expect(props.onJump).not.toHaveBeenCalled();
    expect(props.onFocusEditor).toHaveBeenCalledOnce();
    view.rerender(<NodeLogJumpControl {...props} />);
    expect(button()).toBe(target);
    fireEvent.click(target);
    expect(props.onJump).toHaveBeenCalledOnce();
  });

  it.each(['hide', 'identity', 'unmount', 'activation'] as const)('cancels pending hover on %s', async boundary => {
    const view = render(<NodeLogJumpControl key="log-1" {...props} />);
    fireEvent.mouseEnter(button());
    await advance(1500);
    if (boundary === 'hide') {
      view.rerender(<NodeLogJumpControl key="log-1" {...props} visible={false} />);
      view.rerender(<NodeLogJumpControl key="log-1" {...props} />);
    } else if (boundary === 'identity') {
      view.rerender(<NodeLogJumpControl key="log-2" {...props} />);
    } else if (boundary === 'unmount') view.unmount();
    else fireEvent.click(button());
    await advance(3000);
    expect(screen.queryByRole('tooltip')).not.toBeInTheDocument();
    expect(props.onFocusEditor).not.toHaveBeenCalled();
  });

  it('keeps an open tooltip hoverable and Escape dismisses it until a new hover', async () => {
    render(<NodeLogJumpControl {...props} />);
    fireEvent.mouseEnter(button());
    await advance(2200);
    const tooltip = screen.getByRole('tooltip');
    fireEvent.mouseLeave(button());
    fireEvent.mouseEnter(tooltip);
    await advance(300);
    expect(screen.getByRole('tooltip')).toBeVisible();
    fireEvent.keyDown(document, { key: 'Escape' });
    await advance(3000);
    expect(screen.queryByRole('tooltip')).not.toBeInTheDocument();
    fireEvent.mouseLeave(tooltip);
    fireEvent.mouseEnter(button());
    await advance(2200);
    await advance(1100);
    expect(screen.getByRole('tooltip')).toBeVisible();
    fireEvent.keyDown(document, { key: 'Escape' });
    // Escape while still over the button must not rearm a duplicate enter.
    fireEvent.mouseEnter(button());
    await advance(3000);
    expect(screen.queryByRole('tooltip')).not.toBeInTheDocument();
    fireEvent.mouseLeave(button());
    fireEvent.mouseEnter(button());
    await advance(2200);
    await advance(1100); // Flush the tooltip's post-render alignment/motion work.
    expect(screen.getByRole('tooltip')).toBeVisible();
  });
});
});

describe('NodeExecDuration.test', () => {
// Минимальный объект exec, удовлетворяющий контракту NodeExecDuration (доступ через optional chain).
// NodeExecutionLike.started_at — string|undefined (не null), но в рантайме null тоже валиден.
type ExecLike = {
  status?: string;
  started_at?: string;
  finished_at?: string;
};

describe('NodeExecDuration', () => {
  beforeEach(() => {
    vi.useFakeTimers();
    // Зафиксируем «сейчас», чтобы длительность была детерминирована.
    vi.setSystemTime(new Date('2024-01-01T00:00:10Z'));
  });

  afterEach(() => {
    vi.useRealTimers();
  });

  it('тикает раз в секунду, пока нода выполняется', async () => {
    const exec: ExecLike = { status: 'running', started_at: '2024-01-01T00:00:00Z' };
    render(<NodeExecDuration exec={exec} />);

    // started 10s назад
    expect(screen.getByText('0:10')).toBeInTheDocument();

    await act(async () => {
      vi.advanceTimersByTime(1000); // прошла ещё секунда
    });
    expect(screen.getByText('0:11')).toBeInTheDocument();

    await act(async () => {
      vi.advanceTimersByTime(2000);
    });
    expect(screen.getByText('0:13')).toBeInTheDocument();
  });

  it('НЕ заводит интервал для завершённой ноды (статичное значение)', async () => {
    const setIntervalSpy = vi.spyOn(window, 'setInterval');
    const exec: ExecLike = {
      status: 'succeeded',
      started_at: '2024-01-01T00:00:00Z',
      finished_at: '2024-01-01T00:00:05Z',
    };
    render(<NodeExecDuration exec={exec} />);

    expect(screen.getByText('0:05')).toBeInTheDocument(); // 5s длительность
    expect(setIntervalSpy).not.toHaveBeenCalled();

    await act(async () => {
      vi.advanceTimersByTime(5000);
    });
    // Значение не меняется — нет тикера.
    expect(screen.getByText('0:05')).toBeInTheDocument();
    setIntervalSpy.mockRestore();
  });

  it('не тикает для ноды без started_at', () => {
    const setIntervalSpy = vi.spyOn(window, 'setInterval');
    render(<NodeExecDuration exec={{ status: 'running', started_at: undefined }} />);
    expect(setIntervalSpy).not.toHaveBeenCalled();
    setIntervalSpy.mockRestore();
  });
});
});

describe('RunCodeEditor.test', () => {
// RunCodeEditor делегирует верстак и источник данных в @domains/runtime/code — мокаем их,
// чтобы тестировать локальную логику polling, read-only gating и default panel.
// lastWorkbenchProps и захватывающий стаб — в харнессе файла.



describe('RunCodeEditor read-only gating + default panel', () => {
  beforeEach(() => {
    vi.useFakeTimers();
    workbenchMock.Component = RunCodeWorkbenchStub;
    lastWorkbenchProps = null;
  });

  afterEach(() => {
    vi.restoreAllMocks();
    vi.clearAllTimers();
    vi.useRealTimers();
  });

  it('pauses polling while hidden and resumes when visible', () => {
    let visibility: DocumentVisibilityState = 'visible';
    vi.spyOn(document, 'visibilityState', 'get').mockImplementation(() => visibility);
    render(<RunCodeEditor runId="r1" runStatus="running" />);
    act(() => { vi.advanceTimersByTime(30_000); });
    const before = lastWorkbenchProps?.refreshKey;
    act(() => { visibility = 'hidden'; document.dispatchEvent(new Event('visibilitychange')); });
    expect(lastWorkbenchProps?.backgroundRefreshEnabled).toBe(false);
    act(() => { vi.advanceTimersByTime(30_000); });
    expect(lastWorkbenchProps?.refreshKey).toBe(before);
    act(() => { visibility = 'visible'; document.dispatchEvent(new Event('visibilitychange')); });
    expect(lastWorkbenchProps?.backgroundRefreshEnabled).toBe(true);
    // На возобновлении поллинга сразу догоняем пропущенные изменения — без ожидания тика.
    expect(lastWorkbenchProps?.refreshKey).toBe((before ?? 0) + 1);
    act(() => { vi.advanceTimersByTime(30_000); });
    expect(lastWorkbenchProps?.refreshKey).toBe((before ?? 0) + 2);
  });

  it('pauses polling while the pane is hidden (keep-alive) and catches up on re-show', () => {
    let observerCallback: IntersectionObserverCallback = () => {};
    class FakeObserver {
      constructor(cb: IntersectionObserverCallback) {
        observerCallback = cb;
      }

      observe(): void {}

      unobserve(): void {}

      disconnect(): void {}
    }
    vi.stubGlobal('IntersectionObserver', FakeObserver as unknown as typeof IntersectionObserver);
    try {
      render(<RunCodeEditor runId="r1" runStatus="running" />);
      act(() => { vi.advanceTimersByTime(30_000); });
      const before = lastWorkbenchProps?.refreshKey;

      // Панель ушла под display:none (keep-alive таба) — поллинг останавливается.
      act(() => { observerCallback([{ isIntersecting: false } as IntersectionObserverEntry], [] as unknown as IntersectionObserver); });
      expect(lastWorkbenchProps?.backgroundRefreshEnabled).toBe(false);
      act(() => { vi.advanceTimersByTime(30_000); });
      expect(lastWorkbenchProps?.refreshKey).toBe(before);

      // Панель показали снова — сразу догоняем изменения, дальше тикаем по интервалу.
      act(() => { observerCallback([{ isIntersecting: true } as IntersectionObserverEntry], [] as unknown as IntersectionObserver); });
      expect(lastWorkbenchProps?.backgroundRefreshEnabled).toBe(true);
      expect(lastWorkbenchProps?.refreshKey).toBe((before ?? 0) + 1);
      act(() => { vi.advanceTimersByTime(30_000); });
      expect(lastWorkbenchProps?.refreshKey).toBe((before ?? 0) + 2);
    } finally {
      vi.unstubAllGlobals();
    }
  });

  it('обновляет workbench ровно раз в 30 секунд во время running', () => {
    render(<RunCodeEditor runId="r1" runStatus="running" />);

    expect(screen.getByTestId('workbench-mock')).toHaveTextContent('0');
    act(() => {
      vi.advanceTimersByTime(29_999);
    });
    expect(screen.getByTestId('workbench-mock')).toHaveTextContent('0');

    act(() => {
      vi.advanceTimersByTime(1);
    });
    expect(screen.getByTestId('workbench-mock')).toHaveTextContent('1');

    act(() => {
      vi.advanceTimersByTime(30_000);
    });
    expect(screen.getByTestId('workbench-mock')).toHaveTextContent('2');
  });

  it.each([
    ['human_takeover', 'human_takeover'],
    ['waiting_gate', 'waiting_gate'],
    ['terminal', 'completed'],
    ['missing', undefined],
  ])('не обновляет workbench для статуса %s', (_label, runStatus) => {
    render(<RunCodeEditor runId="r1" runStatus={runStatus} />);

    act(() => {
      vi.advanceTimersByTime(60_000);
    });

    expect(screen.getByTestId('workbench-mock')).toHaveTextContent('0');
  });

  it('останавливает polling при выходе из running', () => {
    const { rerender } = render(<RunCodeEditor runId="r1" runStatus="running" />);
    expect(lastWorkbenchProps?.backgroundRefreshEnabled).toBe(true);
    act(() => {
      vi.advanceTimersByTime(30_000);
    });
    const refreshKeyBeforePause = lastWorkbenchProps?.refreshKey;

    rerender(<RunCodeEditor runId="r1" runStatus="waiting_gate" />);
    expect(lastWorkbenchProps?.backgroundRefreshEnabled).toBe(false);
    act(() => {
      vi.advanceTimersByTime(60_000);
    });

    expect(lastWorkbenchProps?.refreshKey).toBe(refreshKeyBeforePause);
  });

  it('Code редактируем только в human_takeover, иначе read-only', () => {
    const { rerender } = render(<RunCodeEditor runId="r1" runStatus="running" />);
    expect(lastWorkbenchProps?.editMode).toBe('readonly');

    rerender(<RunCodeEditor runId="r1" runStatus="human_takeover" takeoverMode="ide" />);
    expect(lastWorkbenchProps?.editMode).toBe('readonly');

    rerender(<RunCodeEditor runId="r1" runStatus="human_takeover" takeoverMode="local" />);
    expect(lastWorkbenchProps?.editMode).toBe('direct-save');
  });

  it('read-only также для терминальных и прочих нетейковеровских статусов', () => {
    ['completed', 'failed', 'cancelled', 'crashed', 'awaiting_gate', 'idle'].forEach((status) => {
      render(<RunCodeEditor runId="r1" runStatus={status} />);
      expect(lastWorkbenchProps?.editMode).toBe('readonly');
    });
  });

  it('Code-вкладка по умолчанию показывает дерево', () => {
    render(<RunCodeEditor runId="r1" runStatus="running" />);
    expect(lastWorkbenchProps?.defaultPanel).toBe('tree');
    expect(lastWorkbenchProps?.showFullTree).toBe(true);
  });
});
});

describe('RunInfoTab.test', () => {
function renderTab(run: Record<string, unknown> | null): ReturnType<typeof render> {
  return render(
    <RunInfoTab
      run={run as never}
      isRunActive={false}
      hasUserRequest={false}
      copyFullUserRequest={vi.fn()}
      recoverRunLoading={false}
      onRecoverRun={vi.fn()}
    />,
  );
}

it.each(['RUN_START_REJECTED', 'RUN_WORKSPACE_UNUSABLE', 'RUN_START_INTERRUPTED'])(
  'shows %s without offering recovery', (errorCode) => {
    renderTab({ status: 'crashed', error_code: errorCode, error_message: 'Create a new Run' });
    expect(screen.getByText(errorCode)).toBeInTheDocument();
    expect(screen.getByText('Create a new Run')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: /recover/i })).not.toBeInTheDocument();
  });

describe('RunInfoTab attached files', () => {
  it('shows display names for stored user files (extract suffixes unwrapped)', () => {
    renderTab({
      status: 'completed',
      user_files: [
        '.hgsdlc/user_ctx/requirements.docx.txt',
        '.hgsdlc/user_ctx/data.xlsx.csv',
        '.hgsdlc/user_ctx/spec.md',
        '.hgsdlc/user_ctx/notes.txt',
      ],
    });

    expect(screen.getByText('Attached files')).toBeInTheDocument();
    expect(screen.getByText('requirements.docx')).toBeInTheDocument();
    expect(screen.getByText('data.xlsx')).toBeInTheDocument();
    expect(screen.getByText('spec.md')).toBeInTheDocument();
    expect(screen.getByText('notes.txt')).toBeInTheDocument();
  });

  it('unwraps markdown extracts and shows per-sheet csv names as-is', () => {
    renderTab({
      status: 'completed',
      user_files: [
        '.hgsdlc/user_ctx/spec.docx.md',
        '.hgsdlc/user_ctx/notes.doc.md',
        '.hgsdlc/user_ctx/Data.data.csv',
        '.hgsdlc/user_ctx/Re_port_1.report.csv',
      ],
    });

    expect(screen.getByText('spec.docx')).toBeInTheDocument();
    expect(screen.getByText('notes.doc')).toBeInTheDocument();
    expect(screen.getByText('Data.data.csv')).toBeInTheDocument();
    expect(screen.getByText('Re_port_1.report.csv')).toBeInTheDocument();
  });

  it('hides the row when the manifest is empty', () => {
    renderTab({ status: 'completed', user_files: [] });

    expect(screen.queryByText('Attached files')).not.toBeInTheDocument();
  });

  it('hides the row when the run carries no user files', () => {
    renderTab({ status: 'completed' });

    expect(screen.queryByText('Attached files')).not.toBeInTheDocument();
  });
});
});
