// Слитный сьют: 7 исходных файлов (рецепт merge-suites v2 + канонический мок-харнесс).

import { inputPermissionsFixture } from '../testing/inputPermissionsFixture';
import { reviewFixture, activeReviewFixture } from '../testing/reviewFixtures';
import { describe, it, expect, vi, beforeEach } from 'vitest';
import { renderHook, act, waitFor, fireEvent, render, screen } from '@testing-library/react';
import { message } from '@shared/ui/notifications';
import { apiRequest } from '@shared/api/request';
import { createGateCodeDataSource, matchesAnyEditablePath, matchesEditablePath, encodeBase64 } from '@domains/runtime/code';
import { useGate } from './useGate';
import { commentFixture, generalCommentFixture, selectionContext } from '../testing/commentFixtures';
import type { GateReviewComment, GateReviewReply } from '../model/commentTypes';
import { useGateRun } from './useGateRun';
import type { Gate, GateRun } from '../model/types';
import { ConfigProvider } from 'antd';
import { PermissionModalProvider } from '@shared/rbac/PermissionModal';
import { PermissionVisibilityContext } from '@shared/rbac/PermissionVisibility';
import { reworkGate, takeoverEnd, takeoverStart, submitInput } from '../api/gateApi';
import type { GateActionReceipt, GateReview } from '../model/reviewTypes';
import { useGateActions, type UseGateActionsArgs } from './useGateActions';
import { useGateReview } from './useGateReview';
import { useGateReviewComments } from './useGateReviewComments';
import { useReworkComments } from './useReworkComments';
import { composeCommentReworkInstruction, reworkBranchState } from '../model/reworkComments';

// Канонический мок-харнесс gate-хуков. Паттерн: перегружаемые экспорты — vi.fn с
// делегированием к настоящей реализации по умолчанию (mockReset возвращает делегирование),
// describe переопределяет поведение через mockImplementation в beforeEach.
// apiRequest — пустой vi.fn на весь файл; useAuth — мутабельный authState.

vi.mock('@shared/api/request', () => ({ apiRequest: vi.fn() }));

const authState = vi.hoisted(() => ({
  user: null as null | { id?: string; username?: string; roles: string[] },
  token: '',
  loading: false,
}));
vi.mock('@shared/auth/AuthContext', () => ({ useAuth: () => authState }));

// gateApi: useGateActions мокает takeover/rework/submit напрямую (vi.mocked(...) со своим
// mockReset в beforeEach — после него функции возвращают undefined, как в исходном сьюте);
// остальным хукам нужны настоящие функции — они уходят в apiRequest, замоканный на файл.
const gateApiActual = vi.hoisted(() => ({
  takeoverEnd: null as null | typeof import('../api/gateApi')['takeoverEnd'],
  takeoverStart: null as null | typeof import('../api/gateApi')['takeoverStart'],
  reworkGate: null as null | typeof import('../api/gateApi')['reworkGate'],
  submitInput: null as null | typeof import('../api/gateApi')['submitInput'],
}));
vi.mock('../api/gateApi', async () => {
  const actual = await vi.importActual<typeof import('../api/gateApi')>('../api/gateApi');
  gateApiActual.takeoverEnd = actual.takeoverEnd;
  gateApiActual.takeoverStart = actual.takeoverStart;
  gateApiActual.reworkGate = actual.reworkGate;
  gateApiActual.submitInput = actual.submitInput;
  return { ...actual, takeoverEnd: vi.fn(), takeoverStart: vi.fn(), reworkGate: vi.fn(), submitInput: vi.fn() };
});

// Код-баррель: по умолчанию всё настоящее (useGateRun нуждается в normalizeFocusFilePath
// и настоящих matches*); useGate-сьюты подменяют семантику через mockImplementation.
// В v1 useGate шёл в gateCodeDataSource.submitBuffer для submitInput. В v2 useGateActions
// использует gateApi.submitInput → apiRequest напрямую, поэтому в useGate-сьюте достаточно
// noop-фабрики — реальный submitBuffer в тестах не вызывается.
const codeActual = vi.hoisted(() => ({
  create: null as null | typeof import('@domains/runtime/code')['createGateCodeDataSource'],
  matchesAny: null as null | typeof import('@domains/runtime/code')['matchesAnyEditablePath'],
  matchesOne: null as null | typeof import('@domains/runtime/code')['matchesEditablePath'],
  encode: null as null | typeof import('@domains/runtime/code')['encodeBase64'],
}));
vi.mock('@domains/runtime/code', async () => {
  const actual = await vi.importActual<typeof import('@domains/runtime/code')>('@domains/runtime/code');
  codeActual.create = actual.createGateCodeDataSource;
  codeActual.matchesAny = actual.matchesAnyEditablePath;
  codeActual.matchesOne = actual.matchesEditablePath;
  codeActual.encode = actual.encodeBase64;
  return {
    ...actual,
    createGateCodeDataSource: vi.fn(),
    matchesAnyEditablePath: vi.fn(),
    matchesEditablePath: vi.fn(),
    encodeBase64: vi.fn(),
  };
});

// Дефолт каждого теста — делегирование настоящим реализациям; describe переопределяет
// через mockImplementation в своём beforeEach (mockReset тут не годится: он стирает
// реализацию в noop, а не восстанавливает делегирование).
beforeEach(() => {
  authState.user = null;
  authState.token = '';
  authState.loading = false;
  vi.mocked(createGateCodeDataSource).mockImplementation((...args) => codeActual.create!(...args));
  vi.mocked(matchesAnyEditablePath).mockImplementation((...args) => codeActual.matchesAny!(...args));
  vi.mocked(matchesEditablePath).mockImplementation((...args) => codeActual.matchesOne!(...args));
  vi.mocked(encodeBase64).mockImplementation((...args) => codeActual.encode!(...args));
  vi.mocked(takeoverEnd).mockImplementation((...args) => gateApiActual.takeoverEnd!(...args));
  vi.mocked(takeoverStart).mockImplementation((...args) => gateApiActual.takeoverStart!(...args));
  vi.mocked(reworkGate).mockImplementation((...args) => gateApiActual.reworkGate!(...args));
  vi.mocked(submitInput).mockImplementation((...args) => gateApiActual.submitInput!(...args));
});

