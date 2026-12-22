import { act, cleanup, render, renderHook } from '@testing-library/react';
import type { PropsWithChildren } from 'react';
import { App } from 'antd';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { apiRequest } from '@shared/api/request';
import { streamSseEvents } from '@shared/api/sse';
import { RunEventSessionContext } from '@shared/auth/RunEventSessionContext';
import type { RunProjection, RunSectionRevisions } from '@shared/lib/runEventFeed';
import { useRunHooksPolling } from '@shared/lib/useRunHooksPolling';
import { useAuditEvents } from './useAuditEvents';
import { useNodeDetail } from './useNodeDetail';
import { usePrStates } from './usePrStates';
import { ExternalGatePanel } from '../ui/ExternalGatePanel';

vi.mock('@shared/api/sse', () => ({ streamSseEvents: vi.fn() }));
vi.mock('@shared/api/request', async () => ({
  ...await vi.importActual<typeof import('@shared/api/request')>('@shared/api/request'),
  apiRequest: vi.fn(),
}));

const streams: Parameters<typeof streamSseEvents>[0][] = [];
const revisions = (patch: Partial<RunSectionRevisions> = {}): RunSectionRevisions => ({
  schemaVersion: 1, gate: 0, audit: 0, externalGate: 0, outboundHooks: 0, pullRequests: 0, ...patch,
});
const wrapper = ({ children }: PropsWithChildren) => (
  <RunEventSessionContext.Provider value="panel-session"><App>{children}</App></RunEventSessionContext.Provider>
);

function projection(revision: number, patch: Partial<RunSectionRevisions> = {}): RunProjection {
  return {
    schemaVersion: 1, runId: 'run-1', projectId: 'p', projectName: 'Project', revision, resourceVersion: 1,
    status: 'AWAITING_MERGE', currentNodeId: 'node', queuedReason: null, queuedGateId: null,
    createdAt: '2026-12-01T10:00:00Z', startedAt: null, finishedAt: null, clearedAt: null,
    createdBy: 'alice', flowCanonicalName: 'flow@1', launchSource: 'RUN_CONSOLE', debugMode: false,
    targetBranch: 'main', workBranch: 'run-1', publishMode: 'PR', publishStatus: 'SUCCEEDED',
    publishErrorStep: null, errorCode: null, workerId: 'worker_solo', featureRequestPreview: 'Task',
    currentGate: null, repositories: [], repositoriesComplete: true, sectionRevisions: revisions(patch),
  };
}

function emit(event: string, value: unknown): void {
  act(() => streams.at(-1)!.onEvent({ event, data: JSON.stringify(value) }));
}

function snapshot(): void {
  emit('run.snapshot', { schemaVersion: 1, snapshotId: 'panels', complete: true, part: 0, runs: [projection(1)] });
}

async function tick(ms = 1): Promise<void> {
  await act(async () => { await vi.advanceTimersByTimeAsync(ms); });
}

const counts = () => {
  const paths = vi.mocked(apiRequest).mock.calls.map(([path]) => path);
  return {
    audit: paths.filter((path) => path.includes('/audit/query') && !path.includes('prompt_package_built')).length,
    prompt: paths.filter((path) => path.includes('prompt_package_built')).length,
    hooks: paths.filter((path) => path.endsWith('/outbound-records')).length,
    pr: paths.filter((path) => path.endsWith('/pr-states')).length,
    external: paths.filter((path) => path.includes('/external-gates?')).length,
    exchanges: paths.filter((path) => path.endsWith('/exchanges')).length,
  };
};

let prompt = '';
let delivered = false;
let merged = false;
let exchangeStatus = 'WAITING';

function usePanels(visible: boolean, awaitingMerge: boolean) {
  const audit = useAuditEvents({ runId: 'run-1', enabled: visible, autoRefresh: true });
  const detail = useNodeDetail({
    runId: 'run-1', nodeModel: { id: 'ai' }, nodeExecution: { node_execution_id: 'attempt', status: 'running' },
    isAiNode: true, isArtifactsTabEligibleNode: false, promptVisible: visible,
  });
  const hooks = useRunHooksPolling<string>('run-1', { enabled: visible, poll: true });
  const pr = usePrStates({ runId: 'run-1', enabled: visible, repeat: awaitingMerge });
  return { audit, detail, hooks, pr };
}

