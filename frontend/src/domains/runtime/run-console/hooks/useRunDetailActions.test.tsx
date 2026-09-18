import { act, renderHook, waitFor } from '@testing-library/react';
import { beforeEach, describe, expect, it, vi } from 'vitest';

const testState = vi.hoisted(() => ({
  cancelRun: vi.fn(),
  recoverRun: vi.fn(),
  retryPublish: vi.fn(),
  forcePublish: vi.fn(),
  retryRun: vi.fn(),
  errorFrom: vi.fn(),
  success: vi.fn(),
  modalConfirm: vi.fn(),
  t: (key: string) => key,
}));

vi.mock('../api', () => ({
  cancelRun: testState.cancelRun,
  recoverRun: testState.recoverRun,
  retryPublish: testState.retryPublish,
  forcePublish: testState.forcePublish,
  retryRun: testState.retryRun,
}));

vi.mock('@shared/index', () => ({
  message: { errorFrom: testState.errorFrom, success: testState.success },
}));

vi.mock('antd', () => ({
  Modal: { confirm: testState.modalConfirm },
}));

vi.mock('react-i18next', () => ({
  useTranslation: () => ({ t: testState.t }),
}));

import { useRunDetailActions } from './useRunDetailActions';

type Deferred<T> = {
  promise: Promise<T>;
  resolve: (value: T) => void;
  reject: (error: unknown) => void;
};

function deferred<T>(): Deferred<T> {
  let resolve!: (value: T) => void;
  let reject!: (error: unknown) => void;
  const promise = new Promise<T>((resolvePromise, rejectPromise) => {
    resolve = resolvePromise;
    reject = rejectPromise;
  });
  return { promise, resolve, reject };
}

