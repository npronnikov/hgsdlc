import { act, renderHook, waitFor } from '@testing-library/react';
import { beforeEach, describe, expect, it, vi } from 'vitest';

import type { FlowMetadata } from '../../lib/types';

const testState = vi.hoisted(() => ({
  fetchVersions: vi.fn(),
  fetchFlowVersion: vi.fn(),
  messageErrorFrom: vi.fn(),
  setRawFlowYaml: vi.fn(),
}));

vi.mock('../api', () => ({
  fetchVersions: testState.fetchVersions,
  fetchFlowVersion: testState.fetchFlowVersion,
}));

vi.mock('@shared/index', () => ({
  message: {
    error: vi.fn(),
    errorFrom: testState.messageErrorFrom,
  },
}));

vi.mock('react-i18next', () => ({
  useTranslation: () => ({ t: (key: string) => key }),
}));

import { useFlowVersions } from './useFlowVersions';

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

function useVersionsHarness(flowId = 'flow-a', overrides: Record<string, unknown> = {}) {
  return useFlowVersions({
    flowId,
    isCreateMode: flowId === 'create',
    canManageCatalog: true,
    graphDirection: 'TB',
    flowMeta: { flowId } as FlowMetadata,
    setFlowMeta: vi.fn(),
    setRawFlowYaml: testState.setRawFlowYaml,
    setNodes: vi.fn(),
    setSelectedNodeId: vi.fn(),
    isEditing: true,
    setIsEditing: vi.fn(),
    ...overrides,
  });
}