beforeEach(() => {
  streams.length = 0;
  prompt = '';
  delivered = false;
  merged = false;
  exchangeStatus = 'WAITING';
  vi.useFakeTimers();
  vi.mocked(streamSseEvents).mockReset().mockImplementation((options) => new Promise((resolve) => {
    streams.push(options);
    options.signal.addEventListener('abort', () => resolve('closed'), { once: true });
  }));
  vi.mocked(apiRequest).mockReset().mockImplementation(async (path) => {
    if (path.includes('prompt_package_built')) return { events: prompt ? [{ payload: { rendered_prompt: prompt } }] : [] };
    if (path.includes('/audit/query')) return { events: [{ event_id: 'audit-1' }], has_more: false };
    if (path.endsWith('/outbound-records')) return delivered ? ['delivered'] : [];
    if (path.endsWith('/pr-states')) return [{ alias: 'main', pr_number: 1, merged }];
    if (path.includes('/external-gates?')) return [{ id: 'execution', status: exchangeStatus, adapter_id: 'jenkins', deadline_at: '2026-12-01T10:00:00Z' }];
    if (path.endsWith('/exchanges')) return [{
      id: 'exchange', sequence_no: 1, observation: exchangeStatus, exchange_type: 'TRIGGER',
      direction: 'OUTBOUND', request_method: 'POST', request_url: 'https://example.test/trigger',
      created_at: '2026-12-01T10:00:00Z', duplicate_count: 0,
    }];
    throw new Error(`Unexpected request ${path}`);
  });
});

afterEach(() => { cleanup(); vi.useRealTimers(); });

