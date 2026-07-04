import { describe, it, expect, vi, beforeEach } from 'vitest';
import { renderHook, act, waitFor } from '@testing-library/react';
import { message } from 'antd';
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
// lastOpts фиксирует 2-й аргумент фабрики (opts), чтобы проверить, что useGate передаёт artifacts.
let lastOpts;
vi.mock('../../code/gateCodeDataSource.js', () => ({
  createGateCodeDataSource: (gateId, opts) => {
    lastOpts = opts;
    return {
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
    };
  },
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
    if (path === '/gates/gate-1/ask') return { answer: 'A' };
    throw new Error(`unexpected ${path}`);
  });
}

describe('useGate', () => {
  beforeEach(() => { apiRequest.mockReset(); lastOpts = undefined; });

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
          { path: 'input/questionnaire.json', status: 'untracked' },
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

  it('gateDataSource получает editable-артефакты { key, path } из payload', async () => {
    const inputGate = {
      gate_id: 'gate-1', run_id: 'run-1', gate_kind: 'human_input',
      status: 'awaiting_input', assignee_role: '', resource_version: 1,
      payload: { user_instructions: 'x', human_input_artifacts: [
        { artifact_key: 'design', path: 'docs/design.md', scope: 'run', workspace_path: '.hgsdlc/n/a/docs/design.md' },
      ] },
    };
    apiRequest.mockImplementation(async (path) => {
      if (path === '/runs/run-1') return { run_id: 'run-1', status: 'waiting_gate', ai_session_mode: 'shared_run_session', current_gate: inputGate };
      if (path === '/gates/gate-1/changes') return { git_changes: [], git_summary: { files_changed: 0 } };
      return {};
    });
    renderHook(() => useGate({ runId: 'run-1', gateId: 'gate-1', onResolved: vi.fn() }));
    await waitFor(() => expect(lastOpts?.artifacts).toBeTruthy());
    expect(lastOpts.artifacts).toEqual([{ key: 'design', path: 'docs/design.md' }]);
  });
});
