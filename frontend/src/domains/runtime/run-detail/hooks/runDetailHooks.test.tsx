// Слитный сьют: 2 исходных файлов (рецепт merge-suites v2 + канонический мок-харнесс).

import { act, cleanup, renderHook, waitFor } from '@testing-library/react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { downloadGateArtifact, fetchAiExecutionDetails, fetchArtifactContent, fetchNodeArtifacts } from '../api';
import type { NodeArtifact } from '../model';
import { useNodeDetail, type UseNodeDetailArgs } from './useNodeDetail';
import { apiRequest, apiRequestBlobResponse } from '@shared/index';
import { useRunPolling } from './useRunPolling';

vi.mock('../api', () => ({
  fetchAiExecutionDetails: vi.fn(),
  fetchArtifactContent: vi.fn(),
  downloadGateArtifact: vi.fn(),
  fetchNodeArtifacts: vi.fn(),
  loadSkillContent: vi.fn(),
}));
vi.mock('@shared/index', async () => {
  const actual = await vi.importActual<typeof import('@shared/index')>('@shared/index');
  return { ...actual, apiRequest: vi.fn(), apiRequestBlobResponse: vi.fn() };
});

describe('useNodeDetail.test', () => {
function props(kind = 'ai'): UseNodeDetailArgs {
  return {
    runId: 'run-1',
    nodeModel: {
      id: 'node-1',
      data: { nodeKind: kind, producedArtifacts: [{ path: 'result.md', scope: 'run' }] },
    },
    nodeExecution: { node_execution_id: 'execution-1', status: 'running', node_kind: kind },
    isAiNode: kind === 'ai',
    isArtifactsTabEligibleNode: ['ai', 'command', 'human_input'].includes(kind),
  };
}

function artifact(overrides: Partial<NodeArtifact> = {}): NodeArtifact {
  return {
    node_id: 'node-1', artifact_version_id: 'artifact-1', artifact_key: 'result',
    path: 'result.md', scope: 'run', version_no: 1,
    ...overrides,
  };
}

function execution(args: UseNodeDetailArgs, status: string, id = 'execution-1'): UseNodeDetailArgs {
  return { ...args, nodeExecution: { ...args.nodeExecution, node_execution_id: id, status } };
}

function deferred<T>() {
  let resolve!: (value: T) => void;
  let reject!: (error: Error) => void;
  const promise = new Promise<T>((res, rej) => { resolve = res; reject = rej; });
  return { promise, resolve, reject };
}

async function flush() {
  await act(async () => { await Promise.resolve(); });
}

describe('useNodeDetail prompt', () => {
  const empty = { renderedPrompt: '', skillRefs: [], subagentRefs: [] };
  const available = { renderedPrompt: 'Built prompt', skillRefs: [], subagentRefs: [] };

  beforeEach(() => {
    vi.useFakeTimers();
    vi.resetAllMocks();
    vi.mocked(fetchNodeArtifacts).mockResolvedValue([]);
  });

  afterEach(() => {
    cleanup();
    vi.useRealTimers();
  });

  it('waits for a prompt event on a running attempt and stops polling when it arrives', async () => {
    vi.mocked(fetchAiExecutionDetails).mockResolvedValueOnce(empty).mockResolvedValueOnce(available);
    const { result } = renderHook(useNodeDetail, { initialProps: props() });
    await act(async () => { await vi.advanceTimersByTimeAsync(0); });
    expect(result.current.promptLoading).toBe(true);
    expect(result.current.renderedPrompt).toBe('');
    await act(async () => { await vi.advanceTimersByTimeAsync(5000); });
    expect(result.current.promptLoading).toBe(false);
    expect(result.current.renderedPrompt).toBe('Built prompt');
    await act(async () => { await vi.advanceTimersByTimeAsync(10000); });
    expect(fetchAiExecutionDetails).toHaveBeenCalledTimes(2);
  });

  it('does not poll a finished attempt whose prompt is absent', async () => {
    vi.mocked(fetchAiExecutionDetails).mockResolvedValue(empty);
    const { result } = renderHook(useNodeDetail, { initialProps: execution(props(), 'failed') });
    await act(async () => { await vi.advanceTimersByTimeAsync(0); });
    expect(result.current.promptLoading).toBe(false);
    await act(async () => { await vi.advanceTimersByTimeAsync(10000); });
    expect(fetchAiExecutionDetails).toHaveBeenCalledTimes(1);
  });

  it('stops waiting when an active attempt finishes without a prompt event', async () => {
    vi.mocked(fetchAiExecutionDetails).mockResolvedValue(empty);
    const args = props();
    const { result, rerender } = renderHook(useNodeDetail, { initialProps: args });
    await act(async () => { await vi.advanceTimersByTimeAsync(0); });
    expect(result.current.promptLoading).toBe(true);
    rerender(execution(args, 'failed'));
    await act(async () => { await vi.advanceTimersByTimeAsync(5000); });
    expect(result.current.promptLoading).toBe(false);
    await act(async () => { await vi.advanceTimersByTimeAsync(10000); });
    expect(fetchAiExecutionDetails).toHaveBeenCalledTimes(2);
  });

  it('cancels a pending retry when another attempt is selected', async () => {
    vi.mocked(fetchAiExecutionDetails).mockResolvedValueOnce(empty).mockResolvedValueOnce(available);
    const args = props();
    const { result, rerender } = renderHook(useNodeDetail, { initialProps: args });
    await act(async () => { await vi.advanceTimersByTimeAsync(0); });
    rerender(execution(args, 'succeeded', 'execution-2'));
    await act(async () => { await vi.advanceTimersByTimeAsync(0); });
    expect(result.current.renderedPrompt).toBe('Built prompt');
    await act(async () => { await vi.advanceTimersByTimeAsync(10000); });
    expect(fetchAiExecutionDetails).toHaveBeenCalledTimes(2);
  });
});

describe('binary gate download', () => {
  const request = { gateId: 'gate-a', gateVersion: 4, artifactVersionId: 'file-b', filename: 'report.bin', sizeBytes: 3 };
  const binary = (bytes: number[], length = bytes.length) => new Response(Uint8Array.from(bytes), {
    headers: { 'Content-Type': 'application/octet-stream', 'Content-Length': String(length) },
  });

  afterEach(() => {
    vi.unstubAllGlobals();
    vi.restoreAllMocks();
    vi.clearAllMocks();
  });

  it('uses the authorized log transport, preserves bytes and revokes the Blob URL', async () => {
    const { downloadGateArtifact: download } = await vi.importActual<typeof import('../api/runDetailApi')>('../api/runDetailApi');
    const signal = new AbortController().signal;
    vi.stubGlobal('showSaveFilePicker', undefined);
    const clicked = vi.spyOn(HTMLAnchorElement.prototype, 'click').mockImplementation(() => undefined);
    const create = vi.fn((_value: Blob | MediaSource) => 'blob:fixture');
    const revoke = vi.fn();
    vi.stubGlobal('URL', class extends URL {
      static override createObjectURL = create;
      static override revokeObjectURL = revoke;
    });
    vi.mocked(apiRequestBlobResponse).mockResolvedValue(binary([0, 13, 255]));
    await download(request, signal);
    expect(apiRequestBlobResponse).toHaveBeenCalledWith(
      '/gates/gate-a/artifacts/file-b/download?expected_gate_version=4', { signal, cache: 'no-store' },
    );
    expect(clicked).toHaveBeenCalledOnce();
    expect((clicked.mock.instances[0] as unknown as HTMLAnchorElement).download).toBe('report.bin');
    const blob = vi.mocked(create).mock.calls[0]?.[0];
    const reader = new FileReader();
    const result = new Promise<ArrayBuffer>((resolve) => {
      reader.onload = () => resolve(reader.result as ArrayBuffer);
      reader.readAsArrayBuffer(blob as Blob);
    });
    expect(new Uint8Array(await result)).toEqual(Uint8Array.of(0, 13, 255));
    await waitFor(() => expect(revoke).toHaveBeenCalledWith('blob:fixture'));
  });

  it('rejects fallback over 64 MiB before the network and truncated bytes before the browser click', async () => {
    const { downloadGateArtifact: download } = await vi.importActual<typeof import('../api/runDetailApi')>('../api/runDetailApi');
    const signal = new AbortController().signal;
    vi.stubGlobal('showSaveFilePicker', undefined);
    const clicked = vi.spyOn(HTMLAnchorElement.prototype, 'click').mockImplementation(() => undefined);
    await expect(download({ ...request, sizeBytes: 64 * 1024 * 1024 + 1 }, signal)).rejects.toBeInstanceOf(RangeError);
    expect(apiRequestBlobResponse).not.toHaveBeenCalled();
    vi.mocked(apiRequestBlobResponse).mockResolvedValue(binary([0, 1], 3));
    await expect(download(request, signal)).rejects.toThrow();
    expect(clicked).not.toHaveBeenCalled();
  });

  it('uses the file handle for chunked output and discards a partial transfer', async () => {
    const { downloadGateArtifact: download } = await vi.importActual<typeof import('../api/runDetailApi')>('../api/runDetailApi');
    const signal = new AbortController().signal;
    const target = { write: vi.fn<(chunk: Uint8Array) => void>(), close: vi.fn(), abort: vi.fn(async () => undefined) };
    const picker = vi.fn(async () => ({ createWritable: async () => target }));
    vi.stubGlobal('showSaveFilePicker', picker);
    vi.mocked(apiRequestBlobResponse).mockResolvedValueOnce(binary([0, 13, 255])).mockResolvedValueOnce(binary([0, 1], 3));
    await download(request, signal);
    expect(picker).toHaveBeenCalledWith({ suggestedName: 'report.bin' });
    expect(Array.from(target.write.mock.calls[0]![0])).toEqual([0, 13, 255]);
    expect(target.close).toHaveBeenCalledOnce();
    await expect(download(request, signal)).rejects.toThrow();
    expect(target.abort).toHaveBeenCalledOnce();
    expect(target.close).toHaveBeenCalledOnce();
  });
});

describe('useNodeDetail artifacts', () => {
  beforeEach(() => {
    vi.resetAllMocks();
    vi.mocked(fetchAiExecutionDetails).mockResolvedValue({ renderedPrompt: '', skillRefs: [], subagentRefs: [] });
    vi.mocked(fetchNodeArtifacts).mockResolvedValue([]);
    vi.mocked(fetchArtifactContent).mockResolvedValue('generated result');
  });

  afterEach(cleanup);

  function activeGate() {
    return {
      gate_id: 'g1', resource_version: 12, status: 'awaiting_input', node_execution_id: 'input-attempt',
      payload: {
        downloadable_artifacts: [
          { artifact_version_id: 'artifact-1', node_execution_id: 'execution-1', filename: 'report.bin', size_bytes: 512001 },
        ],
      },
    };
  }

  it('uses the open gate version and exact selected producer on click even when preview refuses the file', async () => {
    vi.mocked(fetchArtifactContent).mockRejectedValue(new Error('Preview too large'));
    vi.mocked(fetchNodeArtifacts).mockResolvedValue([artifact()]);
    const pending = deferred<void>();
    vi.mocked(downloadGateArtifact).mockReturnValueOnce(pending.promise);
    const args = { ...execution(props(), 'succeeded'), currentGate: activeGate() };
    const { result, rerender, unmount } = renderHook(useNodeDetail, { initialProps: args });
    await waitFor(() => expect(result.current.artifactContentError).toBe('Preview too large'));
    expect(result.current.canDownloadArtifact).toBe(true);
    act(() => {
      void result.current.downloadSelectedArtifact();
      void result.current.downloadSelectedArtifact();
    });
    expect(downloadGateArtifact).toHaveBeenCalledTimes(1);
    expect(downloadGateArtifact).toHaveBeenCalledWith({
      gateId: 'g1', gateVersion: 12, artifactVersionId: 'artifact-1', filename: 'report.bin', sizeBytes: 512001,
    }, expect.any(AbortSignal));
    const signal = vi.mocked(downloadGateArtifact).mock.calls[0]![1];
    rerender({ ...args, currentGate: { ...activeGate(), status: 'approved' } });
    expect(result.current.canDownloadArtifact).toBe(false);
    expect(signal.aborted).toBe(true);
    await act(async () => { pending.resolve(); });
    rerender({ ...args, nodeExecution: execution(props(), 'succeeded', 'historical-attempt').nodeExecution });
    expect(result.current.canDownloadArtifact).toBe(false);
    unmount();
  });

  it('refreshes on a version conflict and requires an explicit new selection', async () => {
    vi.mocked(fetchNodeArtifacts).mockResolvedValue([artifact()]);
    vi.mocked(downloadGateArtifact).mockRejectedValueOnce({ status: 409, code: 'GATE_VERSION_CONFLICT' });
    const onRunUpdated = vi.fn();
    const args = { ...execution(props(), 'succeeded'), currentGate: activeGate(), onRunUpdated };
    const { result, rerender } = renderHook(useNodeDetail, { initialProps: args });
    await waitFor(() => expect(result.current.canDownloadArtifact).toBe(true));
    await act(async () => result.current.downloadSelectedArtifact());
    expect(onRunUpdated).toHaveBeenCalledOnce();
    expect(result.current.artifactDownloadBusy).toBe(false);
    expect(result.current.canDownloadArtifact).toBe(false);
    expect(result.current.artifactDownloadError).toMatch(/select.*again/i);
    rerender({ ...args, currentGate: { ...activeGate(), resource_version: 13 } });
    expect(result.current.canDownloadArtifact).toBe(false);
    act(() => result.current.setSelectedProducedArtifactKey(result.current.producedArtifactRows[0]!.key));
    expect(result.current.canDownloadArtifact).toBe(true);
  });

  it.each([403, 404, 502])('hides the raw response and releases download after HTTP %s', async (status) => {
    vi.mocked(fetchNodeArtifacts).mockResolvedValue([artifact()]);
    vi.mocked(downloadGateArtifact).mockRejectedValue({ status, message: 'private-path' });
    const { result } = renderHook(useNodeDetail, {
      initialProps: { ...execution(props(), 'succeeded'), currentGate: activeGate() },
    });
    await waitFor(() => expect(result.current.canDownloadArtifact).toBe(true));
    await act(async () => result.current.downloadSelectedArtifact());
    expect(result.current.artifactDownloadBusy).toBe(false);
    expect(result.current.artifactDownloadError).not.toContain('private-path');
    expect(result.current.artifactDownloadError).not.toBe('');
  });

  it('aborts the authorized request on unmount', async () => {
    vi.mocked(fetchNodeArtifacts).mockResolvedValue([artifact()]);
    const pending = deferred<void>();
    vi.mocked(downloadGateArtifact).mockReturnValueOnce(pending.promise);
    const { result, unmount } = renderHook(useNodeDetail, {
      initialProps: { ...execution(props(), 'succeeded'), currentGate: activeGate() },
    });
    await waitFor(() => expect(result.current.canDownloadArtifact).toBe(true));
    act(() => { void result.current.downloadSelectedArtifact(); });
    const signal = vi.mocked(downloadGateArtifact).mock.calls[0]![1];
    unmount();
    expect(signal.aborted).toBe(true);
    pending.resolve();
  });

  it.each(['ai', 'command', 'human_input'])('loads artifacts when the selected %s node completes', async (kind) => {
    const args = props(kind);
    const { result, rerender } = renderHook(useNodeDetail, { initialProps: args });
    await waitFor(() => expect(result.current.artifactsLoading).toBe(false));
    expect(result.current.producedArtifactRows[0]?.artifact).toBeNull();

    vi.mocked(fetchNodeArtifacts).mockResolvedValue([artifact()]);
    rerender(execution(args, 'succeeded'));

    await waitFor(() => expect(result.current.selectedArtifactContent).toBe('generated result'), { timeout: 1000 });
    expect(result.current.producedArtifactRows[0]?.artifact?.artifact_version_id).toBe('artifact-1');
    expect(fetchNodeArtifacts).toHaveBeenCalledTimes(2);
  });

  it('refreshes another attempt with the same status and its subsequent completion', async () => {
    const args = props();
    const { result, rerender } = renderHook(useNodeDetail, { initialProps: args });
    await flush();
    rerender(execution(args, 'running', 'execution-2'));
    await flush();
    expect(fetchNodeArtifacts).toHaveBeenCalledTimes(2);
    vi.mocked(fetchNodeArtifacts).mockResolvedValue([artifact()]);
    rerender(execution(args, 'succeeded', 'execution-2'));
    await flush();
    expect(fetchNodeArtifacts).toHaveBeenCalledTimes(3);
    expect(result.current.selectedArtifactContent).toBe('generated result');
  });

  it.each(['succeeded', 'failed', 'cancelled'])('keeps a truly missing artifact absent after %s', async (status) => {
    const args = props();
    const { result, rerender } = renderHook(useNodeDetail, { initialProps: args });
    await flush();
    rerender(execution(args, status));
    await flush();
    expect(fetchNodeArtifacts).toHaveBeenCalledTimes(2);
    expect(result.current.producedArtifactRows[0]?.artifact).toBeNull();
    expect(fetchArtifactContent).not.toHaveBeenCalled();
  });

  it('preserves the second selected declaration when its artifact appears', async () => {
    const args = props();
    args.nodeModel!.data!.producedArtifacts.push({ path: 'second.md', scope: 'run' });
    const { result, rerender } = renderHook(useNodeDetail, { initialProps: args });
    await flush();
    const secondKey = result.current.producedArtifactRows[1]!.key;
    act(() => result.current.setSelectedProducedArtifactKey(secondKey));
    vi.mocked(fetchNodeArtifacts).mockResolvedValue([
      artifact(), artifact({ artifact_version_id: 'artifact-2', path: 'second.md' }),
    ]);
    rerender(execution(args, 'succeeded'));
    await flush();
    expect(result.current.selectedProducedArtifactKey).toBe(secondKey);
    expect(fetchArtifactContent).toHaveBeenCalledWith('run-1', 'artifact-2');
    expect(result.current.selectedArtifactContent).toBe('generated result');
  });

  it('reloads a new version with the same ID after rework and hides old content while loading', async () => {
    const args = execution(props(), 'succeeded');
    vi.mocked(fetchNodeArtifacts).mockResolvedValue([artifact()]);
    const { result, rerender } = renderHook(useNodeDetail, { initialProps: args });
    await flush();
    expect(result.current.selectedArtifactContent).toBe('generated result');
    rerender(execution(args, 'running', 'execution-2'));
    await flush();
    expect(fetchArtifactContent).toHaveBeenCalledTimes(1);
    const nextContent = deferred<string>();
    vi.mocked(fetchNodeArtifacts).mockResolvedValue([artifact({ version_no: 2 })]);
    vi.mocked(fetchArtifactContent).mockReturnValue(nextContent.promise);
    rerender(execution(args, 'succeeded', 'execution-2'));
    await flush();
    expect(result.current.selectedProducedArtifactRow?.artifact?.version_no).toBe(2);
    expect(result.current.artifactContentLoading).toBe(true);
    expect(result.current.selectedArtifactContent).toBe('');
    await act(async () => nextContent.resolve('updated result'));
    expect(result.current.selectedArtifactContent).toBe('updated result');
    expect(fetchArtifactContent).toHaveBeenCalledTimes(2);
  });

  it('ignores an earlier empty list arriving after completion', async () => {
    const old = deferred<NodeArtifact[]>();
    vi.mocked(fetchNodeArtifacts).mockReturnValueOnce(old.promise).mockResolvedValue([artifact()]);
    const args = props();
    const { result, rerender } = renderHook(useNodeDetail, { initialProps: args });
    rerender(execution(args, 'succeeded'));
    await flush();
    await act(async () => old.resolve([]));
    expect(result.current.nodeArtifacts).toEqual([artifact()]);
    expect(result.current.selectedArtifactContent).toBe('generated result');
  });

  it.each(['resolve', 'reject'] as const)('does not let an obsolete list %s finish a newer loading state', async (outcome) => {
    const old = deferred<NodeArtifact[]>();
    const current = deferred<NodeArtifact[]>();
    vi.mocked(fetchNodeArtifacts).mockReturnValueOnce(old.promise).mockReturnValueOnce(current.promise);
    const args = props();
    const { result, rerender } = renderHook(useNodeDetail, { initialProps: args });
    rerender(execution(args, 'succeeded'));
    await act(async () => { if (outcome === 'resolve') old.resolve([]); else old.reject(new Error('obsolete')); });
    expect(result.current.artifactsLoading).toBe(true);
    expect(result.current.artifactsError).toBe('');
    await act(async () => current.resolve([artifact()]));
    expect(result.current.selectedArtifactContent).toBe('generated result');
  });

  it.each(['run', 'node'])('hides known artifacts immediately on a %s change and waits for the new list', async (context) => {
    vi.mocked(fetchNodeArtifacts).mockResolvedValueOnce([artifact()]);
    const next = deferred<NodeArtifact[]>();
    vi.mocked(fetchNodeArtifacts).mockReturnValueOnce(next.promise);
    const args = props();
    const { result, rerender } = renderHook(useNodeDetail, { initialProps: args });
    await flush();
    expect(result.current.selectedArtifactContent).toBe('generated result');
    rerender(context === 'run' ? { ...args, runId: 'run-2' } : { ...args, nodeModel: { ...args.nodeModel, id: 'node-2' } });
    expect(result.current.nodeArtifacts).toEqual([]);
    expect(result.current.selectedArtifactContent).toBe('');
    expect(result.current.artifactsLoading).toBe(true);
    // The old node is also present in the run-wide response; it must not leak into node-2.
    const nextArtifact = artifact({ node_id: context === 'node' ? 'node-2' : 'node-1', artifact_version_id: 'artifact-2' });
    await act(async () => next.resolve(context === 'node' ? [artifact(), nextArtifact] : [nextArtifact]));
    expect(result.current.nodeArtifacts).toEqual([nextArtifact]);
    expect(fetchArtifactContent).toHaveBeenLastCalledWith(context === 'run' ? 'run-2' : 'run-1', 'artifact-2');
  });

  it.each(['run', 'node'])('ignores an old pending list after a %s change', async (context) => {
    const old = deferred<NodeArtifact[]>();
    vi.mocked(fetchNodeArtifacts).mockReturnValueOnce(old.promise).mockResolvedValue([]);
    const args = props();
    const { result, rerender } = renderHook(useNodeDetail, { initialProps: args });
    rerender(context === 'run' ? { ...args, runId: 'run-2' } : { ...args, nodeModel: { ...args.nodeModel, id: 'node-2' } });
    await flush();
    await act(async () => old.resolve([artifact()]));
    expect(result.current.nodeArtifacts).toEqual([]);
    expect(fetchArtifactContent).not.toHaveBeenCalled();
  });

  it.each(['resolve', 'reject'] as const)('ignores an obsolete content %s after loading a new version', async (outcome) => {
    const old = deferred<string>();
    vi.mocked(fetchNodeArtifacts).mockResolvedValue([artifact()]);
    vi.mocked(fetchArtifactContent).mockReturnValueOnce(old.promise).mockResolvedValue('new version');
    const args = props();
    const { result, rerender } = renderHook(useNodeDetail, { initialProps: args });
    await flush();
    vi.mocked(fetchNodeArtifacts).mockResolvedValue([artifact({ version_no: 2 })]);
    rerender(execution(args, 'succeeded'));
    await flush();
    await act(async () => { if (outcome === 'resolve') old.resolve('old version'); else old.reject(new Error('obsolete')); });
    expect(result.current.selectedArtifactContent).toBe('new version');
    expect(result.current.artifactContentError).toBe('');
    expect(result.current.artifactContentLoading).toBe(false);
  });

  it.each(['run', 'node', 'artifact'])('ignores old content errors while the new %s content is loading', async (context) => {
    const old = deferred<string>();
    const current = deferred<string>();
    const args = props();
    args.nodeModel!.data!.producedArtifacts.push({ path: 'second.md', scope: 'run' });
    vi.mocked(fetchNodeArtifacts).mockResolvedValue([
      artifact(), artifact({ artifact_version_id: 'artifact-2', path: 'second.md' }),
      artifact({ artifact_version_id: 'artifact-3', node_id: 'node-2' }),
    ]);
    vi.mocked(fetchArtifactContent).mockReturnValueOnce(old.promise).mockReturnValueOnce(current.promise);
    const { result, rerender } = renderHook(useNodeDetail, { initialProps: args });
    await flush();
    if (context === 'artifact') act(() => result.current.setSelectedProducedArtifactKey(result.current.producedArtifactRows[1]!.key));
    else rerender(context === 'run' ? { ...args, runId: 'run-2' } : { ...args, nodeModel: { ...args.nodeModel, id: 'node-2' } });
    await flush();
    await act(async () => old.reject(new Error('obsolete content error')));
    expect(result.current.artifactContentError).toBe('');
    expect(result.current.artifactContentLoading).toBe(true);
    await act(async () => current.resolve('current content'));
    expect(result.current.selectedArtifactContent).toBe('current content');
  });

  it('does not refetch identical execution snapshots or unchanged content versions', async () => {
    const args = props();
    vi.mocked(fetchNodeArtifacts).mockResolvedValue([artifact()]);
    const { rerender } = renderHook(useNodeDetail, { initialProps: args });
    await flush();
    for (let i = 0; i < 3; i++) {
      rerender({ ...args, nodeExecution: { ...args.nodeExecution }, nodeModel: { ...args.nodeModel } });
      await flush();
    }
    expect(fetchNodeArtifacts).toHaveBeenCalledTimes(1);
    expect(fetchArtifactContent).toHaveBeenCalledTimes(1);
    rerender(execution(args, 'succeeded'));
    await flush();
    expect(fetchNodeArtifacts).toHaveBeenCalledTimes(2);
    expect(fetchArtifactContent).toHaveBeenCalledTimes(1);
  });

  it.each(['run', 'node', 'kind', 'declarations'])('does not request artifacts without applicable %s', async (missing) => {
    const args = props();
    if (missing === 'run') args.runId = null;
    if (missing === 'node') args.nodeModel = null;
    if (missing === 'kind') args.isArtifactsTabEligibleNode = false;
    if (missing === 'declarations') args.nodeModel!.data!.producedArtifacts = [];
    const { result } = renderHook(useNodeDetail, { initialProps: args });
    await flush();
    expect(fetchNodeArtifacts).not.toHaveBeenCalled();
    expect(fetchArtifactContent).not.toHaveBeenCalled();
    expect(result.current.artifactsLoading).toBe(false);
  });

  it('clears known content when the panel is no longer eligible', async () => {
    const args = props();
    vi.mocked(fetchNodeArtifacts).mockResolvedValue([artifact()]);
    const { result, rerender } = renderHook(useNodeDetail, { initialProps: args });
    await flush();
    rerender({ ...args, isArtifactsTabEligibleNode: false });
    await flush();
    expect(result.current.nodeArtifacts).toEqual([]);
    expect(result.current.selectedArtifactContent).toBe('');
    expect(fetchNodeArtifacts).toHaveBeenCalledTimes(1);
    expect(fetchArtifactContent).toHaveBeenCalledTimes(1);
  });

  it('keeps known data on a list failure and recovers on the next attempt', async () => {
    const args = props();
    vi.mocked(fetchNodeArtifacts).mockResolvedValueOnce([artifact()]).mockRejectedValueOnce(new Error('network unavailable'));
    const { result, rerender } = renderHook(useNodeDetail, { initialProps: args });
    await flush();
    rerender(execution(args, 'succeeded'));
    await flush();
    expect(result.current.artifactsError).toBe('network unavailable');
    expect(result.current.nodeArtifacts).toEqual([artifact()]);
    expect(result.current.selectedArtifactContent).toBe('generated result');
    vi.mocked(fetchNodeArtifacts).mockResolvedValue([artifact({ version_no: 2 })]);
    vi.mocked(fetchArtifactContent).mockResolvedValue('recovered result');
    rerender(execution(args, 'running', 'execution-2'));
    await flush();
    expect(result.current.artifactsError).toBe('');
    expect(result.current.selectedArtifactContent).toBe('recovered result');
  });

  it.each(['list', 'content'])('ignores a pending %s response after unmount', async (resource) => {
    const list = deferred<NodeArtifact[]>();
    const content = deferred<string>();
    vi.mocked(fetchNodeArtifacts).mockImplementation(() => resource === 'list' ? list.promise : Promise.resolve([artifact()]));
    vi.mocked(fetchArtifactContent).mockReturnValue(content.promise);
    const { result, unmount } = renderHook(useNodeDetail, { initialProps: props() });
    await flush();
    const before = result.current;
    unmount();
    await act(async () => { list.resolve([artifact()]); content.resolve('late result'); });
    expect(result.current).toBe(before);
    if (resource === 'list') expect(fetchArtifactContent).not.toHaveBeenCalled();
  });
});
});

