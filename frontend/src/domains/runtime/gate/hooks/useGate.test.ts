import { inputPermissionsFixture } from '../testing/inputPermissionsFixture';
import { reviewFixture } from '../testing/reviewFixtures';
import { describe, it, expect, vi, beforeEach } from 'vitest';
import { renderHook, act, waitFor } from '@testing-library/react';
import { message } from '@shared/ui/notifications';
import { apiRequest } from '@shared/api/request';
import { useGate } from './useGate';

vi.mock('@shared/api/request', () => ({ apiRequest: vi.fn() }));
vi.mock('@shared/auth/AuthContext', () => ({
  useAuth: () => ({ user: { roles: ['PLATFORM_OPERATOR'] }, loading: false }),
}));

// В v1 useGate шёл в gateCodeDataSource.submitBuffer для submitInput. В v2 useGateActions
// использует gateApi.submitInput → apiRequest напрямую. Поэтому createGateCodeDataSource
// достаточно экспортировать как noop-фабрику — реальный submitBuffer в тестах не вызывается.
vi.mock('@domains/runtime/code', () => ({
  createGateCodeDataSource: () => ({
    fullTree: false,
    loadChanges: vi.fn().mockResolvedValue({ changes: [], files_changed: 0 }),
    loadDiff: vi.fn(),
    loadFile: vi.fn(),
    submitBuffer: vi.fn(),
  }),
  matchesAnyEditablePath: (path: string, patterns: string[]) =>
    Array.isArray(patterns) && patterns.some((p) => p === path),
  matchesEditablePath: (path: string, pattern: string) => path === pattern,
  encodeBase64: (s: string) => btoa(unescape(encodeURIComponent(s))),
}));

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