describe('useGate.test', () => {
beforeEach(() => {
  authState.user = { roles: ['PLATFORM_OPERATOR'] };
  authState.loading = false;
  vi.mocked(createGateCodeDataSource).mockImplementation(() => ({
    fullTree: false,
    loadChanges: vi.fn().mockResolvedValue({ changes: [], files_changed: 0 }),
    loadDiff: vi.fn(),
    loadFile: vi.fn(),
    submitBuffer: vi.fn(),
  }));
  vi.mocked(matchesAnyEditablePath).mockImplementation((path?: string | null, patterns?: string[] | null) =>
    Array.isArray(patterns) && patterns.some((p) => p === path));
  vi.mocked(matchesEditablePath).mockImplementation((path?: string | null, pattern?: string | null) => path === pattern);
  vi.mocked(encodeBase64).mockImplementation((s: string) => btoa(unescape(encodeURIComponent(s))));
});

type GateLike = Record<string, unknown>;

const APPROVAL_GATE: GateLike = {
  gate_id: 'gate-1', run_id: 'run-1', gate_kind: 'human_approval',
  status: 'awaiting_assignee_decision', assignee_role: '', resource_version: 3,
  payload: { user_instructions: 'r', human_input_artifacts: [] },
};

function mockApi(gate: GateLike = APPROVAL_GATE, runOverrides: Record<string, unknown> = {}): void {
  let review = reviewFixture();
  vi.mocked(apiRequest).mockImplementation(async (path) => {
    if (path === '/runtime/gates/gate-1/review-comments') return [];
    if (path === '/runtime/gates/gate-1/review') return review;
    if (path === '/runtime/gates/gate-1/permissions') return inputPermissionsFixture({ phase: String(gate.status), gate_version: gate.resource_version as number });
      if (path === '/runs/run-1') {
      return {
        run_id: 'run-1',
        status: 'waiting_gate',
        ai_session_mode: 'shared_run_session',
        current_gate: gate,
        ...runOverrides,
      };
    }
    if (path === '/gates/gate-1/changes') {
      return { git_changes: [], git_summary: { files_changed: 0, added_lines: 0, removed_lines: 0 } };
    }
    if (path === '/gates/gate-1/approve') { review = { ...review, phase: 'APPROVED' }; return { status: 'approved' }; }
    if (path === '/gates/gate-1/request-rework') return {};
    if (path === '/gates/gate-1/submit-input') return {};
    if (path === '/gates/gate-1/takeover/start') return {};
    if (path === '/gates/gate-1/takeover/continue') return {};
    throw new Error(`unexpected ${path}`);
  });
}

describe('useGate', () => {
  beforeEach(() => {
    vi.mocked(apiRequest).mockReset();
  });

  it('keeps failed-validation input on refresh and submits corrected content only on user action', async () => {
    const inputGate = { ...APPROVAL_GATE, gate_kind: 'human_input', status: 'awaiting_input',
      payload: { human_input_artifacts: [{ artifact_key: 'answer', path: 'answer.txt', content: 'old' }] } };
    mockApi(inputGate);
    const onResolved = vi.fn();
    const { result } = renderHook(() => useGate({ runId: 'run-1', gateId: 'gate-1', onResolved }));
    await waitFor(() => expect(result.current.canSubmitInput).toBe(true));
    mockApi({ ...inputGate, status: 'failed_validation' });
    await act(async () => { await result.current.refresh(); });
    expect(result.current.gate?.status).toBe('failed_validation');
    expect(result.current.isInput).toBe(true);
    expect(result.current.canRework).toBe(true);
    act(() => {
      result.current.setSelectedPath('answer.txt');
      result.current.handleBufferChange({ 'answer.txt': 'corrected answer' });
    });
    expect(result.current.selectedIsEditable).toBe(true);
    expect(onResolved).not.toHaveBeenCalled();
    expect(apiRequest).not.toHaveBeenCalledWith('/gates/gate-1/submit-input', expect.anything());
    await act(async () => { await result.current.submitInput(); });
    const post = vi.mocked(apiRequest).mock.calls.find(([path]) => path === '/gates/gate-1/submit-input');
    const body = JSON.parse(post?.[1]?.body as string);
    expect(body.expected_gate_version).toBe(3);
    expect(body.artifacts[0].artifact_key).toBe('answer');
    expect(atob(body.artifacts[0].content_base64)).toBe('corrected answer');
    expect(onResolved).toHaveBeenCalledTimes(1);
  });

  it.each(['missing', 'different', 'closed'])('existing input page refresh resolves a %s current gate and removes edit and submit state', async (kind) => {
    const inputGate = { ...APPROVAL_GATE, gate_kind: 'human_input', status: 'awaiting_input',
      payload: { human_input_artifacts: [{ artifact_key: 'answer', path: 'answer.txt', content: 'old' }] } };
    mockApi(inputGate);
    const onResolved = vi.fn();
    const { result } = renderHook(() => useGate({ runId: 'run-1', gateId: 'gate-1', onResolved }));
    await waitFor(() => expect(result.current.canSubmitInput).toBe(true));
    act(() => { result.current.handleBufferChange({ 'answer.txt': 'draft' }); });
    vi.mocked(apiRequest).mockImplementation(async (path) => {
      if (path === '/runs/run-1') return { run_id: 'run-1', current_gate: kind === 'missing' ? null
        : kind === 'different' ? { gate_id: 'next' } : { ...inputGate, status: 'completed' } };
      if (path === '/runs/run-1/gates') return [{ ...inputGate, status: 'completed' }];
      throw new Error('obsolete workspace is unavailable');
    });
    await act(async () => { await result.current.refresh(); });
    expect(onResolved).toHaveBeenCalledTimes(1);
    expect(result.current.gate).toBeNull();
    expect(result.current.isInput).toBe(false);
    expect(result.current.canRework).toBe(false);
    expect(result.current.editablePaths).toEqual([]);
    await act(async () => { await result.current.submitInput(); });
    expect(apiRequest).not.toHaveBeenCalledWith('/gates/gate-1/submit-input', expect.anything());
  });

  it('refresh грузит run и gate, вычисляет isApproval', async () => {
    mockApi();
    const { result } = renderHook(() => useGate({ runId: 'run-1', gateId: 'gate-1', onResolved: vi.fn() }));
    await waitFor(() => expect(result.current.gate?.gate_id).toBe('gate-1'));
    expect(result.current.isApproval).toBe(true);
    expect(result.current.isInput).toBe(false);
  });

  it('requiredPaths/defaultFocusPath учитывают только обязательные артефакты, а не все editable', async () => {
    const inputGate = {
      gate_id: 'gate-1', run_id: 'run-1', gate_kind: 'human_input',
      status: 'awaiting_input', assignee_role: '', resource_version: 1,
      payload: {
        user_instructions: 'fill',
        human_input_artifacts: [
          { artifact_key: 'diagram', path: 'docs/demo/diagram.mmd', scope: 'run', required: false, workspace_path: 'docs/demo/diagram.mmd' },
          { artifact_key: 'q', path: 'input/questionnaire.json', scope: 'run', required: true, workspace_path: 'input/questionnaire.json' },
        ],
      },
    };
    vi.mocked(apiRequest).mockImplementation(async (path) => {
      if (path === '/runtime/gates/gate-1/review-comments') return [];
      if (path === '/runtime/gates/gate-1/review') return reviewFixture();
      if (path === '/runs/run-1') {
        return { run_id: 'run-1', status: 'waiting_gate', ai_session_mode: 'shared_run_session', current_gate: inputGate };
      }
      if (path === '/gates/gate-1/changes') {
        return {
          git_changes: [
            { path: '.gitignore', status: 'modified' },
            { path: 'docs/demo/diagram.mmd', status: 'untracked' },
          ],
          git_summary: { files_changed: 3, added_lines: 0, removed_lines: 0 },
          focus_file_path: '.gitignore',
        };
      }
      return {};
    });
    const { result } = renderHook(() => useGate({ runId: 'run-1', gateId: 'gate-1', onResolved: vi.fn() }));
    await waitFor(() => expect(result.current.gate?.gate_id).toBe('gate-1'));
    // только обязательный опросник — не опциональный diagram.mmd
    await waitFor(() => expect(result.current.requiredPaths).toEqual(['input/questionnaire.json']));
    // авто-открывается обязательный артефакт, а не backend-фокус '.gitignore' и не первый editable
    expect(result.current.defaultFocusPath).toBe('input/questionnaire.json');
  });

  it('human_approval: defaultFocusPath выбирает первый declared run-scope produced artifact текущей gate-ноды', async () => {
    const approvalGate = {
      ...APPROVAL_GATE,
      node_id: 'review',
      payload: { user_instructions: 'review' },
    };
    vi.mocked(apiRequest).mockImplementation(async (path) => {
      if (path === '/runtime/gates/gate-1/review-comments') return [];
      if (path === '/runtime/gates/gate-1/review') return reviewFixture();
      if (path === '/runs/run-1') {
        return {
          run_id: 'run-1',
          status: 'waiting_gate',
          current_node_id: 'review',
          ai_session_mode: 'shared_run_session',
          current_gate: approvalGate,
          flow_snapshot: {
            nodes: [
              {
                id: 'review',
                produced_artifacts: [
                  { scope: 'run', path: 'report.md', required: true },
                  { scope: 'run', path: 'extra.md', required: false },
                ],
              },
            ],
          },
        };
      }
      if (path === '/gates/gate-1/changes') {
        return {
          git_changes: [],
          run_scope_changes: [
            { path: 'nodes/review/attempt-1/report.md', status: 'present', size_bytes: 6 },
          ],
          git_summary: { files_changed: 0, added_lines: 0, removed_lines: 0 },
        };
      }
      return {};
    });

    const { result } = renderHook(() => useGate({ runId: 'run-1', gateId: 'gate-1', onResolved: vi.fn() }));

    await waitFor(() => expect(result.current.defaultFocusPath).toBe('.hgsdlc/nodes/review/attempt-1/report.md'));
    expect(result.current.defaultWorkbenchPanel).toBe('run');
  });

  it('human_takeover с run-scope changes без git changes не считается empty diff', async () => {
    const approvalGate = {
      ...APPROVAL_GATE,
      status: 'takeover_in_progress',
      node_id: 'review',
      payload: { user_instructions: 'review', takeover_mode: 'local' },
    };
    vi.mocked(apiRequest).mockImplementation(async (path) => {
      if (path === '/runtime/gates/gate-1/review-comments') return [];
      if (path === '/runtime/gates/gate-1/review') return reviewFixture();
      if (path === '/runs/run-1') {
        return {
          run_id: 'run-1',
          status: 'human_takeover',
          current_node_id: 'review',
          ai_session_mode: 'shared_run_session',
          current_gate: approvalGate,
          flow_snapshot: {
            nodes: [
              {
                id: 'review',
                produced_artifacts: [
                  { scope: 'run', path: 'report.md', required: true },
                ],
              },
            ],
          },
        };
      }
      if (path === '/gates/gate-1/changes') {
        return {
          git_changes: [],
          run_scope_changes: [
            { path: 'nodes/review/attempt-1/report.md', status: 'present', size_bytes: 6 },
          ],
          git_summary: { files_changed: 1, added_lines: 0, removed_lines: 0 },
        };
      }
      return {};
    });

    const { result } = renderHook(() => useGate({ runId: 'run-1', gateId: 'gate-1', onResolved: vi.fn() }));

    await waitFor(() => expect(result.current.defaultFocusPath).toBe('.hgsdlc/nodes/review/attempt-1/report.md'));
    expect(result.current.defaultWorkbenchPanel).toBe('run');
    expect(result.current.showTakeoverEmptyDiffState).toBe(false);
  });

  it('human_approval: defaultFocusPath выбирает first produced project change when present', async () => {
    const approvalGate = {
      ...APPROVAL_GATE,
      node_id: 'review',
      payload: { user_instructions: 'review' },
    };
    vi.mocked(apiRequest).mockImplementation(async (path) => {
      if (path === '/runtime/gates/gate-1/review-comments') return [];
      if (path === '/runtime/gates/gate-1/review') return reviewFixture();
      if (path === '/runs/run-1') {
        return {
          run_id: 'run-1',
          status: 'waiting_gate',
          current_node_id: 'review',
          ai_session_mode: 'shared_run_session',
          current_gate: approvalGate,
          flow_snapshot: {
            nodes: [
              {
                id: 'review',
                produced_artifacts: [
                  { scope: 'project', path: 'docs/spec.md', required: true },
                ],
              },
            ],
          },
        };
      }
      if (path === '/gates/gate-1/changes') {
        return {
          git_changes: [
            { path: 'docs/spec.md', status: 'modified', produced: true },
            { path: 'src/other.js', status: 'modified' },
          ],
          run_scope_changes: [{ path: 'nodes/review/attempt-1/report.md', status: 'present', size_bytes: 6 }],
          git_summary: { files_changed: 2, added_lines: 0, removed_lines: 0 },
        };
      }
      return {};
    });

    const { result } = renderHook(() => useGate({ runId: 'run-1', gateId: 'gate-1', onResolved: vi.fn() }));

    await waitFor(() => expect(result.current.defaultFocusPath).toBe('docs/spec.md'));
    expect(result.current.defaultWorkbenchPanel).toBe('changes');
  });

  it('submitInput блокирует отправку неизменённых обязательных файлов и просит ответить на обязательные вопросы', async () => {
    const inputGate = {
      gate_id: 'gate-1', run_id: 'run-1', gate_kind: 'human_input',
      status: 'awaiting_input', assignee_role: '', resource_version: 1,
      payload: {
        user_instructions: 'fill',
        human_input_artifacts: [
          { artifact_key: 'diagram', path: 'docs/demo/diagram.mmd', scope: 'run', required: true, content: 'seq', workspace_path: 'docs/demo/diagram.mmd' },
        ],
      },
    };
    vi.mocked(apiRequest).mockImplementation(async (path) => {
      if (path === '/runtime/gates/gate-1/review-comments') return [];
      if (path === '/runtime/gates/gate-1/review') return reviewFixture();
      if (path === '/runtime/gates/gate-1/permissions') return inputPermissionsFixture({ gate_version: inputGate.resource_version });
      if (path === '/runs/run-1') return { run_id: 'run-1', status: 'waiting_gate', ai_session_mode: 'shared_run_session', current_gate: inputGate };
      if (path === '/gates/gate-1/changes') return { git_changes: [{ path: 'docs/demo/diagram.mmd', status: 'untracked' }], git_summary: { files_changed: 1, added_lines: 0, removed_lines: 0 } };
      return {};
    });
    const warnSpy = vi.spyOn(message, 'warning').mockImplementation(() => {});
    const { result } = renderHook(() => useGate({ runId: 'run-1', gateId: 'gate-1', onResolved: vi.fn() }));
    await waitFor(() => expect(result.current.canSubmitInput).toBe(true));

    await act(async () => { await result.current.submitInput(); });

    // Отправки не было; предупреждение поясняет необходимость ответить на обязательные вопросы.
    expect(vi.mocked(apiRequest).mock.calls.some(([p]) => p === '/gates/gate-1/submit-input')).toBe(false);
    expect(warnSpy).toHaveBeenCalledWith('Before submitting, you must answer all required questions');
    warnSpy.mockRestore();
  });

  it('submitInput поясняет, что у гейта нет редактируемых артефактов', async () => {
    const inputGate = {
      gate_id: 'gate-1', run_id: 'run-1', gate_kind: 'human_input',
      status: 'awaiting_input', assignee_role: '', resource_version: 1,
      payload: { user_instructions: 'fill', human_input_artifacts: [] },
    };
    vi.mocked(apiRequest).mockImplementation(async (path) => {
      if (path === '/runtime/gates/gate-1/review-comments') return [];
      if (path === '/runtime/gates/gate-1/review') return reviewFixture();
      if (path === '/runtime/gates/gate-1/permissions') return inputPermissionsFixture({ gate_version: inputGate.resource_version });
      if (path === '/runs/run-1') return { run_id: 'run-1', status: 'waiting_gate', ai_session_mode: 'shared_run_session', current_gate: inputGate };
      if (path === '/gates/gate-1/changes') return { git_changes: [{ path: 'src/demo/Sample.java', status: 'modified' }], git_summary: { files_changed: 1, added_lines: 0, removed_lines: 0 } };
      return {};
    });
    const warnSpy = vi.spyOn(message, 'warning').mockImplementation(() => {});
    const { result } = renderHook(() => useGate({ runId: 'run-1', gateId: 'gate-1', onResolved: vi.fn() }));
    await waitFor(() => expect(result.current.canSubmitInput).toBe(true));

    await act(async () => { await result.current.submitInput(); });

    expect(vi.mocked(apiRequest).mock.calls.some(([p]) => p === '/gates/gate-1/submit-input')).toBe(false);
    expect(warnSpy).toHaveBeenCalledWith(expect.stringContaining('no editable artifacts'));
    warnSpy.mockRestore();
  });

  it('approve шлёт POST с expected_gate_version и зовёт onResolved', async () => {
    mockApi();
    const onResolved = vi.fn();
    const { result } = renderHook(() => useGate({ runId: 'run-1', gateId: 'gate-1', onResolved }));
    await waitFor(() => expect(result.current.review.state).toBeTruthy());
    await act(async () => { await result.current.approve(); });
    const call = vi.mocked(apiRequest).mock.calls.find((c) => c[0] === '/gates/gate-1/approve');
    const opts = call?.[1] as { body?: string } | undefined;
    expect(JSON.parse(opts?.body ?? '{}')).toMatchObject({ expected_gate_version: 3, reviewed_artifact_version_ids: [] });
    expect(onResolved).toHaveBeenCalled();
  });

  it('устаревший ответ refresh после смены рана молчит: без тоста и onResolved, loading снимает новый запрос', async () => {
    let resolveStale!: (value: unknown) => void;
    const gate2 = { ...APPROVAL_GATE, gate_id: 'gate-2' };
    vi.mocked(apiRequest).mockImplementation(async (path) => {
      if (path === '/runtime/gates/gate-2/review') return reviewFixture({ gate_id: 'gate-2', run_id: 'run-2' });
      if (path === '/runtime/gates/gate-2/review-comments') return [];
      // Первый /runs/run-1 зависает — его ответ придёт уже после смены рана.
      if (path === '/runs/run-1') {
        return new Promise((resolve) => { resolveStale = resolve; });
      }
      if (path === '/runs/run-2') {
        return { run_id: 'run-2', status: 'waiting_gate', current_gate: gate2 };
      }
      if (path === '/gates/gate-1/changes' || path === '/gates/gate-2/changes') {
        return { git_changes: [], git_summary: { files_changed: 0, added_lines: 0, removed_lines: 0 } };
      }
      return {};
    });
    const warnSpy = vi.spyOn(message, 'warning').mockImplementation(() => {});
    const onResolved = vi.fn();
    const { result, rerender } = renderHook(
      ({ runId, gateId }) => useGate({ runId, gateId, onResolved }),
      { initialProps: { runId: 'run-1', gateId: 'gate-1' } },
    );

    // Ensure the old selection's scheduled read actually started.
    await waitFor(() => expect(resolveStale).toEqual(expect.any(Function)));
    // Панель переехала на другой ран, не размонтируясь (keep-alive табов); зависший
    // ответ run-1 вернулся с уже «чужими» данными.
    rerender({ runId: 'run-2', gateId: 'gate-2' });
    await act(async () => { resolveStale({ run_id: 'run-1', status: 'waiting_gate', current_gate: null }); });

    // Живой запрос run-2 закоммитил свои данные; устаревший не тостил и не уводил пользователя.
    await waitFor(() => expect(result.current.gate?.gate_id).toBe('gate-2'));
    expect(result.current.loading).toBe(false);
    expect(warnSpy).not.toHaveBeenCalled();
    expect(onResolved).not.toHaveBeenCalled();
    warnSpy.mockRestore();
  });

  it('исчезновение gateId при зависшем refresh снимает loading и не даёт ответу закоммититься', async () => {
    let resolveStale!: (value: unknown) => void;
    vi.mocked(apiRequest).mockImplementation(async (path) => {
      if (path === '/runs/run-1') {
        return new Promise((resolve) => { resolveStale = resolve; });
      }
      if (path === '/gates/gate-1/changes') {
        return { git_changes: [], git_summary: { files_changed: 0, added_lines: 0, removed_lines: 0 } };
      }
      return {};
    });
    const warnSpy = vi.spyOn(message, 'warning').mockImplementation(() => {});
    const onResolved = vi.fn();
    const { result, rerender } = renderHook(
      ({ runId, gateId }) => useGate({ runId, gateId, onResolved }),
      { initialProps: { runId: 'run-1', gateId: 'gate-1' as string | null } },
    );
    await waitFor(() => expect(result.current.loading).toBe(true));

    // gateId пропал (early return refresh'а до запроса): loading должен уйти сразу.
    rerender({ runId: 'run-1', gateId: null });
    await waitFor(() => expect(result.current.loading).toBe(false));

    // Поздний ответ зависшего запроса не коммитится и не тостит.
    await act(async () => {
      resolveStale({ run_id: 'run-1', status: 'waiting_gate', current_gate: { ...APPROVAL_GATE } });
    });
    expect(result.current.gate).toBeNull();
    expect(warnSpy).not.toHaveBeenCalled();
    expect(onResolved).not.toHaveBeenCalled();
    warnSpy.mockRestore();
  });

  it('requestRework мержит инструкцию, keep_changes и session_policy', async () => {
    mockApi();
    const { result } = renderHook(() => useGate({ runId: 'run-1', gateId: 'gate-1', onResolved: vi.fn() }));
    await waitFor(() => expect(result.current.review.state).toBeTruthy());
    act(() => { result.current.setReworkInstruction('do it'); });
    await act(async () => { await result.current.requestRework(); });
    const call = vi.mocked(apiRequest).mock.calls.find((c) => c[0] === '/gates/gate-1/request-rework');
    const opts = call?.[1] as { body?: string } | undefined;
    expect(JSON.parse(opts?.body ?? '{}')).toMatchObject({
      expected_gate_version: 3, instruction: 'do it', keep_changes: true, session_policy: 'resume_previous_session',
    });
  });

  it('clears the HUMAN_INPUT rework draft on conflict and sends only a new intent after refresh', async () => {
    const inputGate = { ...APPROVAL_GATE, gate_kind: 'human_input', status: 'awaiting_input', resource_version: 3 };
    mockApi(inputGate);
    const request = vi.mocked(apiRequest).getMockImplementation()!;
    const rework = vi.fn().mockImplementationOnce(() => {
      inputGate.resource_version = 4;
      throw Object.assign(new Error('The gate changed'), { status: 409 });
    }).mockResolvedValueOnce(undefined);
    vi.mocked(apiRequest).mockImplementation(async (path, options) => {
      if (path.endsWith('/request-rework')) return rework(options);
      if (path.endsWith('/review-comments')) return [commentFixture()];
      return request(path, options);
    });
    const onResolved = vi.fn();
    const { result } = renderHook(() => useGate({ runId: 'run-1', gateId: 'gate-1', onResolved }));
    await waitFor(() => expect(result.current.canRework).toBe(true));
    await waitFor(() => expect(result.current.reworkComments.selectedCount).toBe(1));

    act(() => {
      result.current.setReworkInstruction('Old instruction');
      result.current.inputRework?.setDraft((draft) => ({ ...draft, path: 'report.md', instruction: 'Rewrite this file' }));
    });
    const successMessage = vi.spyOn(message, 'success').mockImplementation(() => {});
    act(() => result.current.inputRework?.add());
    successMessage.mockRestore();
    expect(result.current.inputRework?.requests).toHaveLength(1);
    await act(async () => { await result.current.requestRework(); });
    expect(result.current.gate?.resource_version).toBe(4);
    expect(result.current.reworkInstruction).toBe('');
    expect(result.current.inputRework?.requests).toHaveLength(0);
    expect(result.current.reworkComments.selectedCount).toBe(0);
    expect(result.current.canSubmitRework).toBe(false);
    await act(async () => { await result.current.requestRework(); });
    expect(rework).toHaveBeenCalledTimes(1);

    act(() => result.current.setReworkInstruction('New instruction'));
    await act(async () => { await result.current.requestRework(); });
    expect(rework).toHaveBeenCalledTimes(2);
    const [originalRequest, newRequest] = rework.mock.calls.map(([options]) => options);
    expect(newRequest.headers).not.toEqual(originalRequest.headers);
    expect(JSON.parse(newRequest.body)).toMatchObject({ expected_gate_version: 4, instruction: 'New instruction' });
    expect(onResolved).toHaveBeenCalledOnce();
  });

  it('submitInput кодирует изменённый артефакт в base64', async () => {
    const inputGate = {
      ...APPROVAL_GATE, gate_kind: 'human_input', status: 'awaiting_input',
      payload: {
        user_instructions: 'r',
        human_input_artifacts: [
          { artifact_key: 'k1', path: 'a.txt', scope: 'run', content: 'old' },
        ],
      },
    };
    mockApi(inputGate);
    const { result } = renderHook(() => useGate({ runId: 'run-1', gateId: 'gate-1', onResolved: vi.fn() }));
    await waitFor(() => expect(result.current.canSubmitInput).toBe(true));
    // Буфер правок приходит из workbench через handleBufferChange (Фаза 4).
    act(() => { result.current.handleBufferChange({ 'a.txt': 'new' }); });
    await act(async () => { await result.current.submitInput(); });
    const call = vi.mocked(apiRequest).mock.calls.find((c) => c[0] === '/gates/gate-1/submit-input');
    const opts = call?.[1] as { body?: string } | undefined;
    const body = JSON.parse(opts?.body ?? '{}') as { artifacts: Array<{ artifact_key: string; path: string; scope: string; content_base64: string }> };
    const first = body.artifacts[0];
    expect(first).toMatchObject({ artifact_key: 'k1', path: 'a.txt', scope: 'run' });
    expect(first && atob(first.content_base64)).toBe('new');
  });
});
});