describe('useRunDetailActions ownership', () => {
  beforeEach(() => {
    vi.clearAllMocks();
  });

  it('does not let stale route A recovery finalize or clear route B recovery', async () => {
    const recoveryA = deferred<unknown>();
    const recoveryB = deferred<unknown>();
    testState.recoverRun.mockReturnValueOnce(recoveryA.promise).mockReturnValueOnce(recoveryB.promise);
    const afterA = vi.fn();
    const afterB = vi.fn();
    const { result, rerender } = renderHook(
      ({ runId, onAfterMutation }) => useRunDetailActions({ runId, onAfterMutation }),
      { initialProps: { runId: 'run-a', onAfterMutation: afterA } },
    );
    let completionA!: Promise<void>;
    act(() => {
      completionA = result.current.recoverRunAction();
    });
    expect(result.current.recovering).toBe(true);

    rerender({ runId: 'run-b', onAfterMutation: afterB });
    let completionB!: Promise<void>;
    act(() => {
      completionB = result.current.recoverRunAction();
    });
    expect(result.current.recovering).toBe(true);
    await act(async () => {
      recoveryA.resolve({});
      await completionA;
    });
    expect(result.current.recovering).toBe(true);
    expect(afterA).not.toHaveBeenCalled();
    expect(afterB).not.toHaveBeenCalled();
    expect(testState.success).not.toHaveBeenCalled();

    await act(async () => {
      recoveryB.resolve({});
      await completionB;
    });
    expect(result.current.recovering).toBe(false);
    expect(afterB).toHaveBeenCalledTimes(1);
    expect(testState.success).toHaveBeenCalledWith('runConsole.runRecoveryRequested');
  });

  it('suppresses stale cancel errors and callbacks after route change or unmount', async () => {
    const cancellation = deferred<unknown>();
    testState.cancelRun.mockReturnValue(cancellation.promise);
    const onAfterMutation = vi.fn();
    const { result, rerender, unmount } = renderHook(
      ({ runId }) => useRunDetailActions({ runId, onAfterMutation }),
      { initialProps: { runId: 'run-a' } },
    );
    let completion!: Promise<void>;
    act(() => {
      completion = result.current.cancelRunAction();
    });
    rerender({ runId: 'run-b' });
    unmount();
    await act(async () => {
      cancellation.reject(new Error('stale cancel failure'));
      await completion;
    });

    expect(testState.errorFrom).not.toHaveBeenCalled();
    expect(onAfterMutation).not.toHaveBeenCalled();
  });

  it('destroys a retry confirmation on route change and makes its stale onOk inert', async () => {
    const destroy = vi.fn();
    let options: { onOk?: () => Promise<void> } | undefined;
    testState.modalConfirm.mockImplementation((next: { onOk?: () => Promise<void> }) => {
      options = next;
      return { destroy };
    });
    const onAfterMutation = vi.fn();
    const { result, rerender } = renderHook(
      ({ runId }) => useRunDetailActions({ runId, onAfterMutation }),
      { initialProps: { runId: 'run-a' } },
    );
    act(() => result.current.retryNodeAction());

    rerender({ runId: 'run-b' });
    expect(destroy).toHaveBeenCalledTimes(1);
    await act(async () => {
      await options?.onOk?.();
    });

    expect(testState.retryRun).not.toHaveBeenCalled();
    expect(onAfterMutation).not.toHaveBeenCalled();
    expect(testState.success).not.toHaveBeenCalled();
  });

  it('lets only the latest same-run publish retry own success and reload', async () => {
    const older = deferred<unknown>();
    const newer = deferred<unknown>();
    testState.retryPublish.mockReturnValueOnce(older.promise).mockReturnValueOnce(newer.promise);
    const onAfterMutation = vi.fn().mockResolvedValue(undefined);
    const { result } = renderHook(() => useRunDetailActions({ runId: 'run-a', onAfterMutation }));
    let olderCompletion!: Promise<void>;
    let newerCompletion!: Promise<void>;
    act(() => {
      olderCompletion = result.current.retryPublishAction();
      newerCompletion = result.current.retryPublishAction();
    });
    await act(async () => {
      newer.resolve({});
      await newerCompletion;
    });
    await waitFor(() => expect(onAfterMutation).toHaveBeenCalledTimes(1));
    await act(async () => {
      older.resolve({});
      await olderCompletion;
    });

    expect(onAfterMutation).toHaveBeenCalledTimes(1);
    expect(testState.success).toHaveBeenCalledTimes(1);
  });

  it('force publish asks for confirmation and reports success after mutation', async () => {
    let options: { onOk?: () => Promise<void> } | undefined;
    testState.modalConfirm.mockImplementation((next: { onOk?: () => Promise<void> }) => {
      options = next;
      return { destroy: vi.fn() };
    });
    testState.forcePublish.mockResolvedValue({});
    const onAfterMutation = vi.fn().mockResolvedValue(undefined);
    const { result } = renderHook(() => useRunDetailActions({ runId: 'run-a', onAfterMutation }));
    act(() => result.current.forcePublishAction());

    expect(testState.forcePublish).not.toHaveBeenCalled();
    expect(testState.modalConfirm).toHaveBeenCalledTimes(1);
    await act(async () => {
      await options?.onOk?.();
    });

    expect(testState.forcePublish).toHaveBeenCalledWith('run-a');
    expect(onAfterMutation).toHaveBeenCalledTimes(1);
    expect(testState.success).toHaveBeenCalledWith('runConsole.forcePublishRequested');
  });

  it('force publish surfaces error and refetches run on failure', async () => {
    let options: { onOk?: () => Promise<void> } | undefined;
    testState.modalConfirm.mockImplementation((next: { onOk?: () => Promise<void> }) => {
      options = next;
      return { destroy: vi.fn() };
    });
    testState.forcePublish.mockRejectedValue(new Error('workspace cleaned'));
    const onAfterMutation = vi.fn().mockResolvedValue(undefined);
    const { result } = renderHook(() => useRunDetailActions({ runId: 'run-a', onAfterMutation }));
    act(() => result.current.forcePublishAction());
    await act(async () => {
      await options?.onOk?.();
    });

    expect(testState.errorFrom).toHaveBeenCalledWith(expect.anything(), 'runConsole.forcePublishFailed');
    expect(onAfterMutation).toHaveBeenCalledTimes(1);
  });

  it('does not start mutations or confirmations from callbacks captured by an old route', async () => {
    const onAfterMutation = vi.fn();
    const { result, rerender } = renderHook(
      ({ runId }) => useRunDetailActions({ runId, onAfterMutation }),
      { initialProps: { runId: 'run-a' } },
    );
    const staleCancel = result.current.cancelRunAction;
    const stalePublish = result.current.retryPublishAction;
    const staleForcePublish = result.current.forcePublishAction;
    const staleRecover = result.current.recoverRunAction;
    const staleRetryNode = result.current.retryNodeAction;
    rerender({ runId: 'run-b' });

    await act(async () => {
      await staleCancel();
      await stalePublish();
      staleForcePublish();
      await staleRecover();
      staleRetryNode();
    });

    expect(testState.cancelRun).not.toHaveBeenCalled();
    expect(testState.retryPublish).not.toHaveBeenCalled();
    expect(testState.forcePublish).not.toHaveBeenCalled();
    expect(testState.recoverRun).not.toHaveBeenCalled();
    expect(testState.retryRun).not.toHaveBeenCalled();
    expect(testState.modalConfirm).not.toHaveBeenCalled();
    expect(onAfterMutation).not.toHaveBeenCalled();
  });
});
