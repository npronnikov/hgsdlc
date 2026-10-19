import { act, fireEvent, render, renderHook, screen, waitFor } from '@testing-library/react';
import { ConfigProvider } from 'antd';
import { PermissionModalProvider } from '@shared/rbac/PermissionModal';
import { PermissionVisibilityContext } from '@shared/rbac/PermissionVisibility';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { reworkGate, takeoverEnd, takeoverStart } from '../api/gateApi';
import type { GateActionReceipt, GateReview } from '../model/reviewTypes';
import { reviewFixture } from '../testing/reviewFixtures';
import { useGateActions, type UseGateActionsArgs } from './useGateActions';

vi.mock('../api/gateApi', () => ({
  takeoverEnd: vi.fn(), takeoverStart: vi.fn(), reworkGate: vi.fn(), submitInput: vi.fn(),
}));

function deferred<T>() {
  let resolve!: (value: T) => void;
  const promise = new Promise<T>((done) => { resolve = done; });
  return { promise, resolve };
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
      state, permissions: state.permissions, loading: false, error: null, conflict: false,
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
  expect(reworkGate).toHaveBeenCalledWith('gate-1', expect.objectContaining({ instruction: expect.stringContaining('fix input text') }));
  const body = vi.mocked(reworkGate).mock.calls.at(-1)?.[1];
  expect(body?.instruction).toContain('general input instruction'); expect(body?.instruction).toContain('old input');
});