describe('useGate.reworkComments.test', () => {
let comments: GateReviewComment[];
let review = reviewFixture();
let discussionVersion: string | null;
let reworkConflict: boolean;
beforeEach(() => {
  authState.user = { id: 'owner', roles: ['PLATFORM_OPERATOR'] };
  authState.token = 'token';
  authState.loading = false;
  vi.mocked(createGateCodeDataSource).mockImplementation(
    () => ({}) as unknown as ReturnType<typeof createGateCodeDataSource>);
  vi.mocked(matchesAnyEditablePath).mockImplementation(() => false);
  vi.mocked(matchesEditablePath).mockImplementation(() => false);
  vi.mocked(encodeBase64).mockImplementation((s: string) => btoa(s));
  comments = [commentFixture({ id: 'root', body: 'root fix', replies: [{ id: 'reply', root_comment_id: 'root', gate_id: 'gate-1',
    author_user_id: 'qa', author_username: 'qa', author_role: 'QA', body: 'reply detail', created_at: 'now', client_request_id: 'reply' }, { id: 'omit-reply', root_comment_id: 'root', gate_id: 'gate-1',
    author_user_id: 'qa', author_username: 'qa', author_role: 'QA', body: 'omit this reply', created_at: 'now', client_request_id: 'omit-reply' }] }),
  commentFixture({ id: 'excluded', body: 'do not send' }), generalCommentFixture()];
  review = reviewFixture();
  discussionVersion = null;
  reworkConflict = false;
  review.permissions.can_start_review = true;
  vi.mocked(apiRequest).mockReset();
  vi.mocked(apiRequest).mockImplementation(async (path, opts) => {
    if (path === '/runtime/gates/gate-1/review-comments') {
      const headers = opts?.headers as Record<string, string> | undefined;
      return discussionVersion && headers?.['X-Include-Discussion-Version']
        ? { discussion_version: discussionVersion, comments } : comments;
    }
    if (path === '/runtime/gates/gate-1/review') return review;
    if (opts?.method === 'POST') {
      if (reworkConflict) throw Object.assign(new Error('Discussion changed'), { status: 409 });
      return review;
    }
    if (path === '/runs/run-1') return { run_id: 'run-1', status: 'waiting_gate', ai_session_mode: 'shared_run_session',
      current_gate: { gate_id: 'gate-1', run_id: 'run-1', gate_kind: 'human_approval', status: 'awaiting_assignee_decision', resource_version: 3, payload: {} } };
    if (path === '/gates/gate-1/changes') return { git_changes: [], git_summary: { files_changed: 0, added_lines: 0, removed_lines: 0 } };
    throw new Error(`Unexpected ${path}`);
  });
});
async function setup() {
  const hook = renderHook(() => useGate({ runId: 'run-1', gateId: 'gate-1' }));
  await waitFor(() => expect(hook.result.current.comments.comments).toHaveLength(3));
  return hook;
}
describe('useGate selected comment rework payloads', () => {
  it('submits only selected reviewer reasons and allows a selected reason without other instructions', async () => {
    review = activeReviewFixture({ phase: 'AWAITING_FINAL_ASSIGNEE_DECISION', permissions: { ...reviewFixture().permissions } });
    review.cycle!.status = 'RETURNED_TO_ASSIGNEE';
    const slot = review.slots[0]!;
    review.slots = [
      { ...slot, id: 'reason-keep', status: 'REWORK_REQUESTED', reviewer_display_name: 'Иван Петров', decision_comment: 'Fix reviewer validation' },
      { ...slot, id: 'reason-omit', reviewer_role: 'SA', status: 'REWORK_REQUESTED', decision_comment: 'Excluded reviewer reason' },
      { ...slot, id: 'approved', status: 'APPROVED', decision_comment: 'Approval remark' },
    ];
    const { result } = await setup();
    expect(result.current.reworkInstructionPreview).toContain('Fix reviewer validation');
    act(() => {
      result.current.reworkComments.toggleAll(false);
      result.current.reworkComments.toggleReason('reason-omit', false);
    });
    expect(result.current.reworkInstructionPreview).toBe('• Иван Петров (QA):\n> Fix reviewer validation');
    expect(result.current.canSubmitRework).toBe(true);
    act(() => result.current.reworkComments.toggleReason('reason-keep', false));
    expect(result.current.canSubmitRework).toBe(false);
    act(() => result.current.reworkComments.toggleReason('reason-keep', true));
    await act(async () => { await result.current.requestRework(); });
    const post = vi.mocked(apiRequest).mock.calls.find(([, options]) => options?.method === 'POST');
    expect(JSON.parse(String(post?.[1]?.body))).toMatchObject({
      instruction: '• Иван Петров (QA):\n> Fix reviewer validation', review_comments_included: true,
    });
  });

  it.each(['direct', 'start'] as const)('submits manual text and selected code branch through %s rework', async (kind) => {
    const { result } = await setup();
    act(() => { result.current.setReworkComment('old hidden decision comment'); result.current.setReworkInstruction('manual note'); result.current.reworkComments.toggle('excluded', false); result.current.reworkComments.toggle('omit-reply', false); });
    expect(result.current.reworkInstruction).toBe('manual note');
    const expected = result.current.reworkInstructionPreview;
    expect(expected).toContain('root fix'); expect(expected).toContain('reply detail');
    expect(expected).not.toContain('omit this reply'); expect(expected).toContain('backend/src/a.ts'); expect(expected).not.toContain('do not send'); expect(expected).not.toContain('general topic');
    await act(async () => { await (kind === 'direct' ? result.current.requestRework() : result.current.startReviewRework()); });
    const post = vi.mocked(apiRequest).mock.calls.find(([, options]) => options?.method === 'POST');
    const body = JSON.parse(String(post?.[1]?.body));
    expect(body.comment ?? '').toBe('');
    expect(kind === 'direct' ? body.instruction : body.rework.instruction).toBe(expected);
    expect(kind === 'direct' ? body.review_comments_included : body.rework.review_comments_included).toBe(true);
  });
  it.each(['direct', 'start'] as const)('sends the displayed discussion version and clears a conflicting %s rework draft', async (kind) => {
    discussionVersion = 'a'.repeat(64);
    reworkConflict = true;
    const { result } = await setup();
    act(() => {
      result.current.setReworkInstruction('draft based on the displayed discussion');
      result.current.reworkComments.toggleAll(false);
      result.current.reworkComments.toggle('reply', true);
    });

    await act(async () => { await (kind === 'direct' ? result.current.requestRework() : result.current.startReviewRework()); });

    const post = vi.mocked(apiRequest).mock.calls.find(([, opts]) => opts?.method === 'POST');
    const body = JSON.parse(String(post?.[1]?.body));
    expect(kind === 'direct' ? body : body.rework).toMatchObject({
      expected_discussion_version: discussionVersion,
      manual_instruction: 'draft based on the displayed discussion',
      selected_message_ids: ['reply'],
      selected_review_slot_ids: [],
    });
    expect(result.current.reworkInstruction).toBe('');
    expect(result.current.reworkComments.allSelected).toBe(true);
    expect(result.current.review.reworkConflict).toBe(true);
  });

  it('does not accept general or malformed code comments as an instruction', async () => {
    comments = [generalCommentFixture(), commentFixture({ id: 'invalid', file_path: null }), generalCommentFixture({ id: 'general-2' })];
    const { result } = await setup();
    expect(result.current.reworkInstructionPreview).toBe('');
    expect(result.current.canSubmitRework).toBe(false);
    await act(async () => { await result.current.startReviewRework(); await result.current.requestRework(); });
    expect(vi.mocked(apiRequest).mock.calls.filter(([, options]) => options?.method === 'POST')).toHaveLength(0);
  });
  it('allows comments alone, blocks an empty selection and retains choices after closing/reopening and refresh', async () => {
    const { result } = await setup();
    expect(result.current.canSubmitRework).toBe(true);
    act(() => { result.current.reworkComments.toggleAll(false); result.current.setActiveActionPanel('rework'); });
    expect(result.current.canSubmitRework).toBe(false);
    act(() => result.current.setActiveActionPanel(null));
    await act(async () => { await result.current.comments.reload(); });
    act(() => result.current.setActiveActionPanel('rework'));
    expect(result.current.reworkComments.selectedIds.size).toBe(0);
    await act(async () => { await result.current.startReviewRework(); await result.current.requestRework(); });
    expect(vi.mocked(apiRequest).mock.calls.filter(([, options]) => options?.method === 'POST')).toHaveLength(0);
    act(() => result.current.reworkComments.toggle('excluded', true));
    expect(result.current.canSubmitRework).toBe(true);
    await act(async () => { await result.current.requestRework(); });
    const post = vi.mocked(apiRequest).mock.calls.find(([, options]) => options?.method === 'POST');
    expect(JSON.parse(String(post?.[1]?.body)).instruction).toContain('do not send');
  });
});
});

describe('useGateRun.selected.test', () => {
const auth = authState;
beforeEach(() => { vi.mocked(apiRequest).mockReset(); auth.user = { username: 'actor-a', roles: ['QA'] }; });
const input: Gate = { resource_version: 1, gate_id: 'input', gate_kind: 'human_input', status: 'awaiting_input',
  payload: { human_input_artifacts: [{ artifact_key: 'answer', path: 'answer.txt', content: 'old' }] } };

it('keeps current failed-validation input editable for correction without resolving', async () => {
  vi.mocked(apiRequest).mockImplementation(async (path) => {
    if (path === '/runs/run') return { run_id: 'run', current_gate: { ...input, status: 'failed_validation' } };
    if (path === '/runtime/gates/input/permissions') return { ...inputPermissions(), phase: 'failed_validation' };
    if (path === '/gates/input/changes') return { git_changes: [{ path: 'answer.txt' }], focus_file_path: 'answer.txt' };
    throw new Error(`unexpected ${path}`);
  });
  const onResolved = vi.fn();
  const { result } = renderHook(() => useGateRun({ runId: 'run', gateId: 'input', onResolved }));
  await waitFor(() => expect(result.current.loading).toBe(false));
  expect(result.current.gate?.status).toBe('failed_validation');
  expect(result.current.isInput).toBe(true);
  expect(result.current.canUseRework).toBe(true);
  expect(result.current.changes).toEqual([{ path: 'answer.txt' }]);
  act(() => { result.current.setSelectedPath('answer.txt'); });
  expect(result.current.selectedIsEditable).toBe(true);
  expect(onResolved).not.toHaveBeenCalled();
});

it.each([
  ['missing current', undefined, 'completed'],
  ['different current', { gate_id: 'next' }, 'awaiting_input'],
  ['closed current', { ...input, status: 'completed' }, 'completed'],
  ['cancelled current', { ...input, status: 'cancelled' }, 'cancelled'],
  ['reworked current', { ...input, status: 'rework_requested' }, 'rework_requested'],
] as const)('resolves %s input without publishing an editable historical form', async (_label, current, status) => {
  vi.mocked(apiRequest).mockImplementation(async (path) => {
    if (path === '/runs/run') return { run_id: 'run', current_gate: current };
    if (path === '/runs/run/gates') return [{ ...input, status }];
    throw new Error('obsolete workspace is unavailable');
  });
  const onResolved = vi.fn();
  const published: boolean[] = [];
  const { result } = renderHook(() => {
    const state = useGateRun({ runId: 'run', gateId: 'input', onResolved });
    published.push(state.isInput);
    return state;
  });
  await waitFor(() => expect(result.current.loading).toBe(false));
  expect(onResolved).toHaveBeenCalledTimes(1);
  expect(published).not.toContain(true);
  expect(result.current.gate).toBeNull();
  expect(result.current.canUseRework).toBe(false);
  expect(result.current.editablePaths).toEqual([]);
  expect(apiRequest).not.toHaveBeenCalledWith('/gates/input/changes', expect.anything());
});

it.each(['unmount', 'different selection', 'A-B-A selection', 'newer refresh'])('ignores obsolete input resolution after %s', async (change) => {
  let resolveOld!: (value: GateRun) => void;
  const oldRun = new Promise<GateRun>((resolve) => { resolveOld = resolve; });
  vi.mocked(apiRequest).mockImplementation(async (path) => {
    if (path === '/runs/run') return { current_gate: input };
    if (path === '/runs/run/gates') return [{ ...input, status: 'completed' }];
    if (path === '/runtime/gates/input/permissions') return inputPermissions();
    if (path.startsWith('/gates/')) return { git_changes: [] };
    throw new Error(`unexpected ${path}`);
  }).mockImplementationOnce(() => oldRun);
  const onResolved = vi.fn();
  const { result, rerender, unmount } = renderHook(({ gateId }) => useGateRun({ runId: 'run', gateId, onResolved }),
    { initialProps: { gateId: 'input' } });
  await waitFor(() => expect(apiRequest).toHaveBeenCalledTimes(1));
  if (change === 'unmount') unmount();
  else if (change === 'newer refresh') await act(async () => { await result.current.refresh(); });
  else {
    rerender({ gateId: 'next' });
    if (change === 'A-B-A selection') rerender({ gateId: 'input' });
  }
  await act(async () => { resolveOld({ current_gate: undefined }); await oldRun; });
  expect(onResolved).not.toHaveBeenCalled();
  if (change === 'A-B-A selection' || change === 'newer refresh') {
    await waitFor(() => expect(result.current.gate?.gate_id).toBe('input'));
    expect(result.current.isInput).toBe(true);
  }
});
it('reads selected closed approval even when current gate differs and workspace is gone', async () => {
  vi.mocked(apiRequest).mockImplementation(async (path) => {
    if (path === '/runs/run') return { run_id: 'run', status: 'completed', current_gate: { gate_id: 'new' } };
    if (path === '/runs/run/gates') return [{ gate_id: 'old', gate_kind: 'human_approval', status: 'approved', assignee_role: 'PRODUCT_OWNER' }];
    throw new Error('workspace gone');
  });
  const onResolved = vi.fn();
  const { result } = renderHook(() => useGateRun({ runId: 'run', gateId: 'old', onResolved }));
  await waitFor(() => expect(result.current.gate?.gate_id).toBe('old'), { timeout: 1000 });
  expect(result.current.isGateWaitingForAnotherRole).toBe(false);
  expect(onResolved).not.toHaveBeenCalled();
});
it('reviewer reads approval diff without inheriting assignee mutation rights', async () => {
  vi.mocked(apiRequest).mockImplementation(async (path) => {
    if (path === '/runs/run') return { run_id: 'run', current_gate: { gate_id: 'gate', gate_kind: 'human_approval', status: 'review_in_progress', assignee_role: 'PRODUCT_OWNER' } };
    if (path === '/gates/gate/changes') return { git_changes: [{ path: 'a.ts' }] };
    return [];
  });
  const { result } = renderHook(() => useGateRun({ runId: 'run', gateId: 'gate' }));
  await waitFor(() => expect(result.current.changes).toEqual([{ path: 'a.ts' }]), { timeout: 1000 });
  expect(result.current.canStartTakeover).toBe(false);
});

function inputPermissions(canSubmit = true) {
  return { gate_id: 'input', run_id: 'run', gate_kind: 'human_input', phase: 'awaiting_input', gate_version: 1,
    permissions: { can_view_code: true, can_submit: canSubmit, can_rework: canSubmit } };
}

it('server read and submit flags override contradictory actor and assignee roles', async () => {
  vi.mocked(apiRequest).mockImplementation(async (path) => {
    if (path === '/runs/run') return { current_gate: { ...input, assignee_role: 'QA' } };
    if (path === '/runtime/gates/input/permissions') return inputPermissions(false);
    if (path === '/gates/input/changes') return { git_changes: [{ path: 'read-only.txt' }] };
    throw new Error(`unexpected ${path}`);
  });
  const { result } = renderHook(() => useGateRun({ runId: 'run', gateId: 'input' }));
  await waitFor(() => expect(result.current.loading).toBe(false));
  expect(result.current.canSubmitInput).toBe(false);
  expect(result.current.canUseRework).toBe(false);
  expect(result.current.canViewCode).toBe(true);
  expect(result.current.changes).toEqual([{ path: 'read-only.txt' }]);
});

it('permission refresh failure preserves selection and loaded history while disabling writes', async () => {
  let fail = false;
  vi.mocked(apiRequest).mockImplementation(async (path) => {
    if (path === '/runs/run') return { current_gate: input };
    if (path === '/runtime/gates/input/permissions') {
      if (fail) throw Object.assign(new Error('permission unavailable'), { status: 403 });
      return inputPermissions();
    }
    if (path === '/gates/input/changes') return { git_changes: [{ path: 'answer.txt' }] };
    throw new Error(`unexpected ${path}`);
  });
  const { result } = renderHook(() => useGateRun({ runId: 'run', gateId: 'input' }));
  await waitFor(() => expect(result.current.canSubmitInput).toBe(true));
  act(() => { result.current.setSelectedPath('answer.txt'); });
  fail = true;
  await act(async () => { await result.current.refresh(); });
  expect(result.current.canSubmitInput).toBe(false);
  expect(result.current.inputPermissionsError?.message).toBe('permission unavailable');
  expect(result.current.gate?.gate_id).toBe('input');
  expect(result.current.selectedPath).toBe('answer.txt');
  expect(result.current.changes).toEqual([{ path: 'answer.txt' }]);
});

it.each(['actor change', 'A-B-A', 'unmount'])('ignores late input permissions after %s', async (change) => {
  let resolveOld!: (value: ReturnType<typeof inputPermissions>) => void;
  const pending = new Promise<ReturnType<typeof inputPermissions>>((resolve) => { resolveOld = resolve; });
  let permissionReads = 0;
  let selected = 'input';
  vi.mocked(apiRequest).mockImplementation(async (path) => {
    if (path === '/runs/run') return { current_gate: { ...input, gate_id: selected } };
    if (path.endsWith('/permissions')) return ++permissionReads === 1 ? pending
      : { ...inputPermissions(false), gate_id: selected };
    if (path.startsWith('/gates/')) return { git_changes: [] };
    throw new Error(`unexpected ${path}`);
  });
  const hook = renderHook(({ gateId }) => useGateRun({ runId: 'run', gateId }),
    { initialProps: { gateId: 'input' } });
  await waitFor(() => expect(permissionReads).toBe(1));
  if (change === 'unmount') hook.unmount();
  else if (change === 'actor change') {
    auth.user = { username: 'actor-b', roles: ['QA'] };
    hook.rerender({ gateId: 'input' });
  } else {
    selected = 'other'; hook.rerender({ gateId: 'other' });
    await waitFor(() => expect(permissionReads).toBe(2));
    selected = 'input'; hook.rerender({ gateId: 'input' });
  }
  if (change !== 'unmount') await waitFor(() => expect(hook.result.current.loading).toBe(false));
  await act(async () => { resolveOld(inputPermissions()); await pending; });
  expect(hook.result.current.canSubmitInput).toBe(false);
});
});

