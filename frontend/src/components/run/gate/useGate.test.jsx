import { describe, it, expect, vi, beforeEach } from 'vitest';
import { renderHook, act, waitFor } from '@testing-library/react';
import { message } from '../../../ui/notifications.js';
import { apiRequest } from '../../../api/request.js';
import { useGate } from './useGate.js';

vi.mock('../../../api/request.js', () => ({ apiRequest: vi.fn() }));
vi.mock('../../../auth/AuthContext.jsx', () => ({
  useAuth: () => ({ user: { roles: ['PLATFORM_OPERATOR'] }, loading: false }),
}));
vi.mock('../../HumanFormViewer.jsx', () => ({ isHumanForm: () => null, validateHumanForm: () => null }));

// SYNC-POINT (Фаза 4): гейт сабмитит через gateDataSource.submitBuffer, а не raw apiRequest.
// Мок фабрики повторяет контракт реального createGateCodeDataSource: submitBuffer шлёт
// POST /gates/{id}/submit-input с base64-контентом — так тест проверяет реальный endpoint-контракт.
vi.mock('../../code/gateCodeDataSource.js', () => ({
  createGateCodeDataSource: (gateId) => ({
    fullTree: false,
    loadChanges: vi.fn().mockResolvedValue({ changes: [], files_changed: 0 }),
    loadDiff: vi.fn(),
    loadFile: vi.fn(),
    submitBuffer: ({ expectedGateVersion, comment, edits }) => apiRequest(`/gates/${gateId}/submit-input`, {
      method: 'POST',
      body: JSON.stringify({
        expected_gate_version: expectedGateVersion,
        artifacts: (edits || []).map((edit) => ({
          artifact_key: edit.artifactKey,
          path: edit.path,
          scope: edit.scope || 'run',
          content_base64: btoa(unescape(encodeURIComponent(edit.content))),
        })),
        comment: comment ?? '',
      }),
    }),
  }),
}));

const APPROVAL_GATE = {
  gate_id: 'gate-1', run_id: 'run-1', gate_kind: 'human_approval',
  status: 'awaiting_decision', assignee_role: '', resource_version: 3,
  payload: { user_instructions: 'r', human_input_artifacts: [] },
};

