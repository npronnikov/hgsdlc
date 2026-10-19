import { act, renderHook, waitFor } from '@testing-library/react';
import { beforeEach, describe, expect, it, vi } from 'vitest';

import type { FlowMetadata } from '../../lib/types';

const testState = vi.hoisted(() => ({
  deleteDraft: vi.fn(),
  fetchVersions: vi.fn(),
  messageError: vi.fn(),
  messageErrorFrom: vi.fn(),
  messageSuccess: vi.fn(),
  modalConfirm: vi.fn(),
  navigate: vi.fn(),
  saveFlowApi: vi.fn(),
  hasPublishedOrganizationConflict: vi.fn(),
  shouldCheckOrganizationConflictOnPublish: vi.fn(),
}));

vi.mock('../api', () => ({
  deleteDraft: testState.deleteDraft,
  fetchVersions: testState.fetchVersions,
  saveFlow: testState.saveFlowApi,
}));

vi.mock('@shared/index', () => ({
  ApiRequestError: class ApiRequestError extends Error {
    errors: unknown[] = [];
  },
  message: {
    error: testState.messageError,
    errorFrom: testState.messageErrorFrom,
    success: testState.messageSuccess,
  },
  toRussianError: (value: string | undefined, fallback: string) => value || fallback,
}));

vi.mock('@domains/catalog/lib', () => ({
  DEFAULT_VERSION: '0.1',
  buildOrganizationReplacementConfirmText: vi.fn(() => ''),
  hasPublishedOrganizationConflict: testState.hasPublishedOrganizationConflict,
  parseMajorMinor: vi.fn(() => ({ major: 0, minor: 1, valid: true })),
  shouldCheckOrganizationConflictOnPublish: testState.shouldCheckOrganizationConflictOnPublish,
}));

vi.mock('antd', () => ({
  Modal: { confirm: testState.modalConfirm },
}));

vi.mock('react-router-dom', () => ({
  useNavigate: () => testState.navigate,
}));

vi.mock('react-i18next', () => ({
  useTranslation: () => ({ t: (key: string) => key }),
}));

import { useFlowPublication, type UseFlowPublicationDeps } from './useFlowPublication';

type Deferred<T> = {
  promise: Promise<T>;
  resolve: (value: T) => void;
};

function deferred<T>(): Deferred<T> {
  let resolve!: (value: T) => void;
  const promise = new Promise<T>((resolvePromise) => {
    resolve = resolvePromise;
  });
  return { promise, resolve };
}

function buildDeps(overrides: Partial<UseFlowPublicationDeps> = {}): UseFlowPublicationDeps {
  const flowMeta = {
    flowId: 'demo-flow',
    title: 'Demo flow',
    startNodeId: 'start',
    failureNodeId: 'failure',
    codingAgent: 'codex',
    scope: 'organization',
  } as FlowMetadata;
  return {
    flowId: 'demo-flow',
    isCreateMode: false,
    canManageCatalog: true,
    flowMeta,
    setFlowMeta: vi.fn(),
    flowVersion: '1.0',
    baseVersion: '1.0',
    setFlowVersion: vi.fn(),
    setBaseVersion: vi.fn(),
    resourceVersion: 3,
    setResourceVersion: vi.fn(),
    currentStatus: 'draft',
    setCurrentStatus: vi.fn(),
    buildFlowYaml: vi.fn(() => 'id: demo-flow\n'),
    setRawFlowYaml: vi.fn(),
    loadFlowVersions: vi.fn().mockResolvedValue(undefined),
    canDeleteDraft: true,
    ...overrides,
  };
}