describe('useGateActions.test', () => {
function deferred<T>() {
  let resolve!: (value: T) => void;
  let reject!: (error: Error) => void;
  const promise = new Promise<T>((done, fail) => { resolve = done; reject = fail; });
  return { promise, resolve, reject };
}

function args(): UseGateActionsArgs {
  const state = reviewFixture({ phase: 'TAKEOVER_IN_PROGRESS' });
  return {
    gateId: 'gate-1', gateExpectedVersion: 3,
    approveComment: '', reworkComment: '', reworkInstruction: '',
    effectiveKeepChanges: true, effectiveSessionPolicy: 'keep',
    reworkDiscardBlocked: false, reworkDiscardBlockedReason: '',
    canSubmitRework: true, inputReworkRequests: [], editableArtifacts: [],
    bufferContentForArtifact: vi.fn(), isArtifactChanged: vi.fn(),
    takeoverComment: '', takeoverExpectedRemoteHeadSha: '', takeoverStartMode: 'local',
    setTakeoverPanelMode: vi.fn(), refresh: vi.fn().mockResolvedValue(undefined), onResolved: vi.fn(),
    approvalReview: {
      state, permissions: state.permissions, loading: false, error: null, conflict: false, reworkConflict: false,
      canRetry: false, submitting: null, canSend: true,
      refresh: vi.fn().mockResolvedValue(reviewFixture({ phase: 'APPROVED' })),
      handleConflict: vi.fn(), approve: vi.fn(), rework: vi.fn(), start: vi.fn(), decide: vi.fn(), retry: vi.fn(),
    },
  };
}

beforeEach(() => {
  vi.mocked(takeoverEnd).mockReset();
  vi.mocked(takeoverStart).mockReset();
});

function inputArgs(): UseGateActionsArgs {
  return {
    ...args(), approvalReview: undefined, inputDraftKey: 'run/gate-1/actor',
    editableArtifacts: [{ artifact_key: 'answer', path: 'answer.txt', scope: 'run', required: true }],
    isArtifactChanged: () => true,
    bufferContentForArtifact: () => 'original answer',
  };
}

it('retries HUMAN_INPUT with the original body and key after reopening', async () => {
  const props = inputArgs();
  vi.mocked(apiRequest).mockClear();
  vi.mocked(apiRequest).mockRejectedValueOnce(new TypeError('network')).mockResolvedValueOnce({});
  const original = renderHook(() => useGateActions(props));

  await act(async () => { await original.result.current.submitInput(); });
  original.unmount();

  const updated = { ...props, gateExpectedVersion: 8, bufferContentForArtifact: () => 'edited answer' };
  const otherActor = renderHook(() => useGateActions({ ...updated, inputDraftKey: 'run/gate-1/other' }));
  expect(otherActor.result.current.canRetryInput).toBe(false);
  otherActor.unmount();
  const reopened = renderHook(() => useGateActions(updated));
  expect(reopened.result.current.canRetryInput).toBe(true);
  await act(async () => { await reopened.result.current.submitInput(); });

  const sends = vi.mocked(apiRequest).mock.calls.filter(([url]) => url === '/gates/gate-1/submit-input');
  expect(sends).toHaveLength(2);
  expect(sends[0]?.[1]).toEqual(sends[1]?.[1]);
  expect(sends[0]?.[1]?.headers).toHaveProperty('Idempotency-Key');
  expect(JSON.parse(String(sends[1]?.[1]?.body))).toMatchObject({
    expected_gate_version: 3, artifacts: [{ content_base64: btoa('original answer') }],
  });
  expect(reopened.result.current.canRetryInput).toBe(false);
});

it.each([
  [{ command_id: 'accepted-input', next_run_status: 'queued' }, true],
  [{ status: 'approved' }, false],
])('uses the receipt to distinguish pending input from synchronous completion', async (reply, queued) => {
  const props = inputArgs();
  vi.mocked(apiRequest).mockResolvedValueOnce(reply);
  const hook = renderHook(() => useGateActions(props));
  await act(async () => { await hook.result.current.submitInput(); });
  expect(props.refresh).toHaveBeenCalledTimes(queued ? 1 : 0);
  expect(props.onResolved).toHaveBeenCalledTimes(queued ? 0 : 1);
});

it('keeps unsent edits and creates a new request after a definitive conflict', async () => {
  const props = inputArgs();
  vi.mocked(apiRequest).mockClear();
  vi.mocked(apiRequest).mockRejectedValueOnce(Object.assign(new Error('version conflict'), { status: 409 }))
    .mockResolvedValueOnce({});
  const hook = renderHook((current) => useGateActions(current), { initialProps: props });

  await act(async () => { await hook.result.current.submitInput(); });
  expect(props.refresh).toHaveBeenCalledOnce();
  expect(hook.result.current.canRetryInput).toBe(false);
  hook.rerender({ ...props, gateExpectedVersion: 8, bufferContentForArtifact: () => 'edited answer' });
  await act(async () => { await hook.result.current.submitInput(); });

  const sends = vi.mocked(apiRequest).mock.calls.filter(([url]) => url === '/gates/gate-1/submit-input');
  expect(sends).toHaveLength(2);
  expect(sends[0]?.[1]?.headers).not.toEqual(sends[1]?.[1]?.headers);
  expect(JSON.parse(String(sends[1]?.[1]?.body))).toMatchObject({
    expected_gate_version: 8, artifacts: [{ content_base64: btoa('edited answer') }],
  });
});

describe('takeover action lifetime', () => {
  it('hides an opened unchanged-takeover confirmation on denial and prevents its retry', async () => {
    vi.mocked(takeoverEnd).mockRejectedValueOnce(new Error('Takeover branch has no new commits to continue'));
    const props = args();
    let current!: ReturnType<typeof useGateActions>;
    function Consumer() { current = useGateActions(props); return null; }
    const View = ({ visible }: { visible: boolean }) => <div id="test-protected-popup-host" style={{ display: visible ? 'block' : 'none' }}>
      <ConfigProvider getPopupContainer={() => document.getElementById('test-protected-popup-host')!}><PermissionVisibilityContext.Provider value={visible}><PermissionModalProvider><Consumer /></PermissionModalProvider></PermissionVisibilityContext.Provider></ConfigProvider></div>;
    const { rerender } = render(<View visible />);
    await act(() => current.continueTakeover({ completionMode: 'approve_and_continue' }));
    const dialog = await screen.findByRole('dialog');
    await waitFor(() => expect(dialog).toBeVisible());
    const retry = screen.getByRole('button', { name: 'Continue and approve anyway' });
    rerender(<View visible={false} />);
    expect(dialog).not.toBeVisible();
    fireEvent.click(retry);
    await act(async () => {});
    expect(takeoverEnd).toHaveBeenCalledTimes(1);
  });
  it('does not refresh or resolve a successful completion after unmount', async () => {
    const receipt = deferred<GateActionReceipt>();
    vi.mocked(takeoverEnd).mockReturnValue(receipt.promise);
    const props = args();
    const hook = renderHook(() => useGateActions(props));
    let command!: Promise<boolean>;
    act(() => { command = hook.result.current.continueTakeover({ completionMode: 'approve_and_continue' }); });
    hook.unmount();
    await act(async () => { receipt.resolve({ status: 'approved' }); await command; });
    expect(props.approvalReview!.refresh).not.toHaveBeenCalled();
    expect(props.refresh).not.toHaveBeenCalled();
    expect(props.setTakeoverPanelMode).not.toHaveBeenCalled();
    expect(props.onResolved).not.toHaveBeenCalled();
  });

  it.each([true, false])('does not apply an older completion or clear newer submitting (selection changes: %s)', async (changeSelection) => {
    const oldReceipt = deferred<GateActionReceipt>();
    const newReceipt = deferred<GateActionReceipt>();
    vi.mocked(takeoverEnd).mockReturnValueOnce(oldReceipt.promise).mockReturnValueOnce(newReceipt.promise);
    const props = args();
    const hook = renderHook((current) => useGateActions(current), { initialProps: props });
    let oldCommand!: Promise<boolean>;
    let newCommand!: Promise<boolean>;
    act(() => { oldCommand = hook.result.current.continueTakeover({ completionMode: 'approve_and_continue' }); });
    if (changeSelection) {
      hook.rerender({ ...props, gateId: 'gate-2' });
      hook.rerender(props);
    }
    act(() => { newCommand = hook.result.current.continueTakeover({ completionMode: 'approve_and_continue' }); });
    await act(async () => { oldReceipt.resolve({ status: 'approved' }); await oldCommand; });
    expect(hook.result.current.submitting).toBe('takeover-continue');
    expect(props.approvalReview!.refresh).not.toHaveBeenCalled();
    expect(props.setTakeoverPanelMode).not.toHaveBeenCalled();
    expect(props.onResolved).not.toHaveBeenCalled();
    await act(async () => { newReceipt.resolve({ status: 'approved' }); await newCommand; });
    expect(props.onResolved).toHaveBeenCalledTimes(1);
    expect(hook.result.current.submitting).toBeNull();
  });

  it.each(['selection', 'unmount'] as const)('does not resolve after %s while current GET confirmation is pending', async (change) => {
    const confirmation = deferred<GateReview>();
    vi.mocked(takeoverEnd).mockResolvedValue({ status: 'approved' });
    const props = args();
    vi.mocked(props.approvalReview!.refresh).mockReturnValue(confirmation.promise);
    const hook = renderHook((current) => useGateActions(current), { initialProps: props });
    let command!: Promise<boolean>;
    await act(async () => {
      command = hook.result.current.continueTakeover({ completionMode: 'approve_and_continue' });
      await Promise.resolve();
    });
    expect(props.approvalReview!.refresh).toHaveBeenCalledTimes(1);
    if (change === 'unmount') hook.unmount();
    else {
      hook.rerender({ ...props, gateId: 'gate-2' });
      hook.rerender(props);
    }
    await act(async () => { confirmation.resolve(reviewFixture({ phase: 'APPROVED' })); await command; });
    expect(props.onResolved).not.toHaveBeenCalled();
    expect(props.refresh).not.toHaveBeenCalled();
    if (change === 'selection') expect(hook.result.current.submitting).toBeNull();
  });

  it('does not refresh, reset the panel or report a started takeover after unmount', async () => {
    const started = deferred<Awaited<ReturnType<typeof takeoverStart>>>();
    vi.mocked(takeoverStart).mockReturnValue(started.promise);
    const props = args();
    const hook = renderHook(() => useGateActions(props));
    let command!: ReturnType<typeof hook.result.current.startTakeover>;
    act(() => { command = hook.result.current.startTakeover(); });
    hook.unmount();
    await act(async () => { started.resolve(undefined); expect(await command).toEqual({ status: 'failed' }); });
    expect(props.refresh).not.toHaveBeenCalled();
    expect(props.setTakeoverPanelMode).not.toHaveBeenCalled();
  });
});

it('approval Rework sends general instruction only even if an input-only local request was supplied', async () => {
  const props = args(); props.reworkInstruction = 'general';
  props.inputReworkRequests = [{ id: 'local', path: 'a.ts', scope: 'selection', instruction: 'local input comment', selectedText: 'old', range: null, createdAt: 1 }];
  vi.mocked(props.approvalReview!.rework).mockResolvedValue(true);
  const { result } = renderHook(() => useGateActions(props));
  await act(async () => { await result.current.requestRework(); });
  expect(props.approvalReview!.rework).toHaveBeenCalledWith(expect.objectContaining({ instruction: 'general' }));
});

it('human_input retains its separate local file/selection instruction path', async () => {
  const props = args(); props.approvalReview = undefined; props.reworkInstruction = 'general input instruction';
  props.inputReworkRequests = [{ id: 'local', path: 'input.md', scope: 'selection', instruction: 'fix input text',
    selectedText: 'old input', range: null, createdAt: 1 }];
  vi.mocked(reworkGate).mockResolvedValue({ status: 'rework_requested' });
  const { result } = renderHook(() => useGateActions(props));
  await act(async () => { await result.current.requestRework(); });
  expect(reworkGate).toHaveBeenCalledWith('gate-1', expect.objectContaining({ instruction: expect.stringContaining('fix input text') }), expect.any(String));
  const body = vi.mocked(reworkGate).mock.calls.at(-1)?.[1];
  expect(body?.instruction).toContain('general input instruction'); expect(body?.instruction).toContain('old input');
});

it('sends one HUMAN_INPUT rework while the first submission is in flight', async () => {
  const response = deferred<GateActionReceipt>();
  vi.mocked(reworkGate).mockClear();
  vi.mocked(reworkGate).mockReturnValue(response.promise);
  const props = { ...inputArgs(), reworkInstruction: 'Revise the report' };
  const { result } = renderHook(() => useGateActions(props));

  await act(async () => {
    const first = result.current.requestRework();
    const second = result.current.requestRework();
    response.resolve({ status: 'rework_requested' });
    await Promise.all([first, second]);
  });

  expect(reworkGate).toHaveBeenCalledOnce();
  expect(props.onResolved).toHaveBeenCalledOnce();
});

it('keeps a late HUMAN_INPUT rework receipt out of another actor’s form', async () => {
  const response = deferred<GateActionReceipt>();
  vi.mocked(reworkGate).mockReturnValueOnce(response.promise);
  const props = { ...inputArgs(), inputDraftKey: 'run/gate-1/original-actor', reworkInstruction: 'Revise the report', onAcceptedCommand: vi.fn() };
  const hook = renderHook((current) => useGateActions(current), { initialProps: props });
  let pending!: Promise<boolean>;
  act(() => { pending = hook.result.current.requestRework(); });
  hook.rerender({ ...props, inputDraftKey: 'run/gate-1/another-actor', onAcceptedCommand: vi.fn() });
  const receipt = { command_id: 'accepted-rework', status: 'awaiting_input', next_run_status: 'queued' };
  await act(async () => { response.resolve(receipt); await pending; });

  expect(props.onAcceptedCommand).not.toHaveBeenCalled();
  expect(props.onResolved).not.toHaveBeenCalled();
  expect(props.refresh).not.toHaveBeenCalled();
});

it.each(['accepted', 'conflict'])('clears a reloaded rework after a late %s response', async (outcome) => {
  const response = deferred<GateActionReceipt>();
  vi.mocked(reworkGate).mockReturnValueOnce(response.promise);
  const props = { ...inputArgs(), inputDraftKey: `run/gate-1/return-${outcome}`, reworkInstruction: 'Original instruction',
    onAcceptedCommand: vi.fn(), onInputReworkConflict: vi.fn() };
  const hook = renderHook((current) => useGateActions(current), { initialProps: props });
  let original!: Promise<boolean>;
  act(() => { original = hook.result.current.requestRework(); });
  hook.rerender({ ...props, inputDraftKey: 'run/gate-1/other-actor' });
  hook.rerender(props);
  expect(hook.result.current.canRetryRework).toBe(true);
  expect(hook.result.current.submitting).toBe('rework');

  const receipt = { command_id: 'accepted-rework', status: 'awaiting_input', next_run_status: 'queued' };
  await act(async () => {
    if (outcome === 'accepted') response.resolve(receipt);
    else response.reject(Object.assign(new Error('Conflict'), { status: 409 }));
    await original;
  });

  expect(hook.result.current.canRetryRework).toBe(false);
  expect(hook.result.current.submitting).toBeNull();
  expect(props.onAcceptedCommand).not.toHaveBeenCalled();
  expect(props.onInputReworkConflict).not.toHaveBeenCalled();
  expect(props.refresh).not.toHaveBeenCalled();
});

it('does not re-send a rework whose stored request was cleared by another panel', async () => {
  const response = deferred<GateActionReceipt>();
  vi.mocked(reworkGate).mockClear();
  vi.mocked(reworkGate).mockReturnValueOnce(response.promise).mockResolvedValue({ status: 'rework_requested' });
  const props = { ...inputArgs(), inputDraftKey: 'run/gate-1/overlapping-panels', reworkInstruction: 'Original instruction' };
  const first = renderHook(() => useGateActions(props));
  let original!: Promise<boolean>;
  act(() => { original = first.result.current.requestRework(); });
  const reopened = renderHook(() => useGateActions({ ...props, gateExpectedVersion: 8, reworkInstruction: 'New text' }));
  expect(reopened.result.current.canRetryRework).toBe(true);

  const receipt = { command_id: 'accepted-rework', status: 'awaiting_input' };
  await act(async () => { response.resolve(receipt); await original; });
  await act(async () => { await reopened.result.current.requestRework(); });

  expect(reworkGate).toHaveBeenCalledOnce();
  expect(reopened.result.current.canRetryRework).toBe(false);
});

it.each(['write', 'read and write'])('retains the in-memory rework if storage cannot %s', async (failure) => {
  const unavailable = () => { throw new DOMException('Storage unavailable'); };
  const write = vi.spyOn(Storage.prototype, 'setItem').mockImplementation(unavailable);
  const read = failure === 'read and write' ? vi.spyOn(Storage.prototype, 'getItem').mockImplementation(unavailable) : undefined;
  try {
    vi.mocked(reworkGate).mockClear();
    vi.mocked(reworkGate).mockRejectedValueOnce(new TypeError('Connection lost')).mockResolvedValueOnce({ status: 'rework_requested' });
    const props = { ...inputArgs(), inputDraftKey: 'run/gate-1/unavailable-storage', reworkInstruction: 'Original instruction' };
    const hook = renderHook((current) => useGateActions(current), { initialProps: props });
    await act(async () => { await hook.result.current.requestRework(); });
    expect(hook.result.current.canRetryRework).toBe(true);
    hook.rerender({ ...props, gateExpectedVersion: 8, canSubmitRework: false, reworkInstruction: '' });
    await act(async () => { await hook.result.current.requestRework(); });

    expect(reworkGate).toHaveBeenCalledTimes(2);
    expect(vi.mocked(reworkGate).mock.calls[1]).toEqual(vi.mocked(reworkGate).mock.calls[0]);
    expect(hook.result.current.canRetryRework).toBe(false);
  } finally {
    read?.mockRestore();
    write.mockRestore();
  }
});

it.each(['request-rework', 'submit-input'])('blocks the competing input action while %s is in flight', async (action) => {
  const response = deferred<GateActionReceipt>();
  vi.mocked(apiRequest).mockReset().mockReturnValueOnce(response.promise).mockResolvedValue({});
  const props = { ...inputArgs(), inputDraftKey: `run/gate-1/${action}`, reworkInstruction: 'Revise the report' };
  const hook = renderHook(() => useGateActions(props));
  const send = (target: string) => target === 'request-rework'
    ? hook.result.current.requestRework() : hook.result.current.submitInput();
  const competingAction = action === 'request-rework' ? 'submit-input' : 'request-rework';

  await act(async () => {
    const first = send(action);
    const competing = send(competingAction);
    response.resolve({ status: 'rework_requested' });
    await Promise.all([first, competing]);
  });
  expect(vi.mocked(apiRequest).mock.calls.map(([path]) => path)).toEqual([`/gates/gate-1/${action}`]);

  await act(async () => { await send(competingAction); });
  expect(vi.mocked(apiRequest).mock.calls.map(([path]) => path)).toEqual([`/gates/gate-1/${action}`, `/gates/gate-1/${competingAction}`]);
});
});