describe('useRunPolling.test', () => {
/**
 * useRunPolling (flow-debug): специализированный опросщик run/nodes для FlowDebugger.
 *
 * Пины планировщика:
 *   - ровно 2 запроса на тик (/runs/:id + /runs/:id/nodes), к /runs/:id/gates — ноль;
 *   - на терминальном статусе опрос останавливается (enabled flip), refresh() после
 *     retry и смена runId перезапускают его;
 *   - AbortError глотается без записи в error;
 *   - адаптивный интервал: 5s пока run активен, 10s пока run неизвестен.
 */




function callPaths(): string[] {
  return vi.mocked(apiRequest).mock.calls.map(([path]) => path);
}

function mockRunResponse(status: string): void {
  vi.mocked(apiRequest).mockImplementation(async (path: string) => {
    if (path.endsWith('/nodes')) return [];
    return { run_id: 'run-1', status };
  });
}

async function tickFor(ms: number): Promise<void> {
  await act(async () => {
    vi.advanceTimersByTime(ms);
    for (let i = 0; i < 10; i += 1) {
      await Promise.resolve();
    }
  });
}

describe('useRunPolling (flow-debug)', () => {
  beforeEach(() => {
    vi.useFakeTimers();
    vi.mocked(apiRequest).mockReset();
  });

  afterEach(() => {
    vi.useRealTimers();
  });

  it('does NOT fetch when runId is missing', async () => {
    renderHook(() => useRunPolling(null));
    await tickFor(0);
    expect(callPaths()).toEqual([]);
  });

  it('fetches exactly run + nodes per tick and never /gates', async () => {
    mockRunResponse('running');
    renderHook(() => useRunPolling('run-1'));
    await tickFor(0);
    expect(callPaths()).toEqual(['/runs/run-1', '/runs/run-1/nodes']);
    await tickFor(5000);
    expect(callPaths()).toEqual([
      '/runs/run-1', '/runs/run-1/nodes',
      '/runs/run-1', '/runs/run-1/nodes',
    ]);
    expect(callPaths().filter((path) => path.includes('/gates'))).toHaveLength(0);
  });

  it('stops polling at terminal status and restarts after refresh() of a retried run', async () => {
    mockRunResponse('completed');
    const { result } = renderHook(() => useRunPolling('run-1'));
    await tickFor(0);
    expect(callPaths()).toHaveLength(2);
    expect(result.current.isActive).toBe(false);
    await tickFor(60000);
    expect(callPaths()).toHaveLength(2);

    // retry: бэкенд перевёл ран в активный; refresh() переворачивает enabled —
    // планировщик перезапускается немедленным тиком и дальше тикает каждые 5s.
    mockRunResponse('running');
    await act(async () => {
      await result.current.refresh();
    });
    expect(result.current.isActive).toBe(true);
    await tickFor(0);
    await tickFor(5000);
    expect(callPaths().filter((path) => path === '/runs/run-1')).toHaveLength(4);
  });

  it('restarts polling for a new runId even after a terminal run', async () => {
    mockRunResponse('completed');
    const { rerender } = renderHook(
      ({ runId }: { runId: string | null }) => useRunPolling(runId),
      { initialProps: { runId: 'run-1' } },
    );
    await tickFor(0);
    expect(callPaths()).toHaveLength(2);

    vi.mocked(apiRequest).mockImplementation(async (path: string) => {
      if (path.endsWith('/nodes')) return [];
      return { run_id: 'run-2', status: 'running' };
    });
    rerender({ runId: 'run-2' });
    await tickFor(0);
    expect(callPaths().slice(2)).toEqual(['/runs/run-2', '/runs/run-2/nodes']);
    await tickFor(5000);
    expect(callPaths().filter((path) => path === '/runs/run-2')).toHaveLength(2);
  });

  it('swallows AbortError without setting error', async () => {
    vi.mocked(apiRequest).mockImplementation(async () => {
      const err = new Error('aborted');
      err.name = 'AbortError';
      throw err;
    });
    const { result } = renderHook(() => useRunPolling('run-1'));
    await tickFor(0);
    expect(result.current.error).toBeNull();
  });

  it('polls at 5s once the run is active, but 10s while the run is unknown', async () => {
    vi.mocked(apiRequest).mockImplementation(async (path: string) => {
      if (path.endsWith('/nodes')) return [];
      throw new Error('network down');
    });
    renderHook(() => useRunPolling('run-1'));
    await tickFor(0);
    expect(callPaths()).toHaveLength(2);
    await tickFor(5000);
    expect(callPaths()).toHaveLength(2);
    await tickFor(5000);
    expect(callPaths()).toHaveLength(4);
  });

  it('refresh() resets loading around the direct reload', async () => {
    mockRunResponse('running');
    const { result } = renderHook(() => useRunPolling('run-1'));
    await tickFor(0);
    expect(result.current.loading).toBe(false);

    let resolveRun: (value: unknown) => void = () => {};
    vi.mocked(apiRequest).mockImplementation(async (path: string) => {
      if (path.endsWith('/nodes')) return [];
      return new Promise((resolve) => {
        resolveRun = resolve;
      });
    });
    let refreshPromise: Promise<void> = Promise.resolve();
    await act(async () => {
      refreshPromise = result.current.refresh();
      await Promise.resolve();
    });
    expect(result.current.loading).toBe(true);
    await act(async () => {
      resolveRun({ run_id: 'run-1', status: 'running' });
      await refreshPromise;
    });
    expect(result.current.loading).toBe(false);
  });
});
});