describe('Run Console section panels', () => {
  it('updates audit, awaited prompt, hooks and PR observations by their own version over a shared healthy feed', async () => {
    const { result, rerender } = renderHook(({ visible, awaitingMerge }) => usePanels(visible, awaitingMerge), {
      initialProps: { visible: true, awaitingMerge: true }, wrapper,
    });
    snapshot();
    await tick();
    expect(streams).toHaveLength(1);
    expect(counts()).toMatchObject({ audit: 1, prompt: 1, hooks: 1, pr: 1 });
    await tick(30000);
    expect(counts()).toMatchObject({ audit: 1, prompt: 1, hooks: 1, pr: 1 });

    delivered = true;
    emit('run.updated', projection(2, { outboundHooks: 2 }));
    await tick();
    expect(result.current.hooks.outboundRecords).toEqual(['delivered']);
    expect(counts()).toMatchObject({ audit: 1, prompt: 1, hooks: 2, pr: 1 });

    prompt = 'Committed prompt';
    emit('run.updated', projection(3, { outboundHooks: 2, audit: 3 }));
    await tick();
    expect(result.current.detail.renderedPrompt).toBe('Committed prompt');
    expect(counts()).toMatchObject({ audit: 2, prompt: 2, hooks: 2, pr: 1 });

    merged = true;
    emit('run.updated', projection(4, { outboundHooks: 2, audit: 3, pullRequests: 4 }));
    await tick();
    expect(result.current.pr.prStates[0]?.merged).toBe(true);
    expect(counts()).toMatchObject({ audit: 2, prompt: 2, hooks: 2, pr: 2 });

    rerender({ visible: false, awaitingMerge: false });
    await tick(30000);
    expect(counts()).toMatchObject({ audit: 2, prompt: 2, hooks: 2, pr: 2 });
  });

  it('polls visible resources on HTTP 204 and reads the final PR observation when awaiting_merge ends', async () => {
    vi.mocked(streamSseEvents).mockResolvedValue('disabled');
    const { result, rerender } = renderHook(({ visible, awaitingMerge }) => usePanels(visible, awaitingMerge), {
      initialProps: { visible: true, awaitingMerge: true }, wrapper,
    });
    await tick();
    expect(counts()).toMatchObject({ audit: 1, prompt: 1, hooks: 1, pr: 1 });
    await tick(5000);
    expect(counts()).toMatchObject({ audit: 2, prompt: 2, hooks: 1, pr: 1 });
    prompt = 'Prompt by polling';
    delivered = true;
    await tick(10000);
    expect(result.current.detail.renderedPrompt).toBe('Prompt by polling');
    expect(result.current.hooks.outboundRecords).toEqual(['delivered']);
    expect(counts()).toMatchObject({ prompt: 3, hooks: 2, pr: 1 });
    await tick(15000);
    expect(counts()).toMatchObject({ prompt: 3, hooks: 3, pr: 2 });
    merged = true;
    rerender({ visible: true, awaitingMerge: false });
    await tick();
    expect(result.current.pr.prStates[0]?.merged).toBe(true);
    expect(counts().pr).toBe(3);
    await tick(30000);
    expect(counts().pr).toBe(3);
    expect(counts().hooks).toBe(5);
    const before = counts();
    rerender({ visible: false, awaitingMerge: false });
    await tick(30000);
    expect(counts()).toEqual(before);
  });

  it('re-reads the loaded audit pages on revision changes and rejects a late page for a previous filter', async () => {
    let updated = false;
    let completeOldPage!: (response: unknown) => void;
    vi.mocked(apiRequest).mockImplementation(async (path) => {
      if (path.includes('eventType=gate_opened')) return { events: [{ event_id: 'filtered' }], has_more: false };
      if (path.includes('cursor=p3')) return new Promise((resolve) => { completeOldPage = resolve; });
      if (path.includes('cursor=p2')) {
        return { events: [{ event_id: 'second' }], next_cursor: 'p3', has_more: true };
      }
      return { events: [{ event_id: updated ? 'new-first' : 'first' }], next_cursor: 'p2', has_more: true };
    });
    const { result } = renderHook(() => useAuditEvents({ runId: 'run-1', autoRefresh: true }), { wrapper });
    snapshot();
    await tick();
    await act(async () => { await result.current.fetchMore('p2'); });
    expect(result.current.events.map((event) => event.event_id)).toEqual(['first', 'second']);
    expect(result.current.nextCursor).toBe('p3');
    updated = true;
    emit('run.updated', projection(2, { audit: 2 }));
    await tick();
    expect(result.current.events.map((event) => event.event_id)).toEqual(['new-first', 'second']);
    expect(result.current.nextCursor).toBe('p3');

    act(() => { void result.current.fetchMore('p3'); });
    const oldSignal = vi.mocked(apiRequest).mock.calls.at(-1)?.[1]?.signal;
    act(() => result.current.setFilterEventType('gate_opened'));
    await tick();
    expect(oldSignal?.aborted).toBe(true);
    await act(async () => { completeOldPage({ events: [{ event_id: 'stale' }], has_more: false }); });
    expect(result.current.events.map((event) => event.event_id)).toEqual(['filtered']);
    expect(result.current.nextCursor).toBeNull();
    expect(result.current.filterEventType).toBe('gate_opened');
  });

  it('preserves expanded audit entries while the panel is hidden and resets them for a new Run', async () => {
    const { result, rerender } = renderHook(({ enabled, runId }) => useAuditEvents({ enabled, runId }),
      { initialProps: { enabled: true, runId: 'run-1' }, wrapper });
    await tick();
    act(() => result.current.setExpandedEventKeys(['event-1']));
    rerender({ enabled: false, runId: 'run-1' });
    rerender({ enabled: true, runId: 'run-1' });
    await tick();
    expect(result.current.expandedEventKeys).toEqual(['event-1']);
    rerender({ enabled: true, runId: 'run-2' });
    expect(result.current.expandedEventKeys).toEqual([]);
  });

  it('refreshes both External Gate execution and exchanges only for its own revision', async () => {
    const view = render(<ExternalGatePanel runId="run-1" nodeExecutionId="attempt" active />, { wrapper });
    snapshot();
    await tick();
    expect(counts()).toMatchObject({ external: 1, exchanges: 1 });
    emit('run.updated', projection(2, { audit: 2 }));
    await tick(10000);
    expect(counts()).toMatchObject({ external: 1, exchanges: 1 });
    exchangeStatus = 'RESOLVED';
    emit('run.updated', projection(3, { audit: 2, externalGate: 3 }));
    await tick();
    expect(counts()).toMatchObject({ external: 2, exchanges: 2 });
    view.rerender(<ExternalGatePanel runId="run-1" nodeExecutionId="attempt" active visible={false} />);
    await tick(10000);
    expect(counts()).toMatchObject({ external: 2, exchanges: 2 });
  });

  it('polls External Gate while active, reads its terminal exchange once, and stops when hidden', async () => {
    vi.mocked(streamSseEvents).mockResolvedValue('disabled');
    const view = render(<ExternalGatePanel runId="run-1" nodeExecutionId="attempt" active />, { wrapper });
    await tick();
    await tick(10000);
    expect(counts()).toMatchObject({ external: 2, exchanges: 2 });
    exchangeStatus = 'RESOLVED';
    view.rerender(<ExternalGatePanel runId="run-1" nodeExecutionId="attempt" active={false} />);
    await tick();
    expect(counts()).toMatchObject({ external: 3, exchanges: 3 });
    await tick(20000);
    expect(counts()).toMatchObject({ external: 3, exchanges: 3 });
    view.rerender(<ExternalGatePanel runId="run-1" nodeExecutionId="attempt" active visible={false} />);
    await tick(20000);
    expect(counts()).toMatchObject({ external: 3, exchanges: 3 });
  });
});