describe('useGateReview.test', () => {
let current: GateReview;
beforeEach(() => {
  current = reviewFixture();
  vi.mocked(apiRequest).mockReset();
  vi.mocked(apiRequest).mockImplementation(async (_path, opts) => opts?.method === 'POST' ? current : current);
});
async function setup(onResolved = vi.fn()) {
  const hook = renderHook(() => useGateReview({ gateId: 'gate-1', enabled: true, onResolved }));
  await waitFor(() => expect(hook.result.current.state).toBeTruthy());
  return { ...hook, onResolved };
}
describe('useGateReview', () => {
  it('loads selected non-current closed history without run/diff and without resolving', async () => {
    current = reviewFixture({ phase: 'APPROVED' });
    const { result, onResolved } = await setup();
    expect(result.current.state?.phase).toBe('APPROVED');
    expect(vi.mocked(apiRequest).mock.calls.every(([p]) => p === '/runtime/gates/gate-1/review')).toBe(true);
    expect(onResolved).not.toHaveBeenCalled();
  });
  it('starts review with initial verdict without resolving or interpreting acknowledgment as current GET', async () => {
    current.permissions.can_start_review = true;
    const { result, onResolved } = await setup();
    vi.mocked(apiRequest).mockImplementation(async (_path, opts) => {
      if (opts?.method === 'POST') { current = activeReviewFixture(); return reviewFixture(); }
      return current;
    });
    await act(async () => { await result.current.start('APPROVE', 'initial'); });
    expect(result.current.state?.phase).toBe('REVIEW_IN_PROGRESS');
    expect(onResolved).not.toHaveBeenCalled();
  });
  it('sends reviewer cycle version and role without assignee policies', async () => {
    current = activeReviewFixture();
    const { result, onResolved } = await setup();
    await act(async () => { await result.current.decide('REWORK', 'bug'); });
    const post = vi.mocked(apiRequest).mock.calls.find(([, o]) => o?.method === 'POST');
    expect(JSON.parse(String(post?.[1]?.body))).toMatchObject({ expected_cycle_version: '7', reviewer_role: 'QA', verdict: 'REWORK', comment: 'bug' });
    expect(onResolved).not.toHaveBeenCalled();
  });
  it('409 rereads state and comments, requires explicit refresh, never resubmits automatically', async () => {
    const refreshComments = vi.fn().mockResolvedValue(undefined);
    const { result } = renderHook(() => useGateReview({ gateId: 'gate-1', enabled: true, onRefreshComments: refreshComments }));
    await waitFor(() => expect(result.current.state).toBeTruthy());
    vi.mocked(apiRequest).mockImplementation(async (_path, opts) => {
      if (opts?.method === 'POST') { current = reviewFixture({ gate_version: 9 }); throw Object.assign(new Error('stale version'), { status: 409 }); }
      return current;
    });
    await act(async () => { await result.current.approve('draft'); });
    expect(result.current.state?.gate_version).toBe(9);
    expect(result.current.conflict).toBe(true);
    expect(refreshComments).toHaveBeenCalled();
    await act(async () => { await result.current.approve('draft'); });
    expect(vi.mocked(apiRequest).mock.calls.filter(([, o]) => o?.method === 'POST')).toHaveLength(1);
    await act(async () => { await result.current.refresh(); });
    expect(result.current.conflict).toBe(false);
  });
  it('explicit transport retry replays frozen body/UUID even after current version changes', async () => {
    const { result } = await setup();
    let fail = true;
    vi.mocked(apiRequest).mockImplementation(async (_path, opts) => {
      if (opts?.method === 'POST' && fail) throw new TypeError('network');
      return opts?.method === 'POST' ? { status: 'approved' } : current;
    });
    await act(async () => { await result.current.approve('original'); });
    expect(result.current.canRetry).toBe(true);
    current = reviewFixture({ gate_version: 42, phase: 'APPROVED' });
    await act(async () => { await result.current.refresh(); });
    fail = false;
    await act(async () => { await result.current.retry(); });
    const posts = vi.mocked(apiRequest).mock.calls.filter(([, o]) => o?.method === 'POST');
    expect(posts).toHaveLength(2);
    expect(posts[0]?.[1]).toEqual(posts[1]?.[1]);
    expect(JSON.parse(String(posts[1]?.[1]?.body))).toMatchObject({ expected_gate_version: 3, comment: 'original' });
  });
  it('last unanimous receipt only resolves after current GET confirms actual closure', async () => {
    current = activeReviewFixture();
    const { result, onResolved } = await setup();
    const ack = activeReviewFixture();
    ack.cycle!.status = 'COMPLETED_UNANIMOUS';
    vi.mocked(apiRequest).mockImplementation(async (_path, opts) => opts?.method === 'POST' ? ack : current);
    await act(async () => { await result.current.decide('APPROVE', 'yes'); });
    expect(onResolved).not.toHaveBeenCalled();
    current = activeReviewFixture({ phase: 'APPROVED' });
    await act(async () => { await result.current.refresh(); });
    expect(onResolved).not.toHaveBeenCalled();
  });
  it('own last unanimous command resolving current gate invokes callback once', async () => {
    current = activeReviewFixture();
    const { result, onResolved } = await setup();
    const ack = activeReviewFixture();
    ack.cycle!.status = 'COMPLETED_UNANIMOUS';
    vi.mocked(apiRequest).mockImplementation(async (_path, opts) => {
      if (opts?.method === 'POST') { current = activeReviewFixture({ phase: 'APPROVED' }); return ack; }
      return current;
    });
    await act(async () => { await result.current.decide('APPROVE', 'yes'); });
    expect(onResolved).toHaveBeenCalledTimes(1);
    await act(async () => { await result.current.refresh(); });
    expect(onResolved).toHaveBeenCalledTimes(1);
  });
  it('direct command without an actual final receipt never resolves', async () => {
    const { result, onResolved } = await setup();
    await act(async () => { await result.current.approve('ok'); });
    expect(onResolved).not.toHaveBeenCalled();
  });
  it('periodic refresh updates remote state without resolving', async () => {
    const { result, onResolved } = await setup();
    current = reviewFixture({ phase: 'APPROVED' });
    await waitFor(() => expect(result.current.state?.phase).toBe('APPROVED'), { timeout: 7000 });
    expect(onResolved).not.toHaveBeenCalled();
  }, 10000);
  it('does not send unauthorized commands using old role-derived rights', async () => {
    current.permissions = { ...current.permissions, can_approve: false, can_rework: false, can_start_review: false };
    const { result } = await setup();
    await act(async () => { await result.current.approve('no'); await result.current.start('APPROVE', 'no'); });
    expect(vi.mocked(apiRequest).mock.calls.some(([, o]) => o?.method === 'POST')).toBe(false);
  });
});

it('does not let an old failed request overwrite a reselected gate command', async () => {
  let rejectOld: (error: Error) => void = () => {};
  let resolveNew: (value: unknown) => void = () => {};
  const oldRequest = new Promise<never>((_resolve, reject) => { rejectOld = reject; });
  const newRequest = new Promise((resolve) => { resolveNew = resolve; });
  let posts = 0;
  vi.mocked(apiRequest).mockImplementation(async (path, opts) => {
    if (opts?.method === 'POST') return ++posts === 1 ? oldRequest : newRequest;
    return reviewFixture({ gate_id: path.includes('other') ? 'other' : 'gate-1' });
  });
  const { result, rerender } = renderHook(({ id }) => useGateReview({ gateId: id, enabled: true }), { initialProps: { id: 'gate-1' } });
  await waitFor(() => expect(result.current.state?.gate_id).toBe('gate-1'));
  let original: Promise<boolean>;
  act(() => { original = result.current.approve('old'); });
  rerender({ id: 'other' });
  await waitFor(() => expect(result.current.state?.gate_id).toBe('other'));
  rerender({ id: 'gate-1' });
  await waitFor(() => expect(result.current.state?.gate_id).toBe('gate-1'));
  let next: Promise<boolean>;
  act(() => { next = result.current.approve('new'); });
  expect(result.current.submitting).toBe('approve');
  await act(async () => { rejectOld(new TypeError('network')); await original!; });
  expect(result.current.submitting).toBe('approve');
  expect(result.current.canRetry).toBe(false);
  await act(async () => { resolveNew({ status: 'approved' }); await next!; });
});

it.each(['start', 'decision', 'rework'] as const)('replays the original %s command with unchanged versions/policies/UUID', async (kind) => {
  current = kind === 'decision' ? activeReviewFixture() : reviewFixture();
  current.permissions.can_start_review = true;
  const { result } = await setup();
  let attempts = 0;
  vi.mocked(apiRequest).mockImplementation(async (_path, options) => {
    if (options?.method === 'POST' && attempts++ === 0) throw new TypeError('network');
    return current;
  });
  await act(async () => {
    if (kind === 'start') await result.current.start('REWORK', 'original', { instruction: 'fix', keep_changes: false, session_policy: 'new_session' });
    if (kind === 'decision') await result.current.decide('REWORK', 'original');
    if (kind === 'rework') await result.current.rework({ comment: 'original', instruction: 'fix', keepChanges: false, sessionPolicy: 'new_session' });
  });
  current = { ...current, gate_version: 100, cycle: current.cycle ? { ...current.cycle, version: 100 } : null };
  await act(async () => { await result.current.refresh(); await result.current.retry(); });
  const posts = vi.mocked(apiRequest).mock.calls.filter(([,o]) => o?.method === 'POST');
  expect(posts).toHaveLength(2);
  expect(posts[0]?.[1]).toEqual(posts[1]?.[1]);
});

it('keeps conflict guard and releases submitting when persisted comment refresh fails', async () => {
  const comments = vi.fn().mockRejectedValue(new Error('comments unavailable'));
  const { result } = renderHook(() => useGateReview({ gateId: 'gate-1', enabled: true, onRefreshComments: comments }));
  await waitFor(() => expect(result.current.state).toBeTruthy());
  vi.mocked(apiRequest).mockImplementation(async (_path, opts) => {
    if (opts?.method === 'POST') throw Object.assign(new Error('stale version'), { status: 409 });
    return current;
  });
  await act(async () => { expect(await result.current.approve('keep')).toBe(false); });
  expect(result.current.submitting).toBeNull();
  expect(result.current.conflict).toBe(true);
  expect(result.current.canSend).toBe(false);
  expect(result.current.error?.message).toBe('comments unavailable');
  await act(async () => { expect(await result.current.refresh()).toEqual(current); });
  expect(result.current.conflict).toBe(true);
  await act(async () => { expect(await result.current.refresh({ requireComments: true })).toBeNull(); });
  expect(result.current.conflict).toBe(true);
  comments.mockResolvedValue(undefined);
  await act(async () => { await result.current.refresh(); });
  expect(result.current.conflict).toBe(false);
});

it('does not navigate after its command completes following unmount', async () => {
  const onResolved = vi.fn();
  let complete: (value: unknown) => void = () => {};
  const pending = new Promise((resolve) => { complete = resolve; });
  const { result, unmount } = await setup(onResolved);
  vi.mocked(apiRequest).mockImplementation(async (_path, options) => options?.method === 'POST'
    ? pending : reviewFixture({ phase: 'APPROVED' }));
  let sent: Promise<boolean>;
  act(() => { sent = result.current.approve('own'); });
  unmount();
  await act(async () => { complete({ status: 'approved' }); await sent!; });
  expect(onResolved).not.toHaveBeenCalled();
});

it('does not invoke persisted-comment refresh for a superseded conflict read across A-B-A', async () => {
  const refreshComments = vi.fn().mockResolvedValue(undefined);
  const hook = renderHook(({ gateId }) => useGateReview({ gateId, enabled: true, onRefreshComments: refreshComments }), { initialProps: { gateId: 'gate-1' } });
  await waitFor(() => expect(hook.result.current.state).toBeTruthy());
  let finish!: (value: GateReview) => void;
  vi.mocked(apiRequest).mockImplementationOnce(() => new Promise((resolve) => { finish = resolve; }));
  let handling!: Promise<void>;
  act(() => { handling = hook.result.current.handleConflict(new Error('comment409')); });
  hook.rerender({ gateId: 'gate-2' }); hook.rerender({ gateId: 'gate-1' });
  await act(async () => { finish(current); await handling; });
  expect(refreshComments).not.toHaveBeenCalled();
});

it('keeps conflict when a superseded comments refresh explicitly reports no current result', async () => {
  const comments = vi.fn().mockResolvedValue(false);
  const hook = renderHook(() => useGateReview({ gateId: 'gate-1', enabled: true, onRefreshComments: comments }));
  await waitFor(() => expect(hook.result.current.state).toBeTruthy());
  await act(async () => { await hook.result.current.handleConflict(new Error('stale slot')); });
  await act(async () => { expect(await hook.result.current.refresh({ requireComments: true })).toBeNull(); });
  expect(hook.result.current.conflict).toBe(true);
  expect(hook.result.current.canSend).toBe(false);
});

it.each(['unmount', 'selection'] as const)('ignores explicit refresh callback completion after %s across A-B-A', async (mode) => {
  let finish!: () => void;
  const comments = vi.fn().mockResolvedValue(undefined);
  const hook = renderHook(({ gateId }) => useGateReview({ gateId, enabled: true, onRefreshComments: comments }), { initialProps: { gateId: 'gate-1' } });
  await waitFor(() => expect(hook.result.current.state).toBeTruthy());
  comments.mockImplementationOnce(() => new Promise<void>((resolve) => { finish = resolve; }));
  let operation!: ReturnType<typeof hook.result.current.refresh>;
  act(() => { operation = hook.result.current.refresh(); });
  await waitFor(() => expect(comments).toHaveBeenCalledTimes(1));
  if (mode === 'unmount') hook.unmount(); else {
    hook.rerender({ gateId: 'gate-2' }); hook.rerender({ gateId: 'gate-1' });
    await act(async () => { await hook.result.current.handleConflict(new Error('new lifetime conflict')); });
  }
  await act(async () => { finish(); expect(await operation).toBeNull(); });
  if (mode === 'selection') expect(hook.result.current.conflict).toBe(true);
});

it('late approval response cannot grant permissions to a different actor', async () => {
  let finish!: (value: GateReview) => void;
  const old = new Promise<GateReview>((resolve) => { finish = resolve; });
  let reads = 0;
  vi.mocked(apiRequest).mockImplementation(async () => ++reads === 1 ? old
    : activeReviewFixture());
  const { result, rerender } = renderHook(({ actorId }) => useGateReview({ gateId: 'gate-1',
    enabled: true, actorId }), { initialProps: { actorId: 'actor-a' } });
  await waitFor(() => expect(reads).toBe(1));
  rerender({ actorId: 'actor-b' });
  await waitFor(() => expect(result.current.state?.phase).toBe('REVIEW_IN_PROGRESS'));
  await act(async () => { finish(reviewFixture()); await old; });
  expect(result.current.permissions?.can_approve).toBe(false);
  expect(result.current.permissions?.can_review_decide).toBe(true);
});
});