describe('useFlowVersions request ownership', () => {
  beforeEach(() => {
    vi.clearAllMocks();
  });

  it.each(['actor', 'session'])('rejects a pending version snapshot after %s changes and returns', async change => {
    const pending = deferred<Record<string, unknown>>();
    testState.fetchFlowVersion.mockReturnValueOnce(pending.promise);
    const initial = { editorOwner: 'actor-a:session-a:flow-a' };
    const { result, rerender } = renderHook(props => useVersionsHarness('flow-a', props), { initialProps: initial });
    let completion!: Promise<boolean>;
    act(() => { completion = result.current.handleVersionSelect('1.0', { keepEditing: true }); });
    rerender({ editorOwner: `other-${change}:flow-a` });
    rerender(initial);
    await act(async () => {
      pending.resolve({ flow_id: 'flow-a', title: 'Stale private snapshot', version: '1.0', status: 'draft', resource_version: 2, flow_yaml: 'nodes: []\n' });
      expect(await completion).toBe(false);
    });
    expect(testState.setRawFlowYaml).not.toHaveBeenCalled();
  });

  it('lets a newer B selection win when the older A response resolves last', async () => {
    const versionA = deferred<Record<string, unknown>>();
    const versionB = deferred<Record<string, unknown>>();
    testState.fetchFlowVersion.mockReturnValueOnce(versionA.promise).mockReturnValueOnce(versionB.promise);
    const setFlowMeta = vi.fn();
    const setNodes = vi.fn();
    const setSelectedNodeId = vi.fn();
    const setIsEditing = vi.fn();
    const { result } = renderHook(() => useVersionsHarness('flow-a', {
      setFlowMeta, setNodes, setSelectedNodeId, setIsEditing,
    }));
    let completionA!: Promise<boolean>;
    let completionB!: Promise<boolean>;

    act(() => {
      completionA = result.current.handleVersionSelect('1.0');
      completionB = result.current.handleVersionSelect('2.0');
    });
    await act(async () => {
      versionB.resolve({
        flow_id: 'flow-a', version: '2.0', status: 'published', resource_version: 2,
        flow_yaml: '# B\nnodes: []\n', start_node_id: '',
      });
      await expect(completionB).resolves.toBe(true);
    });
    await act(async () => {
      versionA.resolve({
        flow_id: 'flow-a', version: '1.0', status: 'published', resource_version: 1,
        flow_yaml: 'nodes: []\n', start_node_id: '',
      });
      await expect(completionA).resolves.toBe(false);
    });

    expect(result.current.flowVersion).toBe('2.0');
    expect(testState.setRawFlowYaml).toHaveBeenCalledTimes(1);
    expect(testState.setRawFlowYaml).toHaveBeenCalledWith('# B\nnodes: []\n');
    expect(setFlowMeta).toHaveBeenCalledTimes(1);
    expect(setNodes).toHaveBeenCalledTimes(1);
    expect(setSelectedNodeId).toHaveBeenCalledTimes(1);
    expect(setIsEditing).toHaveBeenCalledTimes(1);
    expect(testState.messageErrorFrom).not.toHaveBeenCalled();
  });

  it.each(['flow-b', 'create', 'unmount'])('does not apply a late YAML response after %s', async (destination) => {
    const pending = deferred<Record<string, unknown>>();
    testState.fetchFlowVersion.mockReturnValueOnce(pending.promise);
    const setFlowMeta = vi.fn();
    const setNodes = vi.fn();
    const { result, rerender, unmount } = renderHook(
      ({ flowId }) => useVersionsHarness(flowId, { setFlowMeta, setNodes }),
      { initialProps: { flowId: 'flow-a' } },
    );
    let completion!: Promise<boolean>;
    act(() => { completion = result.current.handleVersionSelect('2.0'); });
    if (destination === 'unmount') unmount();
    else rerender({ flowId: destination });
    await act(async () => {
      pending.resolve({ flow_id: 'flow-a', version: '2.0', flow_yaml: '# stale\nnodes: []\n' });
      expect(await completion).toBe(false);
    });
    expect(testState.setRawFlowYaml).not.toHaveBeenCalled();
    expect(setFlowMeta).not.toHaveBeenCalled();
    expect(setNodes).not.toHaveBeenCalled();
    expect(testState.messageErrorFrom).not.toHaveBeenCalled();
  });

  it.each(['network', 'parse'])('keeps the entire accepted snapshot after a %s error', async (failure) => {
    const saved = { flow_id: 'flow-a', version: '1.0', status: 'published', resource_version: 4, flow_yaml: '# saved\nnodes: []\n' };
    testState.fetchFlowVersion.mockResolvedValueOnce(saved);
    if (failure === 'network') testState.fetchFlowVersion.mockRejectedValueOnce(new Error('offline'));
    else testState.fetchFlowVersion.mockResolvedValueOnce({ ...saved, version: '2.0', flow_yaml: 'nodes: [invalid' });
    const setFlowMeta = vi.fn();
    const setNodes = vi.fn();
    const setSelectedNodeId = vi.fn();
    const setIsEditing = vi.fn();
    const { result } = renderHook(() => useVersionsHarness('flow-a', { setFlowMeta, setNodes, setSelectedNodeId, setIsEditing }));
    await act(async () => { expect(await result.current.handleVersionSelect('1.0')).toBe(true); });
    await act(async () => { expect(await result.current.handleVersionSelect('2.0')).toBe(false); });
    expect(result.current.flowVersion).toBe('1.0');
    expect(result.current.baseVersion).toBe('1.0');
    expect(result.current.resourceVersion).toBe(4);
    expect(result.current.currentStatus).toBe('published');
    expect(testState.setRawFlowYaml).toHaveBeenCalledTimes(1);
    expect(testState.setRawFlowYaml).toHaveBeenCalledWith(saved.flow_yaml);
    for (const setter of [setFlowMeta, setNodes, setSelectedNodeId, setIsEditing]) expect(setter).toHaveBeenCalledTimes(1);
    expect(testState.messageErrorFrom).toHaveBeenCalledTimes(1);
  });

  it('invalidates a pending version selection and its error when the route changes', async () => {
    const versionA = deferred<Record<string, unknown>>();
    testState.fetchFlowVersion.mockReturnValue(versionA.promise);
    const setFlowMeta = vi.fn();
    const setNodes = vi.fn();
    const { result, rerender } = renderHook(
      ({ flowId }) => useVersionsHarness(flowId, { setFlowMeta, setNodes }),
      { initialProps: { flowId: 'flow-a' } },
    );
    let completion!: Promise<boolean>;
    act(() => {
      completion = result.current.handleVersionSelect('1.0');
    });
    rerender({ flowId: 'flow-b' });

    await act(async () => {
      versionA.reject(new Error('stale A failure'));
      await expect(completion).resolves.toBe(false);
    });

    expect(setFlowMeta).not.toHaveBeenCalled();
    expect(setNodes).not.toHaveBeenCalled();
    expect(testState.messageErrorFrom).not.toHaveBeenCalled();
  });

  it('does not let an older A response overwrite newer B version options', async () => {
    const flowA = deferred<Array<Record<string, unknown>>>();
    const flowB = deferred<Array<Record<string, unknown>>>();
    testState.fetchVersions.mockReturnValueOnce(flowA.promise).mockReturnValueOnce(flowB.promise);
    const { result } = renderHook(() => useVersionsHarness());
    let completionA!: Promise<void>;
    let completionB!: Promise<void>;

    act(() => {
      completionA = result.current.loadFlowVersions('flow-a', { shouldApply: () => true });
      completionB = result.current.loadFlowVersions('flow-b', { shouldApply: () => true });
    });
    await act(async () => {
      flowB.resolve([{
        version: '2.0', status: 'draft', flow_id: 'flow-b', resource_version: 2,
      }]);
      await completionB;
    });
    await waitFor(() => expect(result.current.versionOptions).toEqual([
      expect.objectContaining({ value: '2.0', flowId: 'flow-b' }),
    ]));

    await act(async () => {
      flowA.resolve([{
        version: '1.0', status: 'draft', flow_id: 'flow-a', resource_version: 1,
      }]);
      await completionA;
    });

    expect(result.current.versionOptions).toEqual([
      expect.objectContaining({ value: '2.0', flowId: 'flow-b' }),
    ]);
  });

  it('does not surface a stale request error after a newer load owns the result', async () => {
    const flowA = deferred<Array<Record<string, unknown>>>();
    testState.fetchVersions
      .mockReturnValueOnce(flowA.promise)
      .mockResolvedValueOnce([]);
    const { result } = renderHook(() => useVersionsHarness());
    let completionA!: Promise<void>;

    act(() => {
      completionA = result.current.loadFlowVersions('flow-a', { shouldApply: () => true });
      void result.current.loadFlowVersions('flow-b', { shouldApply: () => true });
    });
    await act(async () => {
      flowA.reject(new Error('stale A failure'));
      await completionA;
    });

    expect(testState.messageErrorFrom).not.toHaveBeenCalled();
  });

  it('invalidates a pending load when the route context changes without a replacement request', async () => {
    const flowA = deferred<Array<Record<string, unknown>>>();
    testState.fetchVersions.mockReturnValueOnce(flowA.promise);
    const { result, rerender } = renderHook(
      ({ flowId }) => useVersionsHarness(flowId),
      { initialProps: { flowId: 'flow-a' } },
    );
    let completionA!: Promise<void>;
    act(() => {
      completionA = result.current.loadFlowVersions('flow-a');
    });

    rerender({ flowId: 'create' });
    await act(async () => {
      flowA.resolve([{
        version: '1.0', status: 'draft', flow_id: 'flow-a', resource_version: 1,
      }]);
      await completionA;
    });

    expect(result.current.versionOptions).toEqual([]);
    expect(testState.messageErrorFrom).not.toHaveBeenCalled();
  });

  it('treats a fetched version as authoritative and does not retain metadata from another version', async () => {
    testState.fetchFlowVersion.mockResolvedValue({
      flow_id: 'flow-a',
      version: '2.0',
      status: 'published',
      resource_version: 2,
      title: '',
      flow_yaml: 'nodes: []\n',
      start_node_id: '',
    });
    let appliedMeta: FlowMetadata | undefined;
    const setFlowMeta = vi.fn((updater: (prev: FlowMetadata) => FlowMetadata) => {
      appliedMeta = updater({
        flowId: 'other-flow',
        title: 'Stale title',
        description: 'Stale description',
        startNodeId: 'stale-start',
        failureNodeId: 'stale-failure',
        codingAgent: 'stale-agent',
        canonicalName: 'stale@1.0',
        teamCode: 'STALE',
        platformCode: 'STALE',
        tags: ['stale'],
        flowKind: 'stale',
        riskLevel: 'stale',
        scope: 'organization',
        forkedFrom: 'stale@0.1',
        lifecycleStatus: 'deprecated',
        publicationStatus: 'published',
        failOnMissingDeclaredOutput: true,
        failOnMissingExpectedMutation: true,
        multirepository: true,
        responseSchema: '{"stale":true}',
      });
    });
    const { result } = renderHook(() => useVersionsHarness('flow-a', { setFlowMeta }));

    await act(async () => {
      await expect(result.current.handleVersionSelect('2.0')).resolves.toBe(true);
    });

    expect(appliedMeta).toMatchObject({
      flowId: 'flow-a',
      title: '',
      description: '',
      startNodeId: '',
      codingAgent: '',
      teamCode: '',
      platformCode: 'FRONT',
      tags: [],
      multirepository: false,
      responseSchema: '',
    });
  });

  it.each([
    { label: 'omitted', responseVersion: undefined, expected: '7.7' },
    { label: 'explicit null', responseVersion: null, expected: '' },
    { label: 'explicit empty', responseVersion: '', expected: '' },
  ])('uses presence semantics for $label version fields', async ({ responseVersion, expected }) => {
    const response: Record<string, unknown> = {
      flow_id: 'flow-a',
      status: 'published',
      resource_version: 2,
      flow_yaml: 'nodes: []\n',
      start_node_id: '',
    };
    if (responseVersion !== undefined) {
      response.version = responseVersion;
    }
    testState.fetchFlowVersion.mockResolvedValue(response);
    const { result } = renderHook(() => useVersionsHarness('flow-a'));
    act(() => {
      result.current.setFlowVersion('7.7');
      result.current.setBaseVersion('7.7');
    });

    await act(async () => {
      await expect(result.current.handleVersionSelect('2.0')).resolves.toBe(true);
    });

    expect(result.current.flowVersion).toBe(expected);
    expect(result.current.baseVersion).toBe(expected);
  });

  it('suppresses a pending version-selection error after unmount', async () => {
    const pending = deferred<Record<string, unknown>>();
    testState.fetchFlowVersion.mockReturnValue(pending.promise);
    const { result, unmount } = renderHook(() => useVersionsHarness('flow-a'));
    let completion!: Promise<boolean>;
    act(() => {
      completion = result.current.handleVersionSelect('1.0');
    });

    unmount();
    await act(async () => {
      pending.reject(new Error('stale version failure'));
      await expect(completion).resolves.toBe(false);
    });

    expect(testState.messageErrorFrom).not.toHaveBeenCalled();
  });

  it('does not start version requests from stale callbacks after unmount', async () => {
    const { result, unmount } = renderHook(() => useVersionsHarness('flow-a'));
    const selectVersion = result.current.handleVersionSelect;
    const loadVersions = result.current.loadFlowVersions;
    unmount();

    await act(async () => {
      await expect(selectVersion('1.0')).resolves.toBe(false);
      await loadVersions('flow-a');
    });

    expect(testState.fetchFlowVersion).not.toHaveBeenCalled();
    expect(testState.fetchVersions).not.toHaveBeenCalled();
  });

  it('honors an already-false caller ownership guard before version requests start', async () => {
    const { result } = renderHook(() => useVersionsHarness('flow-a'));

    await act(async () => {
      await result.current.loadFlowVersions('flow-a', { shouldApply: () => false });
      await expect(result.current.handleVersionSelect('1.0', {
        shouldApply: () => false,
      })).resolves.toBe(false);
    });

    expect(testState.fetchVersions).not.toHaveBeenCalled();
    expect(testState.fetchFlowVersion).not.toHaveBeenCalled();
  });

  it('does not start requests from callbacks captured by an old route', async () => {
    const { result, rerender } = renderHook(
      ({ flowId }) => useVersionsHarness(flowId),
      { initialProps: { flowId: 'flow-a' } },
    );
    const staleSelect = result.current.handleVersionSelect;
    const staleLoad = result.current.loadFlowVersions;
    rerender({ flowId: 'flow-b' });

    await act(async () => {
      await expect(staleSelect('1.0')).resolves.toBe(false);
      await staleLoad('flow-a');
    });

    expect(testState.fetchFlowVersion).not.toHaveBeenCalled();
    expect(testState.fetchVersions).not.toHaveBeenCalled();
  });
});
