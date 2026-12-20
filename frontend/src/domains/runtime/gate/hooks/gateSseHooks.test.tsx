import { act, cleanup, renderHook } from '@testing-library/react';
import type { PropsWithChildren } from 'react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { apiRequest } from '@shared/api/request';
import { streamSseEvents } from '@shared/api/sse';
import { RunEventSessionContext } from '@shared/auth/RunEventSessionContext';
import type { RunProjection } from '@shared/lib/runEventFeed';
import { commentFixture } from '../testing/commentFixtures';
import { reviewFixture } from '../testing/reviewFixtures';
import { useGate } from './useGate';
import { useGateClarification } from './useGateClarification';

vi.mock('@shared/api/request', async () => ({
  ...await vi.importActual('@shared/api/request'), apiRequest: vi.fn(),
}));
vi.mock('@shared/api/sse', () => ({ streamSseEvents: vi.fn() }));
vi.mock('@shared/auth/AuthContext', () => ({ useAuth: () => ({ user: { id: 'alice', roles: [] }, token: 'test' }) }));

const wrapper = ({ children }: PropsWithChildren) => <RunEventSessionContext.Provider value="gate-sse-session">{children}</RunEventSessionContext.Provider>;
type StreamOptions = Parameters<typeof streamSseEvents>[0];
let streams: { options: StreamOptions; close: (outcome: 'closed' | 'disabled') => void }[];
let disabled: boolean;
let gateVersion: number;
let commandStatus: 'accepted' | 'applied';
let clarificationStatus: 'awaiting_input' | 'submitted';
let approvalPhase: 'AWAITING_ASSIGNEE_DECISION' | 'APPROVED';
let comments: ReturnType<typeof commentFixture>[];

function projection(revision: number, gate: number): RunProjection {
  return {
    schemaVersion: 1, runId: 'run-1', projectId: 'project', projectName: 'Project', revision,
    resourceVersion: 1, status: 'WAITING_GATE', currentNodeId: 'review', queuedReason: null, queuedGateId: null,
    createdAt: '2026-12-01T10:00:00Z', startedAt: null, finishedAt: null, clearedAt: null,
    createdBy: 'alice', flowCanonicalName: 'flow@1', launchSource: 'RUN_CONSOLE', debugMode: false,
    targetBranch: 'main', workBranch: 'run-1', publishMode: 'LOCAL', publishStatus: 'PENDING', publishErrorStep: null,
    errorCode: null, workerId: 'worker_solo', featureRequestPreview: null, currentGate: null,
    repositories: [], repositoriesComplete: true, sectionRevisions: { schemaVersion: 1, gate, audit: revision,
      externalGate: 0, outboundHooks: 0, pullRequests: 0 }, changes: ['GATE_CHANGED'],
  };
}
function snapshot(revision: number, gate: number) {
  streams.at(-1)!.options.onEvent({ event: 'run.snapshot', data: JSON.stringify({ schemaVersion: 1, snapshotId: 'snapshot',
    complete: true, part: 0, runs: [projection(revision, gate)] }) });
}
function update(revision: number, gate: number) {
  streams.at(-1)!.options.onEvent({ event: 'run.updated', data: JSON.stringify(projection(revision, gate)) });
}
async function tick(ms = 0) { await act(async () => { await vi.advanceTimersByTimeAsync(ms); }); }
const paths = ['/runs/run-1', '/runtime/gates/gate-1/review', '/runtime/gates/gate-1/review-comments',
  '/gates/gate-1/commands/command-1', '/gates/clarification-1/clarification'];
const count = (path: string) => vi.mocked(apiRequest).mock.calls.filter(([url]) => url === path).length;
const counts = () => paths.map(count);

beforeEach(() => {
  vi.useFakeTimers(); vi.spyOn(Math, 'random').mockReturnValue(0.5);
  streams = []; disabled = false; gateVersion = 3; commandStatus = 'accepted'; clarificationStatus = 'awaiting_input';
  approvalPhase = 'AWAITING_ASSIGNEE_DECISION'; comments = [commentFixture()];
  vi.mocked(streamSseEvents).mockReset().mockImplementation((options) => new Promise(resolve => {
    streams.push({ options, close: resolve });
    if (disabled) resolve('disabled');
    else options.signal.addEventListener('abort', () => resolve('closed'), { once: true });
  }));
  vi.mocked(apiRequest).mockReset().mockImplementation(async path => {
    if (path === '/runs/run-1') return { run_id: 'run-1', current_gate: { gate_id: 'gate-1', gate_kind: 'human_approval',
      status: approvalPhase.toLowerCase(), node_execution_id: 'exec-1', resource_version: gateVersion, latest_command_id: 'command-1' } };
    if (path === '/gates/gate-1/changes') return { git_changes: [{ path: 'src/a.ts' }] };
    if (path === '/runtime/gates/gate-1/review') return reviewFixture({ phase: approvalPhase, gate_version: gateVersion });
    if (path === '/runtime/gates/gate-1/review-comments') return comments;
    if (path === '/gates/gate-1/commands/command-1') return { gate_id: 'gate-1', command_id: 'command-1', status: commandStatus };
    if (path === '/gates/clarification-1/clarification') return { gate_id: 'clarification-1', gate_kind: 'ai_clarification',
      run_id: 'run-1', status: clarificationStatus, can_answer: clarificationStatus === 'awaiting_input' };
    throw new Error(`unexpected ${path}`);
  });
});
afterEach(() => { cleanup(); vi.restoreAllMocks(); vi.useRealTimers(); });

