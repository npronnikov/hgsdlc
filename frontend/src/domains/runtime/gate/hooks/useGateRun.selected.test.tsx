import { act, renderHook, waitFor } from '@testing-library/react';
import { beforeEach, expect, it, vi } from 'vitest';
import { apiRequest } from '@shared/api/request';
import { useGateRun } from './useGateRun';
import type { Gate, GateRun } from '../model/types';
vi.mock('@shared/api/request', () => ({ apiRequest: vi.fn() }));
const auth = vi.hoisted(() => ({ user: { username: 'actor-a', roles: ['QA'] }, loading: false }));
vi.mock('@shared/auth/AuthContext', () => ({ useAuth: () => auth }));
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
  expect(apiRequest).not.toHaveBeenCalledWith('/gates/input/changes');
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