function mockApi(gate = APPROVAL_GATE, runOverrides = {}) {
  apiRequest.mockImplementation(async (path) => {
    if (path === '/runs/run-1') return { run_id: 'run-1', status: 'waiting_gate', ai_session_mode: 'shared_run_session', current_gate: gate, ...runOverrides };
    if (path === '/gates/gate-1/changes') return { git_changes: [], git_summary: { files_changed: 0, added_lines: 0, removed_lines: 0 } };
    if (path === '/gates/gate-1/approve') return {};
    if (path === '/gates/gate-1/request-rework') return {};
    if (path === '/gates/gate-1/submit-input') return {};
    if (path === '/gates/gate-1/takeover/start') return {};
    if (path === '/gates/gate-1/takeover/continue') return {};
    if (path === '/gates/gate-1/chat') return [];
    if (path.startsWith('/gates/gate-1/chat/models')) return {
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
    if (path === '/gates/gate-1/ask') return { answer: 'A' };
    throw new Error(`unexpected ${path}`);
  });
}

describe('useGate', () => {
  beforeEach(() => { apiRequest.mockReset(); });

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
    apiRequest.mockImplementation(async (path) => {
      if (path === '/runs/run-1') return { run_id: 'run-1', status: 'waiting_gate', ai_session_mode: 'shared_run_session', current_gate: inputGate };
      if (path === '/gates/gate-1/changes') return {
        git_changes: [
          { path: '.gitignore', status: 'modified' },
          { path: 'docs/demo/diagram.mmd', status: 'untracked' },
        ],
        git_summary: { files_changed: 3, added_lines: 0, removed_lines: 0 },
        focus_file_path: '.gitignore',
      };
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
    apiRequest.mockImplementation(async (path) => {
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
    apiRequest.mockImplementation(async (path) => {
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
    apiRequest.mockImplementation(async (path) => {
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
    apiRequest.mockImplementation(async (path) => {
      if (path === '/runs/run-1') return { run_id: 'run-1', status: 'waiting_gate', ai_session_mode: 'shared_run_session', current_gate: inputGate };
      if (path === '/gates/gate-1/changes') return { git_changes: [{ path: 'docs/demo/diagram.mmd', status: 'untracked' }], git_summary: { files_changed: 1, added_lines: 0, removed_lines: 0 } };
      return {};
    });
    const warnSpy = vi.spyOn(message, 'warning').mockImplementation(() => {});
    const { result } = renderHook(() => useGate({ runId: 'run-1', gateId: 'gate-1', onResolved: vi.fn() }));
    await waitFor(() => expect(result.current.gate?.gate_id).toBe('gate-1'));

    await act(async () => { await result.current.submitInput(); });

    // отправки не было + предупреждение назвало файл
    expect(apiRequest.mock.calls.some(([p]) => p === '/gates/gate-1/submit-input')).toBe(false);
    expect(warnSpy).toHaveBeenCalledWith(expect.stringContaining('docs/demo/diagram.mmd'));
    warnSpy.mockRestore();
  });

  it('submitInput поясняет, что у гейта нет редактируемых артефактов', async () => {
    const inputGate = {
      gate_id: 'gate-1', run_id: 'run-1', gate_kind: 'human_input',
      status: 'awaiting_input', assignee_role: '', resource_version: 1,
      payload: { user_instructions: 'fill', human_input_artifacts: [] },
    };
    apiRequest.mockImplementation(async (path) => {
      if (path === '/runs/run-1') return { run_id: 'run-1', status: 'waiting_gate', ai_session_mode: 'shared_run_session', current_gate: inputGate };
      if (path === '/gates/gate-1/changes') return { git_changes: [{ path: 'src/demo/Sample.java', status: 'modified' }], git_summary: { files_changed: 1, added_lines: 0, removed_lines: 0 } };
      return {};
    });
    const warnSpy = vi.spyOn(message, 'warning').mockImplementation(() => {});
    const { result } = renderHook(() => useGate({ runId: 'run-1', gateId: 'gate-1', onResolved: vi.fn() }));
    await waitFor(() => expect(result.current.gate?.gate_id).toBe('gate-1'));

    await act(async () => { await result.current.submitInput(); });

    expect(apiRequest.mock.calls.some(([p]) => p === '/gates/gate-1/submit-input')).toBe(false);
    expect(warnSpy).toHaveBeenCalledWith(expect.stringContaining('нет редактируемых артефактов'));
    warnSpy.mockRestore();
  });

  it('approve шлёт POST с expected_gate_version и зовёт onResolved', async () => {
    mockApi();
    const onResolved = vi.fn();
    const { result } = renderHook(() => useGate({ runId: 'run-1', gateId: 'gate-1', onResolved }));
    await waitFor(() => expect(result.current.gate).toBeTruthy());
    await act(async () => { await result.current.approve(); });
    const call = apiRequest.mock.calls.find((c) => c[0] === '/gates/gate-1/approve');
    expect(JSON.parse(call[1].body)).toMatchObject({ expected_gate_version: 3, reviewed_artifact_version_ids: [] });
    expect(onResolved).toHaveBeenCalled();
  });

  it('requestRework мержит инструкцию, keep_changes и session_policy', async () => {
    mockApi();
    const { result } = renderHook(() => useGate({ runId: 'run-1', gateId: 'gate-1', onResolved: vi.fn() }));
    await waitFor(() => expect(result.current.gate).toBeTruthy());
    act(() => { result.current.setReworkInstruction('do it'); });
    await act(async () => { await result.current.requestRework(); });
    const call = apiRequest.mock.calls.find((c) => c[0] === '/gates/gate-1/request-rework');
    expect(JSON.parse(call[1].body)).toMatchObject({
      expected_gate_version: 3, instruction: 'do it', keep_changes: true, session_policy: 'resume_previous_session',
    });
  });

  it('submitInput кодирует изменённый артефакт в base64', async () => {
    const inputGate = {
      ...APPROVAL_GATE, gate_kind: 'human_input', status: 'awaiting_input',
      payload: { user_instructions: 'r', human_input_artifacts: [
        { artifact_key: 'k1', path: 'a.txt', scope: 'run', content: 'old' },
      ] },
    };
    mockApi(inputGate);
    const { result } = renderHook(() => useGate({ runId: 'run-1', gateId: 'gate-1', onResolved: vi.fn() }));
    await waitFor(() => expect(result.current.isInput).toBe(true));
    // Буфер правок приходит из workbench через handleBufferChange (Фаза 4).
    act(() => { result.current.handleBufferChange({ 'a.txt': 'new' }); });
    await act(async () => { await result.current.submitInput(); });
    const call = apiRequest.mock.calls.find((c) => c[0] === '/gates/gate-1/submit-input');
    const body = JSON.parse(call[1].body);
    expect(body.artifacts[0]).toMatchObject({ artifact_key: 'k1', path: 'a.txt', scope: 'run' });
    expect(atob(body.artifacts[0].content_base64)).toBe('new');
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

    expect(apiRequest).toHaveBeenCalledWith('/gates/gate-1/ask', {
      method: 'POST',
      body: JSON.stringify({
        question: 'why this node?',
        model: 'acp-gpt',
        session_id: 'session-first',
      }),
    });
  });

  it('sendChatMessage keeps optimistic user message on non-capacity errors', async () => {
    const errorSpy = vi.spyOn(message, 'errorFrom').mockImplementation(() => {});
    apiRequest.mockImplementation(async (path) => {
      if (path === '/runs/run-1') return { run_id: 'run-1', status: 'waiting_gate', ai_session_mode: 'shared_run_session', current_gate: APPROVAL_GATE };
      if (path === '/gates/gate-1/changes') return { git_changes: [], git_summary: { files_changed: 0, added_lines: 0, removed_lines: 0 } };
      if (path === '/gates/gate-1/ask') throw new Error('backend saved the question but failed to answer');
      if (path === '/gates/gate-1/chat') return [];
      if (path.startsWith('/gates/gate-1/chat/models')) return { current_model_id: '', available_models: [], available_sessions: [] };
      throw new Error(`unexpected ${path}`);
    });
    const { result } = renderHook(() => useGate({ runId: 'run-1', gateId: 'gate-1', onResolved: vi.fn() }));
    await waitFor(() => expect(result.current.gate).toBeTruthy());

    act(() => { result.current.setChatInput('why normal failure?'); });
    await act(async () => { await result.current.sendChatMessage(); });

    expect(result.current.chatInput).toBe('');
    expect(result.current.chatCapacityNotice).toBe('');
    expect(result.current.chatHistory).toEqual([
      expect.objectContaining({ role: 'user', content: 'why normal failure?' }),
    ]);
    expect(errorSpy).toHaveBeenCalledWith(expect.any(Error), 'Failed to get answer');
    errorSpy.mockRestore();
  });

  it('sendChatMessage restores draft and shows retry notice on capacity 503', async () => {
    const warnSpy = vi.spyOn(message, 'warning').mockImplementation(() => {});
    mockApi();
    apiRequest.mockImplementation(async (path) => {
      if (path === '/runs/run-1') return { run_id: 'run-1', status: 'waiting_gate', ai_session_mode: 'shared_run_session', current_gate: APPROVAL_GATE };
      if (path === '/gates/gate-1/changes') return { git_changes: [], git_summary: { files_changed: 0, added_lines: 0, removed_lines: 0 } };
      if (path === '/gates/gate-1/ask') throw new Error('ACP_CAPACITY_UNAVAILABLE: ACP process limit reached');
      if (path === '/gates/gate-1/chat') return [];
      if (path.startsWith('/gates/gate-1/chat/models')) return { current_model_id: '', available_models: [], available_sessions: [] };
      throw new Error(`unexpected ${path}`);
    });
    const { result } = renderHook(() => useGate({ runId: 'run-1', gateId: 'gate-1', onResolved: vi.fn() }));
    await waitFor(() => expect(result.current.gate).toBeTruthy());

    act(() => { result.current.setChatInput('why now?'); });
    await act(async () => { await result.current.sendChatMessage(); });

    expect(result.current.chatInput).toBe('why now?');
    expect(result.current.chatCapacityNotice).toContain('Agent is busy');
    expect(result.current.chatHistory).toEqual([]);
    expect(warnSpy).toHaveBeenCalledWith('Agent is busy. Try again in a few seconds.');
    warnSpy.mockRestore();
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