describe('useGateReviewComments.test', () => {
let review: GateReview;
let saved: ReturnType<typeof commentFixture>[];
beforeEach(() => {
  review = activeReviewFixture(); saved = []; vi.mocked(apiRequest).mockReset();
  vi.mocked(apiRequest).mockImplementation(async (_path, opts) => opts?.method === 'POST' ? commentFixture() : saved);
});
async function setup() {
  const onSaved = vi.fn().mockResolvedValue(undefined);
  const onConflict = vi.fn().mockResolvedValue(undefined);
  const onCommentSubmitted = vi.fn();
  const hook = renderHook(() => useGateReviewComments({ gateId: 'gate-1', enabled: true, review, canSend: true, onSaved, onConflict, onCommentSubmitted }));
  await waitFor(() => expect(hook.result.current.loading).toBe(false));
  act(() => { hook.result.current.open(selectionContext); hook.result.current.setBody('draft body'); });
  return { ...hook, onSaved, onConflict, onCommentSubmitted };
}
describe('immediate persisted review comments', () => {
  it('loads closed selected history without workspace or resolving callbacks', async () => {
    saved = [commentFixture()]; review = reviewFixture({ phase: 'APPROVED' });
    const { result } = await setup();
    expect(result.current.comments).toEqual(saved);
    expect(result.current.canCreate).toBe(false);
    expect(vi.mocked(apiRequest).mock.calls.every(([path]) => path.endsWith('/review-comments'))).toBe(true);
  });
  it('awaits server id, sends reviewer slot version, refreshes owner state and survives reload', async () => {
    let finish!: (value: ReturnType<typeof commentFixture>) => void;
    const { result, onSaved, unmount } = await setup();
    vi.mocked(apiRequest).mockImplementation(async (_path, opts) => opts?.method === 'POST'
      ? new Promise((resolve) => { finish = resolve; }) : saved);
    let operation!: Promise<boolean>;
    act(() => { operation = result.current.save(); });
    expect(result.current.comments).toEqual([]);
    const post = vi.mocked(apiRequest).mock.calls.find(([,opts]) => opts?.method === 'POST')!;
    const body = JSON.parse(String(post[1]?.body));
    expect(body).toMatchObject({ body: 'draft body',
      repository_alias: 'backend', file_path: 'src/a.ts', diff_side: 'BASE', selected_text: 'old' });
    expect(body).not.toHaveProperty('reviewer_role'); expect(body).not.toHaveProperty('expected_slot_version');
    expect(body.client_request_id).toMatch(/^[a-f0-9-]{36}$/);
    expect(post[1]?.headers).toEqual({ 'Idempotency-Key': body.client_request_id });
    saved = [commentFixture()];
    await act(async () => { finish(saved[0]!); await operation; });
    expect(result.current.comments).toHaveLength(1); expect(result.current.comments[0]?.id).toBe('server-1');
    expect(onSaved).toHaveBeenCalledTimes(1); expect(result.current.draft).toBeNull();
    unmount(); const reload = await setup(); expect(reload.result.current.comments).toEqual(saved);
  });
  it('omits reviewer role/version for assignee, even during review', async () => {
    review.permissions = reviewFixture().permissions;
    const { result } = await setup();
    await act(async () => { await result.current.save(); });
    const body = JSON.parse(String(vi.mocked(apiRequest).mock.calls.find(([,o]) => o?.method === 'POST')?.[1]?.body));
    expect(body).not.toHaveProperty('reviewer_role'); expect(body).not.toHaveProperty('expected_slot_version');
    expect(body).not.toHaveProperty('author_user_id'); expect(body).not.toHaveProperty('author_role');
  });
  it('freezes range and snippet across file switches and external context changes', async () => {
    const { result } = await setup();
    const next = { ...selectionContext, repositoryAlias: 'frontend', filePath: 'new.ts', selectedText: 'new' };
    act(() => result.current.open(next));
    expect(result.current.draft?.context).toEqual(selectionContext);
    await act(async () => { await result.current.save(); });
    expect(JSON.parse(String(vi.mocked(apiRequest).mock.calls.find(([,o]) => o?.method === 'POST')?.[1]?.body)))
      .toMatchObject({ repository_alias: 'backend', file_path: 'src/a.ts', selected_text: 'old' });
  });
  it('preserves drafts on409 and requires visible refresh before a fresh save', async () => {
    const { result, onConflict } = await setup();
    vi.mocked(apiRequest).mockImplementation(async (_path, opts) => {
      if (opts?.method === 'POST') throw Object.assign(new Error('stale slot'), { status: 409 }); return saved;
    });
    await act(async () => { await result.current.save(); });
    expect(result.current.draft?.body).toBe('draft body'); expect(result.current.comments).toEqual([]);
    expect(onConflict).toHaveBeenCalledTimes(1); expect(result.current.conflict).toBe(true);
    await act(async () => { await result.current.save(); });
    expect(vi.mocked(apiRequest).mock.calls.filter(([,o]) => o?.method === 'POST')).toHaveLength(1);
    await act(async () => { await result.current.refresh(); }); expect(result.current.conflict).toBe(false);
  });
  it('retries identical original UUID/body after lost response, final slot and gate closure without duplicates', async () => {
    const { result, rerender, onCommentSubmitted } = await setup(); let fail = true;
    vi.mocked(apiRequest).mockImplementation(async (_path, opts) => {
      if (opts?.method === 'POST') { if (fail) throw new TypeError('network'); return commentFixture(); }
      return saved;
    });
    await act(async () => { await result.current.save(); });
    expect(result.current.canRetry).toBe(true); expect(result.current.draft?.body).toBe('draft body');
    act(() => { result.current.setBody('edited after failure'); });
    review = activeReviewFixture({ phase: 'APPROVED' }); review.permissions.can_comment = false;
    saved = [commentFixture()]; rerender();
    await act(async () => { await result.current.refresh(); });
    fail = false; await act(async () => { await result.current.retry(); });
    const posts = vi.mocked(apiRequest).mock.calls.filter(([,o]) => o?.method === 'POST');
    expect(posts).toHaveLength(2); expect(posts[0]?.[1]).toEqual(posts[1]?.[1]);
    expect(onCommentSubmitted).toHaveBeenCalledTimes(1);
    expect(onCommentSubmitted).toHaveBeenCalledWith('gate-1', { draft: 'draft body' });
    expect(result.current.comments).toHaveLength(1); expect(result.current.draft?.body).toBe('edited after failure');
    expect(result.current.canCreate).toBe(false);
  });
  it('allows discussion after own verdict using server permission', async () => {
    review.slots[0]!.status = 'APPROVED'; const { result } = await setup();
    expect(result.current.canCreate).toBe(true);
  });
  it.each(['unmount', 'selection'] as const)('ignores an original mutation response after %s and A-B-A lifetimes', async (mode) => {
    let finish!: (value: ReturnType<typeof commentFixture>) => void; const onSaved = vi.fn();
    const hook = renderHook(({ gateId }) => useGateReviewComments({ gateId, enabled: true, review, canSend: true, onSaved }), { initialProps: { gateId: 'gate-1' } });
    await waitFor(() => expect(hook.result.current.loading).toBe(false));
    act(() => { hook.result.current.open(selectionContext); hook.result.current.setBody('old draft'); });
    vi.mocked(apiRequest).mockImplementation(async (_path, opts) => opts?.method === 'POST' ? new Promise((resolve) => { finish = resolve; }) : []);
    let operation!: Promise<boolean>; act(() => { operation = hook.result.current.save(); });
    if (mode === 'unmount') hook.unmount(); else { hook.rerender({ gateId: 'gate-2' }); hook.rerender({ gateId: 'gate-1' }); }
    await act(async () => { finish(commentFixture()); await operation; });
    expect(onSaved).not.toHaveBeenCalled();
    if (mode === 'selection') { expect(hook.result.current.comments).toEqual([]); expect(hook.result.current.draft).toBeNull(); }
  });
  it.each(['AWAITING_ASSIGNEE_DECISION', 'AWAITING_FINAL_ASSIGNEE_DECISION'] as const)('uses server discussion rights in every open phase (%s)', async (phase) => {
    review.phase = phase;
    const { result } = await setup(); expect(result.current.canCreate).toBe(true);
  });
  it('does not silently send a reviewer request as assignee when its slot version is missing', async () => {
    review.permissions.reviewer_slot_version = null;
    const { result } = await setup(); expect(result.current.canCreate).toBe(true);
  });
  it.each([400, 403])('preserves a rejected draft for status%s without uncertain retry or successful entry', async (status) => {
    const { result } = await setup();
    vi.mocked(apiRequest).mockImplementation(async (_path, options) => {
      if (options?.method === 'POST') throw Object.assign(new Error('denied'), { status }); return [];
    });
    await act(async () => { await result.current.save(); });
    expect(result.current.canRetry).toBe(false); expect(result.current.comments).toEqual([]);
    expect(result.current.draft?.body).toBe('draft body'); expect(result.current.error?.message).toBe('denied');
  });
  it('preserves conflict guard when the visible comment refresh fails', async () => {
    const { result } = await setup();
    vi.mocked(apiRequest).mockImplementation(async (_path, options) => {
      throw Object.assign(new Error(options?.method === 'POST' ? 'stale' : 'read failed'), { status: options?.method === 'POST' ? 409 : 503 });
    });
    await act(async () => { await result.current.save(); });
    await act(async () => { await expect(result.current.refresh()).rejects.toThrow('read failed'); });
    expect(result.current.conflict).toBe(true); expect(result.current.canCreate).toBe(false);
    expect(result.current.draft?.body).toBe('draft body');
  });
  it('keeps server order and deduplicates same id, including identical timestamps', async () => {
    saved = [commentFixture({ id: 'b' }), commentFixture({ id: 'a' }), commentFixture({ id: 'b' })];
    const { result } = await setup(); expect(result.current.comments.map((comment) => comment.id)).toEqual(['a', 'b']);
  });
  it('orders Instants chronologically with missing fractions, nanosecond precision and equivalent-time id ties', async () => {
    saved = [
      commentFixture({ id: 'a-late', created_at: '2026-10-08T10:00:00.100000002Z' }),
      commentFixture({ id: 'z-early', created_at: '2026-10-08T10:00:00Z' }),
      commentFixture({ id: 'b-tie', created_at: '2026-10-08T10:00:00.1Z' }),
      commentFixture({ id: 'z-nano', created_at: '2026-10-08T10:00:00.100000001Z' }),
      commentFixture({ id: 'a-tie', created_at: '2026-10-08T10:00:00.100Z' }),
    ];
    const { result } = await setup();
    expect(result.current.comments.map((comment) => comment.id)).toEqual(['z-early', 'a-tie', 'b-tie', 'z-nano', 'a-late']);
    const receipt = commentFixture({ id: 'receipt', created_at: '2026-10-08T10:00:00.100000003Z' });
    vi.mocked(apiRequest).mockImplementation(async (_path, options) => options?.method === 'POST' ? receipt : saved);
    await act(async () => { await result.current.save(); await result.current.refresh(); });
    expect(result.current.comments.map((comment) => comment.id)).toEqual(['z-early', 'a-tie', 'b-tie', 'z-nano', 'a-late', 'receipt']);
  });
  it.each(['unmount', 'selection'] as const)('ignores modal refresh completion after %s across selection lifetimes', async (mode) => {
    let finish!: (value: boolean) => void;
    const onRefresh = vi.fn(() => new Promise<boolean>((resolve) => { finish = resolve; }));
    const hook = renderHook(({ gateId }) => useGateReviewComments({ gateId, enabled: true, review, canSend: true, onRefresh }), { initialProps: { gateId: 'gate-1' } });
    await waitFor(() => expect(hook.result.current.loading).toBe(false));
    act(() => { hook.result.current.open(selectionContext); hook.result.current.setBody('old draft'); });
    let operation!: Promise<boolean>;
    act(() => { operation = hook.result.current.refreshReview(); });
    expect(hook.result.current.refreshing).toBe(true);
    act(() => { hook.result.current.close(); });
    expect(hook.result.current.draft?.body).toBe('old draft');
    await expect(hook.result.current.refreshReview()).resolves.toBe(false);
    expect(onRefresh).toHaveBeenCalledTimes(1);
    expect(hook.result.current.canCreate).toBe(false);
    if (mode === 'unmount') hook.unmount(); else {
      hook.rerender({ gateId: 'gate-2' }); hook.rerender({ gateId: 'gate-1' });
      await waitFor(() => expect(hook.result.current.loading).toBe(false));
      act(() => { hook.result.current.open(selectionContext); hook.result.current.setBody('new draft'); });
    }
    await act(async () => { finish(false); expect(await operation).toBe(false); });
    if (mode === 'selection') {
      expect(hook.result.current.refreshFailed).toBe(false);
      expect(hook.result.current.refreshing).toBe(false);
      expect(hook.result.current.draft?.body).toBe('new draft');
    }
  });
  it('ignores stale selected GET responses across A-B-A and protects its newer history', async () => {
    const reads: Array<(comments: ReturnType<typeof commentFixture>[]) => void> = [];
    vi.mocked(apiRequest).mockImplementation(() => new Promise((resolve) => { reads.push(resolve); }));
    // Closed phase disables the polling scheduler, so exactly one GET belongs to each selection lifetime.
    review = reviewFixture({ phase: 'APPROVED' });
    const hook = renderHook(({ gateId }) => useGateReviewComments({ gateId, enabled: true, review, canSend: false }), { initialProps: { gateId: 'gate-1' } });
    await waitFor(() => expect(reads).toHaveLength(1));
    hook.rerender({ gateId: 'gate-2' });
    await waitFor(() => expect(reads).toHaveLength(2));
    hook.rerender({ gateId: 'gate-1' });
    await waitFor(() => expect(reads).toHaveLength(3));
    await act(async () => { reads[2]!([commentFixture({ id: 'new' })]); });
    await act(async () => { reads[0]!([commentFixture({ id: 'stale' })]); reads[1]!([commentFixture({ id: 'other' })]); });
    expect(hook.result.current.comments.map((comment) => comment.id)).toEqual(['new']);
  });

  it('does not continue list refresh after unmount while the saved-comment callback is pending', async () => {
    let finish!: () => void;
    const onSaved = vi.fn(() => new Promise<void>((resolve) => { finish = resolve; }));
    const hook = renderHook(() => useGateReviewComments({ gateId: 'gate-1', enabled: true, review, canSend: true, onSaved }));
    await waitFor(() => expect(hook.result.current.loading).toBe(false));
    act(() => { hook.result.current.open(selectionContext); hook.result.current.setBody('draft'); });
    let operation!: Promise<boolean>; act(() => { operation = hook.result.current.save(); });
    await waitFor(() => expect(onSaved).toHaveBeenCalledTimes(1));
    const reads = vi.mocked(apiRequest).mock.calls.filter(([,opts]) => opts?.method !== 'POST').length;
    hook.unmount();
    await act(async () => { finish(); expect(await operation).toBe(false); });
    expect(vi.mocked(apiRequest).mock.calls.filter(([,opts]) => opts?.method !== 'POST')).toHaveLength(reads);
  });

});

it('refreshes locally acknowledged root/reply names and retains missing acknowledgments and drafts', async () => {
  const root = commentFixture({ author_display_name: 'Before' });
  const reply = { id: 'mine', gate_id: 'gate-1', root_comment_id: 'server-1', author_user_id: 'author-id',
    author_username: 'original-login', author_display_name: 'Before', author_role: 'QA', body: 'answer',
    created_at: '2026-10-08T10:01:00Z', client_request_id: 'reply-key' };
  let postRoot = root; let postReply = reply;
  vi.mocked(apiRequest).mockImplementation(async (path, opts) => opts?.method === 'POST'
    ? (path.endsWith('/replies') ? postReply : postRoot) : saved);
  const { result } = await setup();
  await act(async () => { await result.current.save(); });
  act(() => result.current.setReplyBody('server-1', 'answer'));
  await act(async () => { await result.current.saveReply('server-1'); });
  postReply = { ...reply, id: 'local-reply', body: 'not in fetch', created_at: '2026-10-08T10:02:00Z' };
  act(() => result.current.setReplyBody('server-1', 'not in fetch'));
  await act(async () => { await result.current.saveReply('server-1'); });
  postRoot = commentFixture({ id: 'local-root', author_display_name: 'Before', created_at: '2026-10-08T10:03:00Z' });
  act(() => result.current.setGeneralBody('another message'));
  await act(async () => { await result.current.saveGeneral(); });
  act(() => {
    result.current.open(selectionContext); result.current.setBody('inline draft');
    result.current.setGeneralBody('general draft'); result.current.setReplyBody('server-1', 'reply draft');
  });
  saved = [{ ...root, author_display_name: 'После переименования', replies: [{ ...reply, author_display_name: 'После переименования' }] }];
  await act(async () => { await result.current.reload(); });
  expect(result.current.comments.map((message) => message.id)).toEqual(['server-1', 'local-root']);
  expect(result.current.comments[0]?.author_display_name).toBe('После переименования');
  expect(result.current.comments[0]?.replies?.map((message) => message.id)).toEqual(['mine', 'local-reply']);
  expect(result.current.comments[0]?.replies?.[0]?.author_display_name).toBe('После переименования');
  // A later lagging list must not resurrect stale metadata from the accepted cache.
  saved = [];
  await act(async () => { await result.current.reload(); });
  expect(result.current.comments[0]?.author_display_name).toBe('После переименования');
  expect(result.current.comments[0]?.replies?.[0]?.author_display_name).toBe('После переименования');
  expect(result.current.draft?.body).toBe('inline draft');
  expect(result.current.generalBody).toBe('general draft');
  expect(result.current.replyDrafts['server-1']).toBe('reply draft');
});

it('allows deleting only an owned message without replies and retains deletion across lagging reads', async () => {
  const reply: GateReviewReply = { id: 'other-reply', gate_id: 'gate-1', root_comment_id: 'server-1',
    author_user_id: 'other', author_username: 'other', author_role: 'QA', body: 'keep reply',
    created_at: '2026-10-08T10:01:00Z', client_request_id: 'reply-key' };
  const root = commentFixture({ replies: [reply] });
  saved = [root];
  const { result } = renderHook(() => useGateReviewComments({ gateId: 'gate-1', enabled: true, review, canSend: true,
    currentUserId: root.author_user_id }));
  await waitFor(() => expect(result.current.comments).toHaveLength(1));
  expect(result.current.canDelete(root)).toBe(true);
  expect(result.current.canDelete(reply)).toBe(false);
  vi.mocked(apiRequest).mockImplementation(async (_path, opts) => opts?.method === 'DELETE' ? undefined : saved);
  await act(async () => { expect(await result.current.deleteMessage(reply)).toBe(false); });
  await act(async () => { expect(await result.current.deleteMessage(root)).toBe(false); });
  expect(vi.mocked(apiRequest).mock.calls.filter(([, opts]) => opts?.method === 'DELETE')).toHaveLength(0);
  vi.mocked(apiRequest).mockImplementation(async (_path, opts) => opts?.method === 'DELETE' ? undefined
    : { comments: [{ ...root, replies: [] }], deleted_message_ids: [reply.id] });
  await act(async () => { await result.current.reload(); });
  await act(async () => { expect(await result.current.deleteMessage(result.current.comments[0]!)).toBe(true); });
  expect(result.current.comments).toHaveLength(0);
  expect(result.current.canDelete(root)).toBe(false);
  await act(async () => { await result.current.reload(); });
  expect(result.current.comments).toHaveLength(0);
});

it.each(['root', 'reply'] as const)('retains GET attribution when a delayed %s acknowledgment carries an older name', async (kind) => {
  const root = commentFixture({ author_display_name: 'Before' });
  const oldReply = { id: 'existing', gate_id: 'gate-1', root_comment_id: 'server-1', author_user_id: 'author-id',
    author_username: 'original-login', author_display_name: 'Before', author_role: 'QA', body: 'existing',
    created_at: '2026-10-08T10:01:00Z', client_request_id: 'existing-key' };
  const receipt = { ...oldReply, id: 'pending', body: 'pending', created_at: '2026-10-08T10:02:00Z', client_request_id: 'pending-key' };
  saved = kind === 'reply' ? [{ ...root, replies: [oldReply] }] : [];
  const { result } = await setup();
  let finish!: (value: unknown) => void;
  vi.mocked(apiRequest).mockImplementation(async (_path, opts) => opts?.method === 'POST'
    ? new Promise((resolve) => { finish = resolve; }) : saved);
  if (kind === 'reply') act(() => result.current.setReplyBody('server-1', 'pending'));
  let operation!: Promise<boolean>;
  act(() => { operation = kind === 'reply' ? result.current.saveReply('server-1') : result.current.save(); });
  saved = [{ ...root, author_display_name: 'After', replies: kind === 'reply'
    ? [{ ...oldReply, author_display_name: 'After' }, { ...receipt, author_display_name: 'After' }] : [] }];
  await act(async () => { await result.current.reload(); });
  saved = []; // The follow-up list can lag behind previously observed accepted messages.
  await act(async () => { finish(kind === 'reply' ? receipt : root); await operation; });
  expect(result.current.comments[0]?.author_display_name).toBe('After');
  if (kind === 'reply') {
    expect(result.current.comments[0]?.replies?.map((reply) => reply.author_display_name)).toEqual(['After', 'After']);
  }
  await act(async () => { await result.current.reload(); });
  expect(result.current.comments[0]?.author_display_name).toBe('After');
  if (kind === 'reply') expect(result.current.comments[0]?.replies?.map((reply) => reply.author_display_name)).toEqual(['After', 'After']);
});

it('retains an uncertain reply separately from an edited draft until exact replay succeeds', async () => {
  saved = [commentFixture()]; const { result } = await setup();
  act(() => result.current.setReplyBody('server-1', 'answer'));
  vi.mocked(apiRequest).mockImplementation(async (_path, opts) => {
    if (opts?.method === 'POST') throw new TypeError('network'); return saved;
  });
  await act(async () => { await result.current.saveReply('server-1'); });
  act(() => {
    result.current.setReplyBody('other', 'another thread');
    result.current.setReplyBody('server-1', 'changed answer');
  });
  await act(async () => { expect(await result.current.saveReply('server-1')).toBe(false); });
  const posts = () => vi.mocked(apiRequest).mock.calls.filter(([,o]) => o?.method === 'POST');
  expect(posts()).toHaveLength(1);
  vi.mocked(apiRequest).mockImplementation(async (_path, opts) => opts?.method === 'POST'
    ? { id: 'reply-1', gate_id: 'gate-1', root_comment_id: 'server-1', author_user_id: 'u',
      author_username: 'qa', author_role: 'QA', body: 'answer', created_at: '2026-10-08T10:01:00Z', client_request_id: 'r' }
    : saved);
  await act(async () => { expect(await result.current.retryReply('server-1')).toBe(true); });
  expect(posts()[1]?.[1]).toEqual(posts()[0]?.[1]);
  expect(result.current.replyDrafts['server-1']).toBe('changed answer');
  expect(result.current.replyDrafts.other).toBe('another thread');
  expect(result.current.comments[0]?.replies?.[0]?.body).toBe('answer');
  await act(async () => { await result.current.saveReply('server-1'); });
  expect(JSON.parse(String(posts()[2]?.[1]?.body)).body).toBe('changed answer');
  expect(posts()[2]?.[1]?.headers).not.toEqual(posts()[0]?.[1]?.headers);
});

it('merges a saved reply with later replies from collaborators', async () => {
  saved = [commentFixture()]; const { result } = await setup();
  const reply = { id: 'mine', root_comment_id: 'server-1', body: 'answer', created_at: 'now' };
  vi.mocked(apiRequest).mockImplementation(async (_path, opts) => opts?.method === 'POST' ? reply : saved);
  act(() => result.current.setReplyBody('server-1', 'answer'));
  await act(async () => { await result.current.saveReply('server-1'); });
  saved = [{ ...commentFixture(), replies: [reply, { ...reply, id: 'theirs', body: 'later' }] }] as typeof saved;
  await act(async () => { await result.current.reload(); });
  expect(result.current.comments[0]?.replies?.map((message) => message.body)).toEqual(['answer', 'later']);
});

it('retains a conflicted reply until deliberate refresh and then uses a new request id', async () => {
  saved = [commentFixture()]; const { result, onConflict } = await setup();
  act(() => result.current.setReplyBody('server-1', 'answer'));
  vi.mocked(apiRequest).mockImplementation(async (_path, opts) => {
    if (opts?.method === 'POST') throw Object.assign(new Error('closed'), { status: 409 }); return saved;
  });
  await act(async () => { await result.current.saveReply('server-1'); });
  expect(result.current.replyDrafts['server-1']).toBe('answer'); expect(onConflict).toHaveBeenCalled();
  await act(async () => { await result.current.saveReply('server-1'); });
  expect(vi.mocked(apiRequest).mock.calls.filter(([,o]) => o?.method === 'POST')).toHaveLength(1);
  await act(async () => { await result.current.refresh(); await result.current.saveReply('server-1'); });
  await act(async () => { await result.current.saveReply('server-1'); });
  const posts = vi.mocked(apiRequest).mock.calls.filter(([,o]) => o?.method === 'POST');
  expect(posts).toHaveLength(2); expect(posts[0]?.[1]?.headers).not.toEqual(posts[1]?.[1]?.headers);
});
it('forbids new replies when discussion permission is absent', async () => {
  review.permissions.can_comment = false; const { result } = await setup();
  act(() => result.current.setReplyBody('server-1', 'answer'));
  await act(async () => { expect(await result.current.saveReply('server-1')).toBe(false); });
  expect(result.current.replyDrafts['server-1']).toBe('answer');
  expect(vi.mocked(apiRequest).mock.calls.some(([,o]) => o?.method === 'POST')).toBe(false);
});

it('keeps an exact uncertain replay separate from an edited closed-gate draft', async () => {
  saved = [commentFixture()]; const { result, rerender } = await setup();
  act(() => result.current.setReplyBody('server-1', 'original'));
  vi.mocked(apiRequest).mockImplementation(async (_path, opts) => { if (opts?.method === 'POST') throw new TypeError('network'); return saved; });
  await act(async () => { await result.current.saveReply('server-1'); });
  act(() => result.current.setReplyBody('server-1', 'edited'));
  review = activeReviewFixture({ phase: 'APPROVED' }); review.permissions.can_comment = false; rerender();
  expect(result.current.replyCanRetry['server-1']).toBe(true);
  await act(async () => { await result.current.retryReply('server-1'); });
  const posts = vi.mocked(apiRequest).mock.calls.filter(([,o]) => o?.method === 'POST');
  expect(posts[0]?.[1]).toEqual(posts[1]?.[1]);
  expect(result.current.replyDrafts['server-1']).toBe('edited');
});
it('sorts merged replies by nanosecond timestamp and id', async () => {
  const reply = { gate_id: 'gate-1', root_comment_id: 'server-1', author_user_id: 'u', author_username: 'u', author_role: 'QA', body: 'answer', client_request_id: 'r' };
  saved = [{ ...commentFixture(), replies: [{ ...reply, id: 'b', created_at: '2026-10-08T10:00:00.000000002Z' }, { ...reply, id: 'a', created_at: '2026-10-08T10:00:00.000000001Z' }] }];
  const { result } = await setup();
  expect(result.current.comments[0]?.replies?.map((message) => message.id)).toEqual(['a', 'b']);
});


describe('general discussion roots', () => {
  it('sends only body and request id without stealing the inline draft', async () => {
    const { result } = await setup();
    act(() => result.current.setGeneralBody('general question'));
    await act(async () => { await result.current.saveGeneral(); });
    const command = JSON.parse(String(vi.mocked(apiRequest).mock.calls.find(([, options]) => options?.method === 'POST')?.[1]?.body));
    expect(Object.keys(command).sort()).toEqual(['body', 'client_request_id']);
    expect(command.body).toBe('general question');
    expect(result.current.generalBody).toBe('');
    expect(result.current.generalSavedVersion).toBe(1);
    expect(result.current.draft?.body).toBe('draft body');
  });
  it('keeps general and code uncertain requests isolated and replays exact originals after closure', async () => {
    const { result, rerender } = await setup();
    vi.mocked(apiRequest).mockImplementation(async (_path, options) => {
      if (options?.method === 'POST') throw new TypeError('lost response');
      return [];
    });
    act(() => result.current.setGeneralBody('original general'));
    await act(async () => { await result.current.saveGeneral(); });
    expect(result.current.generalCanRetry).toBe(true);
    expect(result.current.error).toBeNull();
    await act(async () => { await result.current.save(); });
    expect(result.current.canRetry).toBe(true);
    act(() => { result.current.setGeneralBody('new general draft'); result.current.setBody('new inline draft'); });
    review = activeReviewFixture({ phase: 'APPROVED' }); rerender();
    expect(result.current.canCreateGeneral).toBe(false);
    vi.mocked(apiRequest).mockImplementation(async (_path, options) => options?.method === 'POST' ? commentFixture() : []);
    await act(async () => { await result.current.retryGeneral(); await result.current.retry(); });
    const posts = vi.mocked(apiRequest).mock.calls.filter(([, options]) => options?.method === 'POST');
    expect(posts[2]?.[1]).toEqual(posts[0]?.[1]);
    expect(posts[3]?.[1]).toEqual(posts[1]?.[1]);
    expect(result.current.generalBody).toBe('new general draft');
    expect(result.current.draft?.body).toBe('new inline draft');
  });
  it('retains a rejected general draft with visible error and blocks fresh commands after conflict', async () => {
    const { result } = await setup();
    act(() => result.current.setGeneralBody('retained'));
    vi.mocked(apiRequest).mockImplementation(async (_path, options) => {
      if (options?.method === 'POST') throw Object.assign(new Error('gate changed'), { status: 409 });
      return [];
    });
    await act(async () => { await result.current.saveGeneral(); });
    expect(result.current.generalBody).toBe('retained');
    expect(result.current.generalError?.message).toBe('gate changed');
    expect(result.current.generalCanRetry).toBe(false);
    expect(result.current.canCreateGeneral).toBe(false);
    await act(async () => { await result.current.refresh(); });
    expect(result.current.canCreateGeneral).toBe(true);
  });
});

it.each(['root', 'reply'] as const)('does not replay an uncertain %s under another actor session', async (kind) => {
  saved = [commentFixture()];
  const { result, rerender } = renderHook(({ actorId }) => useGateReviewComments({ gateId: 'gate-1',
    enabled: true, review, canSend: true, actorId }), { initialProps: { actorId: 'session-a' } });
  await waitFor(() => expect(result.current.loading).toBe(false));
  act(() => {
    if (kind === 'root') { result.current.open(selectionContext); result.current.setBody('old actor'); }
    else result.current.setReplyBody('server-1', 'old actor');
  });
  vi.mocked(apiRequest).mockImplementation(async (_path, options) => {
    if (options?.method === 'POST') throw new TypeError('uncertain response');
    return saved;
  });
  await act(async () => { if (kind === 'root') await result.current.save(); else await result.current.saveReply('server-1'); });
  rerender({ actorId: 'session-b' });
  await act(async () => { if (kind === 'root') await result.current.retry(); else await result.current.retryReply('server-1'); });
  expect(vi.mocked(apiRequest).mock.calls.filter(([, options]) => options?.method === 'POST')).toHaveLength(1);
  expect(result.current.canRetry).toBe(false);
  expect(result.current.replyCanRetry['server-1']).not.toBe(true);
});

it.each(['root', 'reply'] as const)('does not merge an old actor %s acknowledgment after session change', async (kind) => {
  saved = [commentFixture()];
  let finish!: (value: unknown) => void;
  const { result, rerender } = renderHook(({ actorId }) => useGateReviewComments({ gateId: 'gate-1',
    enabled: true, review, canSend: true, actorId }), { initialProps: { actorId: 'session-a' } });
  await waitFor(() => expect(result.current.loading).toBe(false));
  act(() => {
    if (kind === 'root') { result.current.open(selectionContext); result.current.setBody('old actor'); }
    else result.current.setReplyBody('server-1', 'old actor');
  });
  vi.mocked(apiRequest).mockImplementation(async (_path, options) => options?.method === 'POST'
    ? new Promise((resolve) => { finish = resolve; }) : saved);
  let operation!: Promise<boolean>;
  act(() => { operation = kind === 'root' ? result.current.save() : result.current.saveReply('server-1'); });
  rerender({ actorId: 'session-b' });
  await act(async () => { finish(kind === 'root' ? commentFixture({ id: 'late-old-actor' })
    : { id: 'late-old-actor', root_comment_id: 'server-1', body: 'old actor', created_at: 'now' }); await operation; });
  expect(result.current.comments.some((root) => root.id === 'late-old-actor'
    || root.replies?.some((reply) => reply.id === 'late-old-actor'))).toBe(false);
});
});