describe('useFlowPublication save result ownership', () => {
  beforeEach(() => {
    vi.clearAllMocks();
    testState.fetchVersions.mockResolvedValue([]);
    testState.hasPublishedOrganizationConflict.mockReturnValue(false);
    testState.shouldCheckOrganizationConflictOnPublish.mockReturnValue(false);
    testState.modalConfirm.mockImplementation((options: { onCancel?: () => void }) => {
      options.onCancel?.();
    });
  });

  it('does not start the write when ownership is lost during draft preflight', async () => {
    const preflight = deferred<Array<Record<string, unknown>>>();
    testState.fetchVersions.mockReturnValue(preflight.promise);
    const deps = buildDeps({ resourceVersion: 0 });
    const { result } = renderHook(() => useFlowPublication(deps));
    let isCurrent = true;
    let completion!: Promise<boolean>;

    act(() => {
      completion = result.current.saveFlow({
        publish: false,
        shouldApplyResult: () => isCurrent,
      });
    });
    await waitFor(() => expect(testState.fetchVersions).toHaveBeenCalledTimes(1));
    isCurrent = false;
    await act(async () => {
      preflight.resolve([]);
      await expect(completion).resolves.toBe(false);
    });

    expect(testState.saveFlowApi).not.toHaveBeenCalled();
    expect(testState.messageSuccess).not.toHaveBeenCalled();
  });

  it('does not start create-flow A after its logical id changes during preflight', async () => {
    const preflight = deferred<Array<Record<string, unknown>>>();
    testState.fetchVersions.mockReturnValue(preflight.promise);
    const depsA = buildDeps({
      flowId: 'create',
      isCreateMode: true,
      flowMeta: { ...buildDeps().flowMeta, flowId: 'flow-a' },
      resourceVersion: 0,
    });
    const depsB = buildDeps({
      flowId: 'create',
      isCreateMode: true,
      flowMeta: { ...buildDeps().flowMeta, flowId: 'flow-b' },
      resourceVersion: 0,
    });
    const { result, rerender } = renderHook(
      ({ deps }) => useFlowPublication(deps),
      { initialProps: { deps: depsA } },
    );
    let completion!: Promise<boolean>;
    act(() => {
      completion = result.current.saveFlow({ publish: false });
    });
    await waitFor(() => expect(testState.fetchVersions).toHaveBeenCalledWith('flow-a'));

    rerender({ deps: depsB });
    await act(async () => {
      preflight.resolve([]);
      await expect(completion).resolves.toBe(false);
    });

    expect(testState.saveFlowApi).not.toHaveBeenCalled();
    expect(testState.messageSuccess).not.toHaveBeenCalled();
    expect(testState.navigate).not.toHaveBeenCalled();
  });

  it('does not apply create-flow A response after its logical id changes to B', async () => {
    const response = deferred<Record<string, unknown>>();
    testState.saveFlowApi.mockReturnValue(response.promise);
    const depsA = buildDeps({
      flowId: 'create',
      isCreateMode: true,
      flowMeta: { ...buildDeps().flowMeta, flowId: 'flow-a' },
      resourceVersion: 0,
    });
    const depsB = buildDeps({
      flowId: 'create',
      isCreateMode: true,
      flowMeta: { ...buildDeps().flowMeta, flowId: 'flow-b' },
      resourceVersion: 0,
    });
    const { result, rerender } = renderHook(
      ({ deps }) => useFlowPublication(deps),
      { initialProps: { deps: depsA } },
    );
    let completion!: Promise<boolean>;
    act(() => {
      completion = result.current.saveFlow({ publish: false });
    });
    await waitFor(() => expect(testState.saveFlowApi).toHaveBeenCalledWith(
      'flow-a', expect.objectContaining({ flow_id: 'flow-a' }),
    ));

    rerender({ deps: depsB });
    await act(async () => {
      response.resolve({ flow_id: 'flow-a', version: '1.0', status: 'draft', resource_version: 1 });
      await expect(completion).resolves.toBe(false);
    });

    expect(depsA.setFlowMeta).not.toHaveBeenCalled();
    expect(depsA.setFlowVersion).not.toHaveBeenCalled();
    expect(depsA.setBaseVersion).not.toHaveBeenCalled();
    expect(depsA.setCurrentStatus).not.toHaveBeenCalled();
    expect(depsA.setResourceVersion).not.toHaveBeenCalled();
    expect(depsA.setRawFlowYaml).not.toHaveBeenCalled();
    expect(testState.messageSuccess).not.toHaveBeenCalled();
    expect(testState.navigate).not.toHaveBeenCalled();
  });

  it('does not open a replacement confirmation after its owner is invalidated', async () => {
    const preflight = deferred<Array<Record<string, unknown>>>();
    testState.shouldCheckOrganizationConflictOnPublish.mockReturnValue(true);
    testState.hasPublishedOrganizationConflict.mockReturnValue(true);
    testState.fetchVersions.mockReturnValue(preflight.promise);
    const deps = buildDeps();
    const { result } = renderHook(() => useFlowPublication(deps));
    let isCurrent = true;
    let completion!: Promise<boolean>;

    act(() => {
      completion = result.current.saveFlow({
        publish: true,
        shouldApplyResult: () => isCurrent,
      });
    });
    await waitFor(() => expect(testState.fetchVersions).toHaveBeenCalledTimes(1));
    isCurrent = false;
    await act(async () => {
      preflight.resolve([{ status: 'published' }]);
      await expect(completion).resolves.toBe(false);
    });

    expect(testState.modalConfirm).not.toHaveBeenCalled();
    expect(testState.saveFlowApi).not.toHaveBeenCalled();
  });

  it('dismisses a pending replacement confirmation when ownership is lost', async () => {
    testState.shouldCheckOrganizationConflictOnPublish.mockReturnValue(true);
    testState.hasPublishedOrganizationConflict.mockReturnValue(true);
    testState.fetchVersions.mockResolvedValue([{ status: 'published' }]);
    const destroy = vi.fn();
    testState.modalConfirm.mockReturnValue({ destroy });
    const deps = buildDeps();
    const { result } = renderHook(() => useFlowPublication(deps));
    let isCurrent = true;
    let completion!: Promise<boolean>;

    act(() => {
      completion = result.current.saveFlow({
        publish: true,
        shouldApplyResult: () => isCurrent,
      });
    });
    await waitFor(() => expect(testState.modalConfirm).toHaveBeenCalledTimes(1));
    isCurrent = false;

    await waitFor(() => expect(destroy).toHaveBeenCalledTimes(1));
    await expect(completion).resolves.toBe(false);
    expect(testState.saveFlowApi).not.toHaveBeenCalled();
  });

  it('does not apply a successful response after its editor context becomes stale', async () => {
    const response = deferred<{
      flow_id: string;
      version: string;
      status: string;
      resource_version: number;
    }>();
    testState.saveFlowApi.mockReturnValue(response.promise);
    const deps = buildDeps();
    const { result } = renderHook(() => useFlowPublication(deps));
    let isCurrent = true;
    const applyResultState = vi.fn((apply: () => void) => apply());
    let completion!: Promise<boolean>;

    act(() => {
      completion = result.current.saveFlow({
        publish: false,
        flowYamlOverride: 'id: demo-flow\ntitle: A\n',
        shouldApplyResult: () => isCurrent,
        applyResultState,
      });
    });
    await waitFor(() => expect(testState.saveFlowApi).toHaveBeenCalledTimes(1));
    isCurrent = false;
    await act(async () => {
      response.resolve({
        flow_id: 'demo-flow',
        version: '1.0',
        status: 'draft',
        resource_version: 4,
      });
      await expect(completion).resolves.toBe(false);
    });

    expect(deps.setFlowMeta).not.toHaveBeenCalled();
    expect(deps.setFlowVersion).not.toHaveBeenCalled();
    expect(deps.setBaseVersion).not.toHaveBeenCalled();
    expect(deps.setResourceVersion).not.toHaveBeenCalled();
    expect(deps.setCurrentStatus).not.toHaveBeenCalled();
    expect(deps.setRawFlowYaml).not.toHaveBeenCalled();
    expect(applyResultState).not.toHaveBeenCalled();
    expect(deps.loadFlowVersions).not.toHaveBeenCalled();
    expect(testState.messageSuccess).not.toHaveBeenCalled();
    expect(testState.navigate).not.toHaveBeenCalled();
  });

  it('keeps successful create-mode result application and canonical navigation', async () => {
    testState.saveFlowApi.mockResolvedValue({
      flow_id: 'created-flow',
      version: '0.1',
      status: 'draft',
      resource_version: 1,
    });
    const deps = buildDeps({
      flowId: 'create',
      isCreateMode: true,
      flowMeta: {
        ...buildDeps().flowMeta,
        flowId: 'created-flow',
      },
      resourceVersion: 0,
    });
    const { result } = renderHook(() => useFlowPublication(deps));

    await act(async () => {
      await expect(result.current.saveFlow({
        publish: false,
        flowYamlOverride: 'id: created-flow\n',
        shouldApplyResult: () => true,
      })).resolves.toBe(true);
    });

    expect(deps.setFlowMeta).toHaveBeenCalledTimes(1);
    expect(deps.setRawFlowYaml).toHaveBeenCalledWith('id: created-flow\n');
    expect(testState.messageSuccess).toHaveBeenCalledTimes(1);
    expect(deps.loadFlowVersions).toHaveBeenCalledWith('created-flow', {
      shouldApply: expect.any(Function),
    });
    expect(testState.navigate).toHaveBeenCalledWith('/flows/created-flow', { replace: true });
  });

  it('commits concurrency state without overwriting or finalizing a newer local draft', async () => {
    testState.saveFlowApi.mockResolvedValue({
      flow_id: 'demo-flow',
      title: 'Saved v1',
      version: '1.1',
      status: 'draft',
      resource_version: 4,
    });
    const deps = buildDeps();
    const applyResultState = vi.fn((apply: () => void) => apply());
    const { result } = renderHook(() => useFlowPublication(deps));

    await act(async () => {
      await expect(result.current.saveFlow({
        publish: false,
        flowYamlOverride: 'id: demo-flow\ntitle: Saved v1\n',
        shouldApplyResult: () => true,
        shouldFinalizeResult: () => false,
        applyResultState,
      })).resolves.toBe(true);
    });

    expect(applyResultState).toHaveBeenCalledTimes(1);
    expect(deps.setResourceVersion).toHaveBeenCalledWith(4);
    expect(deps.setFlowVersion).toHaveBeenCalledWith('1.1');
    expect(deps.setBaseVersion).toHaveBeenCalledWith('1.1');
    expect(deps.setCurrentStatus).toHaveBeenCalledWith('draft');
    expect(deps.setRawFlowYaml).toHaveBeenCalledWith('id: demo-flow\ntitle: Saved v1\n');
    expect(deps.setFlowMeta).not.toHaveBeenCalled();
    expect(testState.messageSuccess).not.toHaveBeenCalled();
    expect(deps.loadFlowVersions).not.toHaveBeenCalled();
    expect(testState.navigate).not.toHaveBeenCalled();
  });

  it('does not let a stale publish completion close a dialog opened by the next route', async () => {
    const response = deferred<Record<string, unknown>>();
    testState.saveFlowApi.mockReturnValue(response.promise);
    const depsA = buildDeps();
    const depsB = buildDeps({
      flowId: 'flow-b',
      flowMeta: { ...buildDeps().flowMeta, flowId: 'flow-b' },
    });
    const { result, rerender } = renderHook(
      ({ deps }) => useFlowPublication(deps),
      { initialProps: { deps: depsA } },
    );
    act(() => result.current.setPublishDialogOpen(true));
    let completion!: Promise<void>;
    act(() => {
      completion = result.current.confirmPublish();
    });
    await waitFor(() => expect(testState.saveFlowApi).toHaveBeenCalledTimes(1));

    rerender({ deps: depsB });
    act(() => result.current.setPublishDialogOpen(true));
    await act(async () => {
      response.resolve({
        flow_id: 'demo-flow', version: '1.1', status: 'draft', resource_version: 4,
      });
      await completion;
    });

    expect(result.current.publishDialogOpen).toBe(true);
    expect(testState.messageSuccess).not.toHaveBeenCalled();
    expect(testState.navigate).not.toHaveBeenCalled();
  });

  it('does not delete or finalize a draft confirmation after its route owner changes', async () => {
    const deletion = deferred<void>();
    testState.deleteDraft.mockReturnValue(deletion.promise);
    let confirmOptions: { onOk?: () => Promise<void> } | undefined;
    testState.modalConfirm.mockImplementation((options: { onOk?: () => Promise<void> }) => {
      confirmOptions = options;
      return { destroy: vi.fn() };
    });
    const depsA = buildDeps();
    const depsB = buildDeps({
      flowId: 'flow-b',
      flowMeta: { ...buildDeps().flowMeta, flowId: 'flow-b' },
    });
    const { result, rerender } = renderHook(
      ({ deps }) => useFlowPublication(deps),
      { initialProps: { deps: depsA } },
    );

    act(() => {
      void result.current.deleteCurrentDraft();
    });
    expect(confirmOptions).toBeDefined();
    let completion!: Promise<void>;
    act(() => {
      completion = confirmOptions?.onOk?.() ?? Promise.resolve();
    });
    await waitFor(() => expect(testState.deleteDraft).toHaveBeenCalledTimes(1));
    rerender({ deps: depsB });

    await act(async () => {
      deletion.resolve();
      await completion;
    });
    expect(testState.messageSuccess).not.toHaveBeenCalled();
    expect(testState.messageError).not.toHaveBeenCalled();
    expect(testState.navigate).not.toHaveBeenCalled();
  });

  it('does not start deletion when a pending confirmation belongs to an old route', async () => {
    let confirmOptions: { onOk?: () => Promise<void> } | undefined;
    testState.modalConfirm.mockImplementation((options: { onOk?: () => Promise<void> }) => {
      confirmOptions = options;
      return { destroy: vi.fn() };
    });
    const depsA = buildDeps();
    const depsB = buildDeps({
      flowId: 'flow-b',
      flowMeta: { ...buildDeps().flowMeta, flowId: 'flow-b' },
    });
    const { result, rerender } = renderHook(
      ({ deps }) => useFlowPublication(deps),
      { initialProps: { deps: depsA } },
    );

    act(() => {
      void result.current.deleteCurrentDraft();
    });
    rerender({ deps: depsB });
    await act(async () => {
      await confirmOptions?.onOk?.();
    });

    expect(testState.deleteDraft).not.toHaveBeenCalled();
    expect(testState.navigate).not.toHaveBeenCalled();
  });

  it('invalidates a pending publish when its dialog is cancelled', async () => {
    const response = deferred<Record<string, unknown>>();
    testState.saveFlowApi.mockReturnValue(response.promise);
    const deps = buildDeps();
    const { result } = renderHook(() => useFlowPublication(deps));
    act(() => result.current.setPublishDialogOpen(true));
    let completion!: Promise<void>;
    act(() => {
      completion = result.current.confirmPublish();
    });
    await waitFor(() => expect(testState.saveFlowApi).toHaveBeenCalledTimes(1));

    act(() => result.current.setPublishDialogOpen(false));
    await act(async () => {
      response.resolve({
        flow_id: 'demo-flow', version: '1.1', status: 'draft', resource_version: 4,
      });
      await completion;
    });

    expect(result.current.publishDialogOpen).toBe(false);
    expect(testState.messageSuccess).not.toHaveBeenCalled();
    expect(deps.setFlowMeta).not.toHaveBeenCalled();
    expect(testState.navigate).not.toHaveBeenCalled();
  });

  it('closes route-owned publication and deletion dialogs on route change', async () => {
    const destroy = vi.fn();
    testState.modalConfirm.mockReturnValue({ destroy });
    const depsA = buildDeps();
    const depsB = buildDeps({
      flowId: 'flow-b',
      flowMeta: { ...buildDeps().flowMeta, flowId: 'flow-b' },
    });
    const { result, rerender } = renderHook(
      ({ deps }) => useFlowPublication(deps),
      { initialProps: { deps: depsA } },
    );
    act(() => {
      result.current.setPublishDialogOpen(true);
      void result.current.deleteCurrentDraft();
    });
    expect(result.current.publishDialogOpen).toBe(true);

    rerender({ deps: depsB });

    expect(result.current.publishDialogOpen).toBe(false);
    expect(destroy).toHaveBeenCalledTimes(1);
  });

  it('applies explicit empty save concurrency fields instead of reviving previous values', async () => {
    testState.saveFlowApi.mockResolvedValue({
      flow_id: 'demo-flow',
      version: '',
      status: '',
      resource_version: 0,
    });
    const deps = buildDeps({ flowVersion: '1.0', baseVersion: '1.0', currentStatus: 'draft', resourceVersion: 3 });
    const { result } = renderHook(() => useFlowPublication(deps));

    await act(async () => {
      await expect(result.current.saveFlow({ publish: false })).resolves.toBe(true);
    });

    expect(deps.setFlowVersion).toHaveBeenCalledWith('');
    expect(deps.setBaseVersion).toHaveBeenCalledWith('');
    expect(deps.setCurrentStatus).toHaveBeenCalledWith('');
    expect(deps.setResourceVersion).toHaveBeenCalledWith(0);
  });

  it('preserves save concurrency fields omitted by a partial response', async () => {
    testState.saveFlowApi.mockResolvedValue({ flow_id: 'demo-flow' });
    const deps = buildDeps({ flowVersion: '1.0', baseVersion: '1.0', currentStatus: 'draft', resourceVersion: 3 });
    const { result } = renderHook(() => useFlowPublication(deps));

    await act(async () => {
      await expect(result.current.saveFlow({ publish: false })).resolves.toBe(true);
    });

    expect(deps.setFlowVersion).toHaveBeenCalledWith('1.0');
    expect(deps.setBaseVersion).toHaveBeenCalledWith('1.0');
    expect(deps.setCurrentStatus).toHaveBeenCalledWith('draft');
    expect(deps.setResourceVersion).toHaveBeenCalledWith(3);
  });

  it('destroys an older delete confirmation before opening its replacement', async () => {
    const firstDestroy = vi.fn();
    const secondDestroy = vi.fn();
    testState.modalConfirm
      .mockReturnValueOnce({ destroy: firstDestroy })
      .mockReturnValueOnce({ destroy: secondDestroy });
    const { result } = renderHook(() => useFlowPublication(buildDeps()));

    act(() => {
      void result.current.deleteCurrentDraft();
      void result.current.deleteCurrentDraft();
    });

    expect(firstDestroy).toHaveBeenCalledTimes(1);
    expect(secondDestroy).not.toHaveBeenCalled();
  });
});