describe('Gate sections on shared Run feed', () => {
  it('updates all Gate reads by revision, preserves drafts and avoids rereading unchanged workspace on comments', async () => {
    const { result } = renderHook(() => ({ gate: useGate({ runId: 'run-1', gateId: 'gate-1' }),
      clarification: useGateClarification('clarification-1', 'run-1', true) }), { wrapper });
    act(() => snapshot(1, 1));
    await tick(10); await tick(10);
    expect(result.current.gate.review.state?.gate_version).toBe(3);
    expect(result.current.gate.comments.comments).toHaveLength(1);
    expect(result.current.gate.commandStatus).toBe('accepted');
    expect(result.current.clarification.gate?.status).toBe('awaiting_input');
    expect(counts().every(value => value > 0)).toBe(true);
    expect(streams).toHaveLength(1);
    const initial = counts();
    const changes = count('/gates/gate-1/changes');
    act(() => { result.current.gate.comments.setGeneralBody('unsent comment'); result.current.gate.setReworkInstruction('draft rework'); });
    await tick(5_000);
    act(() => update(2, 1));
    await tick(10);
    expect(counts()).toEqual(initial);

    gateVersion = 4; commandStatus = 'applied'; clarificationStatus = 'submitted'; comments = [...comments, commentFixture({ id: 'second' })];
    act(() => update(3, 3));
    await tick(10);
    expect(counts()).toEqual(initial.map(value => value + 1));
    expect(count('/gates/gate-1/changes')).toBe(changes);
    expect(result.current.gate.review.state?.gate_version).toBe(4);
    expect(result.current.gate.comments.comments).toHaveLength(2);
    expect(result.current.gate.commandStatus).toBe('applied');
    expect(result.current.clarification.gate?.status).toBe('submitted');
    expect(result.current.gate.comments.generalBody).toBe('unsent comment');
    expect(result.current.gate.reworkInstruction).toBe('draft rework');
    await tick(5_000);
    expect(counts()).toEqual(initial.map(value => value + 1));
  });

  it('waits for explicit review refresh before servicing a newer Gate revision', async () => {
    const { result } = renderHook(() => useGate({ runId: 'run-1', gateId: 'gate-1' }), { wrapper });
    act(() => snapshot(1, 1));
    await tick(10); await tick(10);
    const reviewPath = '/runtime/gates/gate-1/review';
    const initial = count(reviewPath);
    const baseline = vi.mocked(apiRequest).getMockImplementation()!;
    let resolveManual!: (value: ReturnType<typeof reviewFixture>) => void;
    let manualPending = true;
    vi.mocked(apiRequest).mockImplementation((path, options) => {
      if (path === reviewPath && manualPending) {
        manualPending = false;
        return new Promise(resolve => { resolveManual = resolve; });
      }
      return baseline(path, options);
    });
    let refreshing!: ReturnType<typeof result.current.review.refresh>;
    act(() => { refreshing = result.current.review.refresh(); });
    expect(count(reviewPath)).toBe(initial + 1);
    gateVersion = 5;
    act(() => update(2, 2));
    await tick(10);
    expect(count(reviewPath)).toBe(initial + 1);
    await act(async () => {
      resolveManual(reviewFixture({ gate_version: 4 }));
      expect((await refreshing)?.gate_version).toBe(4);
    });
    await tick(10);
    expect(count(reviewPath)).toBe(initial + 2);
    expect(result.current.review.state?.gate_version).toBe(5);
  });

  it('falls back after 204, clears old reads and preserves a draft until the next complete snapshot', async () => {
    const { result } = renderHook(() => useGate({ runId: 'run-1', gateId: 'gate-1' }), { wrapper });
    act(() => snapshot(1, 1));
    await tick(10); await tick(10);
    act(() => result.current.comments.setGeneralBody('unsent draft'));
    const initial = counts();
    disabled = true;
    await act(async () => streams[0]!.close('closed'));
    await tick(1_100); await tick(2_100); await tick(2_100);
    expect(streams.length).toBeGreaterThan(1);
    expect(counts().slice(0, 4).every((value, i) => value > initial[i]!)).toBe(true);
    expect(result.current.comments.generalBody).toBe('unsent draft');
    disabled = false;
    await tick(30_000);
    act(() => snapshot(4, 4));
    await tick(10); await tick(10);
    const recovered = counts();
    await tick(5_000);
    expect(counts()).toEqual(recovered);
    expect(result.current.comments.generalBody).toBe('unsent draft');
  });
});