describe('useReworkComments.test', () => {
const reply = (id: string): GateReviewReply => ({ id, gate_id: 'gate-1', root_comment_id: 'root',
  author_user_id: 'u', author_username: 'reviewer', author_role: 'QA', body: `reply ${id}`,
  created_at: '2026-10-19T10:00:00Z', client_request_id: id });
const root = commentFixture({ id: 'root', body: 'root context', replies: [reply('one'), reply('two')] });

describe('rework comment selection', () => {
  it('keeps reason choices over polling independently of file choices and resets for another actor or gate', () => {
    const base = activeReviewFixture().slots[0]!;
    const slots = [{ ...base, id: 'reason', status: 'REWORK_REQUESTED' as const, decision_comment: 'Reviewer reason' }];
    const { result, rerender } = renderHook(({ actorId, gateId, reviewerSlots }) => useReworkComments({ comments: [root], actorId, gateId, reviewerSlots }),
      { initialProps: { actorId: 'owner', gateId: 'gate-1', reviewerSlots: slots } });
    expect(result.current.selectedReasonIds).toEqual(new Set(['reason']));
    act(() => result.current.toggleReason('reason', false));
    rerender({ actorId: 'owner', gateId: 'gate-1', reviewerSlots: slots.map(slot => ({ ...slot, reviewer_display_name: 'Current name' })) });
    expect(result.current.selectedReasonIds.size).toBe(0);
    expect(result.current.allSelected).toBe(true);
    act(() => { result.current.toggleAll(false); result.current.toggleReason('reason', true); });
    expect(result.current.selectedIds.size).toBe(0);
    expect(result.current.selectedReasonIds).toEqual(new Set(['reason']));
    act(() => result.current.toggleReason('reason', false));
    rerender({ actorId: 'other', gateId: 'gate-1', reviewerSlots: slots });
    expect(result.current.selectedReasonIds).toEqual(new Set(['reason']));
    act(() => result.current.toggleReason('reason', false));
    rerender({ actorId: 'other', gateId: 'gate-2', reviewerSlots: slots });
    expect(result.current.selectedReasonIds).toEqual(new Set(['reason']));
  });

  it('selects only valid code branches and supports whole branch and partial reply choices', () => {
    const { result } = renderHook(() => useReworkComments({ gateId: 'gate-1', actorId: 'owner',
      comments: [root, generalCommentFixture(), commentFixture({ id: 'invalid', file_path: null })] }));
    expect(result.current.comments.map((c) => c.id)).toEqual(['root']);
    expect([...result.current.selectedIds]).toEqual(['root', 'one', 'two']);
    act(() => result.current.toggle('one', false));
    expect(reworkBranchState(root, result.current.selectedIds)).toEqual({ checked: false, indeterminate: true });
    expect(result.current.selectedIds.has('root')).toBe(true);
    // Снятие всех ответов не снимает корень: он остаётся выбранным и в инструкции.
    act(() => result.current.toggle('two', false));
    expect([...result.current.selectedIds]).toEqual(['root']);
    expect(reworkBranchState(root, result.current.selectedIds)).toEqual({ checked: true, indeterminate: false });
    expect(composeCommentReworkInstruction('', result.current.comments, result.current.selectedIds)).toContain('root context');
    act(() => result.current.toggle('root', true));
    expect(reworkBranchState(root, result.current.selectedIds)).toEqual({ checked: true, indeterminate: false });
    act(() => result.current.toggle('root', false));
    expect(result.current.selectedIds.size).toBe(0);
  });

  it('unchecking the only reply keeps the root checkbox on', () => {
    const single = commentFixture({ id: 'root', body: 'root context', replies: [reply('only')] });
    const { result } = renderHook(() => useReworkComments({ gateId: 'gate-1', actorId: 'owner', comments: [single] }));
    expect([...result.current.selectedIds]).toEqual(['root', 'only']);
    act(() => result.current.toggle('only', false));
    expect([...result.current.selectedIds]).toEqual(['root']);
    expect(reworkBranchState(single, result.current.selectedIds)).toEqual({ checked: true, indeterminate: false });
    // Ветка снимается целиком только явным кликом по корню.
    act(() => result.current.toggle('root', false));
    expect(result.current.selectedIds.size).toBe(0);
  });

  it('preserves excluded branches over polling and resets for actor or gate changes', () => {
    const singleton = commentFixture({ id: 'single' });
    const { result, rerender } = renderHook(({ comments, actorId, gateId }) => useReworkComments({ comments, actorId, gateId }),
      { initialProps: { comments: [root, singleton], actorId: 'owner', gateId: 'gate-1' } });
    act(() => result.current.toggleAll(false));
    rerender({ comments: [{ ...root, replies: [...root.replies!, reply('new')] }, singleton], actorId: 'owner', gateId: 'gate-1' });
    expect([...result.current.selectedIds]).toEqual([]);
    act(() => result.current.toggle('single', true));
    expect(result.current.selectedIds.has('single')).toBe(true);
    rerender({ comments: [root, singleton], actorId: 'other', gateId: 'gate-1' });
    expect(result.current.allSelected).toBe(true);
    act(() => result.current.toggleAll(false));
    rerender({ comments: [root, singleton], actorId: 'other', gateId: 'gate-2' });
    expect(result.current.allSelected).toBe(true);
  });

  it('keeps an excluded root out of the instruction when its first reply arrives', () => {
    const single: typeof root = { ...root, replies: [] };
    const { result, rerender } = renderHook(({ comments }) => useReworkComments({ comments, gateId: 'gate-1', actorId: 'owner' }),
      { initialProps: { comments: [single] } });
    act(() => result.current.toggle('root', false));
    rerender({ comments: [{ ...root, replies: [reply('first')] }] });
    expect(result.current.selectedIds.size).toBe(0);
    expect(composeCommentReworkInstruction('', result.current.comments, result.current.selectedIds)).toBe('');
    act(() => result.current.toggle('first', true));
    // Корень остаётся явно исключённым: выбран только ответ (корень попадёт в текст инструкции как контекст).
    expect([...result.current.selectedIds]).toEqual(['first']);
    rerender({ comments: [{ ...root, replies: [reply('first'), reply('later')] }] });
    expect(reworkBranchState(result.current.comments[0]!, result.current.selectedIds)).toEqual({ checked: false, indeterminate: true });
    expect(result.current.selectedIds.has('later')).toBe(false);
    act(() => result.current.toggle('root', true));
    rerender({ comments: [{ ...root, replies: [reply('first'), reply('later'), reply('after-select')] }] });
    expect(result.current.allSelected).toBe(true);
  });

  it('composes manual text and selected replies with root context and code attribution', () => {
    const instruction = composeCommentReworkInstruction('  Manual instruction  ', [root, generalCommentFixture()], new Set(['root', 'two']));
    expect(instruction).toContain('Manual instruction');
    expect(instruction).toContain('backend/src/a.ts');
    expect(instruction).toContain('BASE');
    expect(instruction).toContain('L1:1–L1:4');
    expect(instruction).toContain('root context');
    expect(instruction).toContain('reply two');
    expect(instruction).not.toContain('reply one');
    expect(instruction).not.toContain('general topic');
    expect(composeCommentReworkInstruction('  ', [root], new Set())).toBe('');
  });
});
});