describe('flow server validation before save', () => {
  beforeEach(() => {
    vi.clearAllMocks();
    testState.shouldCheckOrganizationConflictOnPublish.mockReturnValue(false);
  });
  it.each([false, true])('prevents draft mutation and publishing after invalid validation (publish=%s)', async publish => {
    const deps = buildDeps({ validateBeforeSave: vi.fn().mockResolvedValue(false) });
    const { result } = renderHook(() => useFlowPublication(deps));
    await act(async () => { expect(await result.current.saveFlow({ publish })).toBe(false); });
    expect(deps.validateBeforeSave).toHaveBeenCalledWith('id: demo-flow\n');
    expect(testState.saveFlowApi).not.toHaveBeenCalled();
    expect(deps.setRawFlowYaml).not.toHaveBeenCalled();
  });
  it('does not write after ownership changes while server validation is pending', async () => {
    const pending = deferred<boolean>();
    const deps = buildDeps({ validateBeforeSave: vi.fn().mockReturnValue(pending.promise) });
    const { result } = renderHook(() => useFlowPublication(deps));
    let owns = true;
    let completion!: Promise<boolean>;
    act(() => { completion = result.current.saveFlow({ publish: false, shouldApplyResult: () => owns }); });
    owns = false;
    await act(async () => { pending.resolve(true); expect(await completion).toBe(false); });
    expect(testState.saveFlowApi).not.toHaveBeenCalled();
  });
  it.each(['permission', 'actor', 'session'])('blocks a pending validated save after %s changes, even if restored', async change => {
    const pending = deferred<boolean>();
    const initial = buildDeps({ editorOwner: 'actor-a:session-a:flow-a', validateBeforeSave: vi.fn().mockReturnValue(pending.promise) });
    const { result, rerender } = renderHook(deps => useFlowPublication(deps), { initialProps: initial });
    let completion!: Promise<boolean>;
    act(() => { completion = result.current.saveFlow({ publish: false }); });
    await waitFor(() => expect(initial.validateBeforeSave).toHaveBeenCalled());
    rerender({ ...initial, canManageCatalog: change !== 'permission', editorOwner: change === 'permission' ? initial.editorOwner : `other-${change}:flow-a` });
    rerender(initial);
    await act(async () => { pending.resolve(true); expect(await completion).toBe(false); });
    expect(testState.saveFlowApi).not.toHaveBeenCalled();
    expect(initial.setRawFlowYaml).not.toHaveBeenCalled();
  });
});
