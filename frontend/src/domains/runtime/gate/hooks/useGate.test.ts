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
  status: 'awaiting_decision', assignee_role: '', resource_version: 3,
  payload: { user_instructions: 'r', human_input_artifacts: [] },
};

function mockApi(gate: GateLike = APPROVAL_GATE, runOverrides: Record<string, unknown> = {}): void {
  vi.mocked(apiRequest).mockImplementation(async (path) => {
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
    if (path === '/gates/gate-1/approve') return {};
    if (path === '/gates/gate-1/request-rework') return {};
    if (path === '/gates/gate-1/submit-input') return {};
    if (path === '/gates/gate-1/takeover/start') return {};
    if (path === '/gates/gate-1/takeover/continue') return {};
    if (path === '/gates/gate-1/chat') return [];
    if (path.startsWith('/gates/gate-1/chat/models')) {
      return {
        current_model_id: 'acp-gpt',
        current_session_id: path.includes('session_id=session-first') ? 'session-first' : 'session-latest',
        available_models: [
          { model_id: 'acp-gpt', name: 'ACP GPT', description: 'reported by runtime' },
          { model_id: 'acp-fast', name: 'ACP Fast', description: 'fast model' },
        ],
        available_sessions: [
          {
            session_id: 'session-first',
            node_execution_id: 'exec-1',
            node_id: 'ai-propose',
            attempt_no: 1,
            started_at: '2026-07-16T10:00:00Z',
            label: 'ai-propose · attempt 1 · session-',
          },
          {
            session_id: 'session-latest',
            node_execution_id: 'exec-2',
            node_id: 'ai-review',
            attempt_no: 2,
            started_at: '2026-07-16T10:05:00Z',
            label: 'ai-review · attempt 2 · session-',
          },
        ],
      };
    }
    if (path === '/gates/gate-1/ask') return { answer: 'A' };
    throw new Error(`unexpected ${path}`);
  });
}

