import { act, renderHook, waitFor } from '@testing-library/react';
import { beforeEach, expect, it, vi } from 'vitest';
import { apiRequest } from '@shared/api/request';
import { useProductPipelineDerived } from './useProductPipelineDerived';
import type { ProductPipelineDerivedInput } from './useProductPipelineDerived';
import { activeReviewFixture, reviewFixture } from '@domains/runtime/gate/testing/reviewFixtures';

vi.mock('@shared/api/request', () => ({ apiRequest: vi.fn() }));
beforeEach(() => { vi.mocked(apiRequest).mockReset(); });
function input(gateId = 'input', actor = 'actor-a'): ProductPipelineDerivedInput {
  return { activeRun: { run_id: 'run', status: 'waiting_gate', current_gate: {
    gate_id: gateId, gate_kind: 'human_input', resource_version: 1, assignee_role: 'server-role',
  } }, user: { username: actor, roles: ['server-role'] }, runNodes: [], flowNodeTitlesById: {},
  flowNodeOrder: [], projects: [], elapsedNowMs: 0 };
}
function permissions(gateId = 'input', submit = false) {
  return { gate_id: gateId, run_id: 'run', gate_kind: 'human_input', phase: 'failed_validation', gate_version: 1,
    permissions: { can_view_code: true, can_submit: submit, can_rework: false } };
}

it('uses input read permission independently from submit despite matching actor role', async () => {
  vi.mocked(apiRequest).mockResolvedValue(permissions());
  const props = input();
  const { result } = renderHook(() => useProductPipelineDerived(props));
  await waitFor(() => expect(result.current.gatePermissionsLoading).toBe(false));
  expect(result.current.showsInlineHumanInputPanel).toBe(true);
  expect(result.current.canSubmitInput).toBe(false);
  expect(result.current.canApproveGate).toBe(false);
});

it('unknown actor role receives input submit only from the selected gate', async () => {
  vi.mocked(apiRequest).mockResolvedValue(permissions('input', true));
  const props = input(); props.user!.roles = ['unknown-to-client'];
  const { result } = renderHook(() => useProductPipelineDerived(props));
  await waitFor(() => expect(result.current.canSubmitInput).toBe(true));
});

it('approval review phase permits observer visibility without assignee actions', async () => {
  const props = input('gate-1'); props.activeRun!.run_id = 'run-1';
  props.activeRun!.current_gate!.gate_kind = 'human_approval';
  props.activeRun!.current_gate!.resource_version = 3;
  vi.mocked(apiRequest).mockResolvedValue(activeReviewFixture());
  const { result } = renderHook(() => useProductPipelineDerived(props));
  await waitFor(() => expect(result.current.showsInlineGatePanel).toBe(true));
  expect(result.current.canApproveGate).toBe(false);
  expect(apiRequest).toHaveBeenCalledWith('/runtime/gates/gate-1/review', expect.anything());
});

it('approval assignee actions use the existing review permissions', async () => {
  const props = input('gate-1'); props.activeRun!.run_id = 'run-1';
  props.activeRun!.current_gate!.gate_kind = 'human_approval';
  props.activeRun!.current_gate!.resource_version = 3;
  vi.mocked(apiRequest).mockResolvedValue(reviewFixture());
  const { result } = renderHook(() => useProductPipelineDerived(props));
  await waitFor(() => expect(result.current.canApproveGate).toBe(true));
});

it('failed reload keeps visible gate history and disables its action', async () => {
  vi.mocked(apiRequest).mockResolvedValueOnce(permissions('input', true)).mockRejectedValueOnce(new Error('offline'));
  const { result } = renderHook((props) => useProductPipelineDerived(props), { initialProps: input() });
  await waitFor(() => expect(result.current.canSubmitInput).toBe(true));
  act(() => { result.current.reloadGatePermissions(); });
  await waitFor(() => expect(result.current.gatePermissionsError?.message).toBe('offline'));
  expect(result.current.canSubmitInput).toBe(false);
  expect(result.current.showsInlineHumanInputPanel).toBe(true);
});

it.each(['actor change', 'A-B-A', 'unmount'])('ignores late pipeline permission response after %s', async (change) => {
  let resolveOld!: (value: ReturnType<typeof permissions>) => void;
  const old = new Promise<ReturnType<typeof permissions>>((resolve) => { resolveOld = resolve; });
  vi.mocked(apiRequest).mockResolvedValue(permissions()).mockImplementationOnce(() => old);
  const hook = renderHook((props) => useProductPipelineDerived(props), { initialProps: input() });
  if (change === 'unmount') hook.unmount();
  else if (change === 'actor change') hook.rerender(input('input', 'actor-b'));
  else { hook.rerender(input('other')); hook.rerender(input()); }
  await act(async () => { resolveOld(permissions('input', true)); await old; });
  expect(hook.result.current.canSubmitInput).toBe(false);
});

it('runtime polling with unchanged gate metadata keeps permissions without another request', async () => {
  vi.mocked(apiRequest).mockResolvedValue(permissions('input', true));
  const { result, rerender } = renderHook((props) => useProductPipelineDerived(props), { initialProps: input() });
  await waitFor(() => expect(result.current.canSubmitInput).toBe(true));
  rerender(input());
  expect(result.current.canSubmitInput).toBe(true);
  expect(apiRequest).toHaveBeenCalledTimes(1);
});