describe('persisted artifact comments', () => {
  const artifactContext = { workspace_path: '.hgsdlc/nodes/report/attempt-1/report.md', content_sha256: 'a'.repeat(64), producer_attempt_no: 1 };
  const artifactSelection = { contextType: 'RUN_ARTIFACT' as const, artifactContext, sourceKey: 'gate:gate-1', diffSide: 'HEAD' as const,
    range: selectionContext.range, selectedText: 'old' };
  beforeEach(() => { vi.mocked(apiRequest).mockReset(); vi.mocked(apiRequest).mockImplementation(async (_path, opts) => opts?.method === 'POST' ? commentFixture() : []); });
  it('sends only path and displayed checksum with common selection fields', async () => {
    const { result } = renderHook(() => useGateReviewComments({ gateId: 'gate-1', enabled: true, review: activeReviewFixture(), canSend: true }));
    await waitFor(() => expect(result.current.loading).toBe(false));
    act(() => { result.current.open(artifactSelection); result.current.setBody('artifact feedback'); });
    await act(async () => { await result.current.save(); });
    const post = vi.mocked(apiRequest).mock.calls.find(([, options]) => options?.method === 'POST');
    const body = JSON.parse(String(post?.[1]?.body));
    expect(body.artifact_context).toEqual({ workspace_path: artifactContext.workspace_path, content_sha256: artifactContext.content_sha256 });
    expect(body).not.toHaveProperty('repository_alias'); expect(body).not.toHaveProperty('diff_side');
    expect(body.selected_text).toBe('old');
  });
  it('keeps a stale-source draft distinct from permission conflicts and leaves replies available', async () => {
    const onConflict = vi.fn();
    const { result } = renderHook(() => useGateReviewComments({ gateId: 'gate-1', enabled: true, review: activeReviewFixture(), canSend: true, onConflict, onSourceRefresh: async () => true }));
    await waitFor(() => expect(result.current.loading).toBe(false));
    act(() => { result.current.open(artifactSelection); result.current.setBody('keep draft'); });
    vi.mocked(apiRequest).mockRejectedValueOnce(Object.assign(new Error('STALE_ARTIFACT_SOURCE: source changed'), { status: 409 }));
    await act(async () => { await result.current.save(); });
    expect(result.current.draft?.body).toBe('keep draft');
    expect(result.current.sourceConflict).toBe(true); expect(result.current.conflict).toBe(false);
    expect(result.current.canCreate).toBe(false); expect(result.current.canCreateReply).toBe(true);
    expect(onConflict).not.toHaveBeenCalled();
    await act(async () => { await result.current.rebindSource(); });
    expect(result.current.rebinding).toBe(true);
    expect(result.current.draft?.context).toEqual(artifactSelection);
    act(() => result.current.open({ ...artifactSelection, artifactContext: { ...artifactContext, content_sha256: 'b'.repeat(64) }, selectedText: 'new' }));
    expect(result.current.draft?.body).toBe('keep draft');
    expect(result.current.draft?.context.selectedText).toBe('new');
    expect(result.current.sourceConflict).toBe(false);
  });
  it('rejects a late selection emitted by a previous gate Source', async () => {
    const { result } = renderHook(() => useGateReviewComments({ gateId: 'gate-2', enabled: true, review: activeReviewFixture({ gate_id: 'gate-2' }), canSend: true }));
    await waitFor(() => expect(result.current.loading).toBe(false));
    act(() => result.current.open(artifactSelection));
    expect(result.current.draft).toBeNull();
  });
  it('uses input permissions without loading an approval review', async () => {
    const { result } = renderHook(() => useGateReviewComments({ gateId: 'gate-1', enabled: true, review: null,
      input: { gate_id: 'gate-1', phase: 'AWAITING_INPUT', permissions: { can_comment: true } }, canSend: true }));
    await waitFor(() => expect(result.current.loading).toBe(false));
    expect(result.current.canCreate).toBe(true);
    act(() => { result.current.open(artifactSelection); result.current.setBody('input feedback'); });
    await act(async () => { await result.current.save(); });
    expect(vi.mocked(apiRequest).mock.calls.some(([, options]) => options?.method === 'POST')).toBe(true);
  });
});

describe('input discussion refresh lifetime', () => {
  it('preserves a frozen stale draft through permissions refresh and explicit rebind', async () => {
    authState.user = { roles: ['ADMIN'] };
    const inputGate = { gate_id: 'gate-1', gate_kind: 'human_input', status: 'awaiting_input', resource_version: 3, payload: {} };
    let stale = true;
    vi.mocked(apiRequest).mockReset();
    vi.mocked(apiRequest).mockImplementation(async (path, options) => {
      if (path === '/runs/run-1') return { run_id: 'run-1', status: 'waiting_gate', current_gate: inputGate };
      if (path === '/runtime/gates/gate-1/permissions') return inputPermissionsFixture({ permissions: { can_view_code: true, can_submit: true, can_rework: true, can_comment: true } });
      if (path.endsWith('/changes')) return {};
      if (path.endsWith('/review-comments')) {
        if (options?.method === 'POST' && stale) throw Object.assign(new Error('STALE_ARTIFACT_SOURCE: changed'), { status: 409 });
        return options?.method === 'POST' ? commentFixture() : [];
      }
      throw new Error(path);
    });
    const { result } = renderHook(() => useGate({ runId: 'run-1', gateId: 'gate-1', onSourceRefresh: async () => true }));
    await waitFor(() => expect(result.current.comments.canCreate).toBe(true));
    const context = { contextType: 'RUN_ARTIFACT' as const, sourceKey: 'gate:gate-1', artifactContext: { workspace_path: '.hgsdlc/report.md', content_sha256: 'a'.repeat(64) },
      diffSide: 'HEAD' as const, range: selectionContext.range, selectedText: 'old' };
    act(() => { result.current.comments.open(context); result.current.comments.setBody('preserved input draft'); });
    await act(async () => { await result.current.comments.save(); });
    expect(result.current.comments.sourceConflict).toBe(true);
    await act(async () => { await result.current.comments.rebindSource(); });
    expect(result.current.comments.rebinding).toBe(true);
    expect(result.current.comments.draft?.body).toBe('preserved input draft');
    expect(result.current.comments.draft?.context.selectedText).toBe('old');
    act(() => result.current.comments.open({ ...context, selectedText: 'new', artifactContext: { ...context.artifactContext, content_sha256: 'b'.repeat(64) } }));
    expect(result.current.comments.draft?.body).toBe('preserved input draft');
    stale = false;
    await act(async () => { await result.current.comments.save(); });
    expect(result.current.comments.draft).toBeNull();
    expect(vi.mocked(apiRequest).mock.calls.some(([path]) => path.endsWith('/review'))).toBe(false);
  });
});