describe('useGate', () => {
  beforeEach(() => {
    vi.mocked(apiRequest).mockReset();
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

  it('submitInput блокирует отправку и называет необизменённые обязательные файлы', async () => {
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
      if (path === '/runs/run-1') return { run_id: 'run-1', status: 'waiting_gate', ai_session_mode: 'shared_run_session', current_gate: inputGate };
      if (path === '/gates/gate-1/changes') return { git_changes: [{ path: 'docs/demo/diagram.mmd', status: 'untracked' }], git_summary: { files_changed: 1, added_lines: 0, removed_lines: 0 } };
      return {};
    });
    const warnSpy = vi.spyOn(message, 'warning').mockImplementation(() => {});
    const { result } = renderHook(() => useGate({ runId: 'run-1', gateId: 'gate-1', onResolved: vi.fn() }));
    await waitFor(() => expect(result.current.gate?.gate_id).toBe('gate-1'));

    await act(async () => { await result.current.submitInput(); });

    // отправки не было + предупреждение назвало файл
    expect(vi.mocked(apiRequest).mock.calls.some(([p]) => p === '/gates/gate-1/submit-input')).toBe(false);
    expect(warnSpy).toHaveBeenCalledWith(expect.stringContaining('docs/demo/diagram.mmd'));
    warnSpy.mockRestore();
  });

  it('submitInput поясняет, что у гейта нет редактируемых артефактов', async () => {
    const inputGate = {
      gate_id: 'gate-1', run_id: 'run-1', gate_kind: 'human_input',
      status: 'awaiting_input', assignee_role: '', resource_version: 1,
      payload: { user_instructions: 'fill', human_input_artifacts: [] },
    };
    vi.mocked(apiRequest).mockImplementation(async (path) => {
      if (path === '/runs/run-1') return { run_id: 'run-1', status: 'waiting_gate', ai_session_mode: 'shared_run_session', current_gate: inputGate };
      if (path === '/gates/gate-1/changes') return { git_changes: [{ path: 'src/demo/Sample.java', status: 'modified' }], git_summary: { files_changed: 1, added_lines: 0, removed_lines: 0 } };
      return {};
    });
    const warnSpy = vi.spyOn(message, 'warning').mockImplementation(() => {});
    const { result } = renderHook(() => useGate({ runId: 'run-1', gateId: 'gate-1', onResolved: vi.fn() }));
    await waitFor(() => expect(result.current.gate?.gate_id).toBe('gate-1'));

    await act(async () => { await result.current.submitInput(); });

    expect(vi.mocked(apiRequest).mock.calls.some(([p]) => p === '/gates/gate-1/submit-input')).toBe(false);
    expect(warnSpy).toHaveBeenCalledWith(expect.stringContaining('нет редактируемых артефактов'));
    warnSpy.mockRestore();
  });

  it('approve шлёт POST с expected_gate_version и зовёт onResolved', async () => {
    mockApi();
    const onResolved = vi.fn();
    const { result } = renderHook(() => useGate({ runId: 'run-1', gateId: 'gate-1', onResolved }));
    await waitFor(() => expect(result.current.gate).toBeTruthy());
    await act(async () => { await result.current.approve(); });
    const call = vi.mocked(apiRequest).mock.calls.find((c) => c[0] === '/gates/gate-1/approve');
    const opts = call?.[1] as { body?: string } | undefined;
    expect(JSON.parse(opts?.body ?? '{}')).toMatchObject({ expected_gate_version: 3, reviewed_artifact_version_ids: [] });
    expect(onResolved).toHaveBeenCalled();
  });

  it('requestRework мержит инструкцию, keep_changes и session_policy', async () => {
    mockApi();
    const { result } = renderHook(() => useGate({ runId: 'run-1', gateId: 'gate-1', onResolved: vi.fn() }));
    await waitFor(() => expect(result.current.gate).toBeTruthy());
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
    await waitFor(() => expect(result.current.isInput).toBe(true));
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

  it('sendChatMessage добавляет ответ агента', async () => {
    mockApi();
    const { result } = renderHook(() => useGate({ runId: 'run-1', gateId: 'gate-1', onResolved: vi.fn() }));
    await waitFor(() => expect(result.current.gate).toBeTruthy());
    act(() => { result.current.setChatInput('why?'); });
    await act(async () => { await result.current.sendChatMessage(); });
    expect(result.current.chatHistory.some((m) => m.role === 'agent' && m.content === 'A')).toBe(true);
  });

  it('openChat грузит модели из ACP runtime и выбирает текущую', async () => {
    mockApi();
    const { result } = renderHook(() => useGate({ runId: 'run-1', gateId: 'gate-1', onResolved: vi.fn() }));
    await waitFor(() => expect(result.current.gate).toBeTruthy());

    await act(async () => { await result.current.openChat(); });

    expect(apiRequest).toHaveBeenCalledWith('/gates/gate-1/chat/models');
    expect(result.current.chatModelOptions).toEqual([
      { model_id: 'acp-gpt', name: 'ACP GPT', description: 'reported by runtime' },
      { model_id: 'acp-fast', name: 'ACP Fast', description: 'fast model' },
    ]);
    expect(result.current.chatModel).toBe('acp-gpt');
  });

  it('openChat загружает доступные agent sessions и выбирает current_session_id', async () => {
    mockApi();
    const { result } = renderHook(() => useGate({ runId: 'run-1', gateId: 'gate-1', onResolved: vi.fn() }));
    await waitFor(() => expect(result.current.gate).toBeTruthy());

    await act(async () => { await result.current.openChat(); });

    expect(apiRequest).toHaveBeenCalledWith('/gates/gate-1/chat/models');
    expect(result.current.chatSession).toBe('session-latest');
    expect(result.current.chatSessionOptions).toEqual([
      expect.objectContaining({ session_id: 'session-first', node_id: 'ai-propose', attempt_no: 1 }),
      expect.objectContaining({ session_id: 'session-latest', node_id: 'ai-review', attempt_no: 2 }),
    ]);
  });

  it('sendChatMessage отправляет выбранный session_id вместе с вопросом', async () => {
    mockApi();
    const { result } = renderHook(() => useGate({ runId: 'run-1', gateId: 'gate-1', onResolved: vi.fn() }));
    await waitFor(() => expect(result.current.gate).toBeTruthy());

    await act(async () => { await result.current.openChat(); });
    act(() => {
      result.current.setChatSession('session-first');
      result.current.setChatInput('why this node?');
    });
    await act(async () => { await result.current.sendChatMessage(); });

    expect(apiRequest).toHaveBeenCalledWith('/gates/gate-1/ask', expect.objectContaining({
      method: 'POST',
      body: JSON.stringify({
        question: 'why this node?',
        model: 'acp-gpt',
        session_id: 'session-first',
      }),
    }));
  });

  it('changeChatSession перечитывает models для выбранной session', async () => {
    mockApi();
    const { result } = renderHook(() => useGate({ runId: 'run-1', gateId: 'gate-1', onResolved: vi.fn() }));
    await waitFor(() => expect(result.current.gate).toBeTruthy());

    await act(async () => { await result.current.openChat(); });
    await act(async () => { await result.current.changeChatSession('session-first'); });

    expect(apiRequest).toHaveBeenCalledWith('/gates/gate-1/chat/models?session_id=session-first');
    expect(result.current.chatSession).toBe('session-first');
  });
});
