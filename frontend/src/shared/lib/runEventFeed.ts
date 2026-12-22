import { streamSseEvents, type SseEvent } from '@shared/api/sse';
import { ApiRequestError } from '@shared/api/request';

const SECTION_KEYS = ['gate', 'audit', 'externalGate', 'outboundHooks', 'pullRequests'] as const;
export type RunReadSection = typeof SECTION_KEYS[number];
export type RunSectionRevisions = { schemaVersion: 1 } & Record<RunReadSection, number>;

export interface RunGateProjection {
  gateId: string;
  nodeExecutionId: string;
  nodeId: string;
  gateKind: string;
  status: string;
  assigneeRole: string | null;
  openedAt: string;
  closedAt: string | null;
  resourceVersion: number;
}

export interface RunAttemptProjection {
  nodeExecutionId: string;
  nodeId: string;
  nodeKind: string;
  attemptNo: number;
  status: string;
  currentLine: boolean | null;
  startedAt: string;
  finishedAt: string | null;
  errorCode: string | null;
  requestedModel: string | null;
  effectiveModel: string | null;
  resourceVersion: number;
}

export interface RunRepositoryProjection {
  alias: string;
  publishStatus: string | null;
  pushStatus: string | null;
  prStatus: string | null;
  publishCommitSha: string | null;
  prNumber: number | null;
  resourceVersion: number;
}

export interface RunProjection {
  schemaVersion: 1;
  runId: string;
  projectId: string;
  projectName: string | null;
  revision: number;
  status: string;
  currentNodeId: string | null;
  queuedReason: string | null;
  queuedGateId: string | null;
  createdAt: string;
  startedAt: string | null;
  finishedAt: string | null;
  clearedAt: string | null;
  createdBy: string;
  flowCanonicalName: string;
  launchSource: string;
  debugMode: boolean;
  targetBranch: string;
  workBranch: string;
  publishMode: string | null;
  publishStatus: string | null;
  publishErrorStep: string | null;
  errorCode: string | null;
  workerId: string | null;
  featureRequestPreview: string | null;
  resourceVersion: number;
  currentGate: RunGateProjection | null;
  attempts?: RunAttemptProjection[] | null;
  attemptsComplete?: boolean | null;
  repositories: RunRepositoryProjection[];
  repositoriesComplete: boolean;
  auditCount?: number | null;
  sectionRevisions?: RunSectionRevisions | null;
  changes?: string[];
}

export interface RunEventFilter {
  runIds?: readonly string[];
  projectIds?: readonly string[];
  page?: number;
  size?: number;
  createdBy?: string | null;
  statuses?: readonly string[] | null;
  search?: string | null;
  debugMode?: boolean | null;
  flowCanonicalName?: string | null;
  view?: 'overview';
}

export interface RunEventCounts { total: number; byStatus: Record<string, number> }

export interface RunFeedState {
  ready: boolean;
  runs: readonly RunProjection[];
  counts?: RunEventCounts;
  overview?: unknown;
  invalidated?: boolean;
  accessDenied?: boolean;
  /** Run IDs whose section revisions have remained valid since a complete snapshot. */
  sectionReadyRunIds?: readonly string[];
}

export const EMPTY_RUN_FEED: RunFeedState = { ready: false, runs: [] };
const MAX_RUNS = 200;
const MAX_REVISIONS = 2_000;

export function runEventPath(filter: RunEventFilter): string {
  const params = new URLSearchParams();
  for (const id of [...new Set(filter.runIds)].sort()) params.append('runId', id);
  for (const id of [...new Set(filter.projectIds)].sort()) params.append('projectId', id);
  if (filter.page != null) params.set('page', String(filter.page));
  if (filter.size != null) params.set('size', String(filter.size));
  if (filter.createdBy) params.set('created_by', filter.createdBy);
  if (filter.statuses?.length) params.set('status', [...new Set(filter.statuses)].sort().join(','));
  if (filter.search?.trim()) params.set('search', filter.search.trim());
  if (filter.debugMode != null) params.set('debug_mode', String(filter.debugMode));
  if (filter.flowCanonicalName) params.set('flowCanonicalName', filter.flowCanonicalName);
  if (filter.view) params.set('view', filter.view);
  const query = params.toString();
  return `/events/runs${query ? `?${query}` : ''}`;
}

function isRecord(value: unknown): value is Record<string, unknown> {
  return typeof value === 'object' && value !== null && !Array.isArray(value);
}

function validRevision(value: unknown): value is number {
  return typeof value === 'number' && Number.isSafeInteger(value) && value >= 0;
}

function validSectionRevisions(value: unknown, runRevision: number): value is RunSectionRevisions {
  return isRecord(value) && value.schemaVersion === 1 && SECTION_KEYS.every((key) => {
    const revision = value[key];
    return validRevision(revision) && revision <= runRevision;
  });
}

function sectionRevisionsAdvance(previous: RunProjection, next: RunProjection): boolean {
  const before = previous.sectionRevisions;
  const after = next.sectionRevisions;
  return before != null && after != null && SECTION_KEYS.every((key) => after[key] >= before[key]);
}

function requireProjection(value: unknown): RunProjection {
  if (!isRecord(value) || value.schemaVersion !== 1 || typeof value.runId !== 'string'
      || typeof value.projectId !== 'string' || typeof value.status !== 'string' || !validRevision(value.revision)
      || !validRevision(value.resourceVersion)
      || (value.changes != null && (!Array.isArray(value.changes) || !value.changes.every((kind) => typeof kind === 'string')))
      || (value.currentGate != null && (!isRecord(value.currentGate) || typeof value.currentGate.gateId !== 'string'
        || !validRevision(value.currentGate.resourceVersion)))
      || (value.attempts != null && (!Array.isArray(value.attempts) || !value.attempts.every((attempt) => isRecord(attempt)
        && typeof attempt.nodeExecutionId === 'string' && typeof attempt.status === 'string' && validRevision(attempt.resourceVersion))))
      || !Array.isArray(value.repositories) || !value.repositories.every((repo) => isRecord(repo) && typeof repo.alias === 'string')) {
    throw new Error('Invalid Run projection');
  }
  const projection = value as unknown as RunProjection;
  if (projection.sectionRevisions != null && !validSectionRevisions(projection.sectionRevisions, projection.revision)) {
    return { ...projection, sectionRevisions: undefined };
  }
  return projection;
}

interface Snapshot {
  id: string;
  nextPart: number;
  runs: Map<string, RunProjection>;
  sectionReadyRunIds: Set<string>;
  counts?: RunEventCounts;
  overview?: unknown;
}

class RunResyncError extends Error {
  constructor(readonly scopeChanged: boolean) { super('Run stream resynchronization required'); }
}

/** One ordered SSE connection. A snapshot only becomes visible once its final part arrives. */
export class RunFeedReducer {
  private state: RunFeedState = EMPTY_RUN_FEED;
  private snapshot: Snapshot | null = null;
  private readonly revisions = new Map<string, { revision: number; removed: boolean }>();

  constructor(private readonly detail: boolean) {}

  accept(frame: SseEvent): RunFeedState {
    if (!frame.event.startsWith('run.')) return this.state;
    const data: unknown = JSON.parse(frame.data);
    if (!isRecord(data) || data.schemaVersion !== 1) throw new Error('Unsupported Run event schema');
    if (frame.event === 'run.resync-required') throw new RunResyncError(data.reason === 'SCOPE_CHANGED');
    if (frame.event === 'run.snapshot') return this.acceptSnapshot(data);
    if (frame.event !== 'run.updated' && frame.event !== 'run.removed') return this.state;
    if (!this.state.ready || this.snapshot) throw new Error('Run delta before snapshot completion');
    const { runId, revision } = data;
    if (typeof runId !== 'string' || !validRevision(revision)) throw new Error('Invalid Run delta');
    const previous = this.revisions.get(runId);
    if (previous && revision <= previous.revision) return this.state;
    this.remember(runId, revision, frame.event === 'run.removed');
    if (frame.event === 'run.removed') {
      this.state = { ...this.state, runs: this.state.runs.filter((run) => run.runId !== runId),
        sectionReadyRunIds: this.state.sectionReadyRunIds?.filter((id) => id !== runId) };
    } else {
      const run = requireProjection(data);
      const index = this.state.runs.findIndex((item) => item.runId === runId);
      // Membership of paginated/filtered list is authoritative in grouped snapshots.
      if (index < 0 && !this.detail) return this.state;
      const runs = [...this.state.runs];
      let sectionReadyRunIds = this.state.sectionReadyRunIds;
      if (sectionReadyRunIds?.includes(runId) && (index < 0 || !sectionRevisionsAdvance(runs[index]!, run))) {
        sectionReadyRunIds = sectionReadyRunIds.filter((id) => id !== runId);
      }
      if (index < 0) runs.push(run);
      else runs[index] = run;
      this.state = { ...this.state, runs, sectionReadyRunIds };
    }
    return this.state;
  }

  private acceptSnapshot(data: Record<string, unknown>): RunFeedState {
    const id = data.snapshotId;
    const part = data.part;
    if (typeof id !== 'string' || !validRevision(part) || typeof data.complete !== 'boolean'
        || !Array.isArray(data.runs)) throw new Error('Invalid Run snapshot');
    if (part === 0) this.snapshot = { id, nextPart: 0, runs: new Map(), sectionReadyRunIds: new Set() };
    const snapshot = this.snapshot;
    if (!snapshot || snapshot.id !== id || snapshot.nextPart !== part) throw new Error('Incomplete Run snapshot');
    snapshot.nextPart++;
    if (isRecord(data.counts) && validRevision(data.counts.total) && isRecord(data.counts.byStatus)) {
      const entries = Object.entries(data.counts.byStatus);
      if (!entries.every(([, count]) => validRevision(count))) throw new Error('Invalid Run counts');
      snapshot.counts = { total: data.counts.total, byStatus: Object.fromEntries(entries) as Record<string, number> };
    }
    if (data.overview != null) snapshot.overview = data.overview;
    for (const raw of data.runs) {
      const run = requireProjection(raw);
      const known = this.revisions.get(run.runId);
      if (known?.removed && known.revision >= run.revision) continue;
      const current = this.state.runs.find((item) => item.runId === run.runId);
      if (!current && known && known.revision > run.revision) throw new Error('Run snapshot regressed');
      snapshot.runs.set(run.runId, current && current.revision > run.revision ? current : run);
      if (run.sectionRevisions != null && (!current || (run.revision >= current.revision
          && (current.sectionRevisions == null || sectionRevisionsAdvance(current, run))))) {
        snapshot.sectionReadyRunIds.add(run.runId);
      } else {
        snapshot.sectionReadyRunIds.delete(run.runId);
      }
      if (snapshot.runs.size > MAX_RUNS) throw new Error('Run snapshot exceeds limit');
    }
    if (!data.complete) {
      if (this.state.sectionReadyRunIds?.length) this.state = { ...this.state, sectionReadyRunIds: [] };
      return this.state;
    }
    for (const run of snapshot.runs.values()) this.remember(run.runId, run.revision, false);
    this.state = { ready: true, runs: [...snapshot.runs.values()], counts: snapshot.counts, overview: snapshot.overview,
      sectionReadyRunIds: [...snapshot.sectionReadyRunIds] };
    this.snapshot = null;
    return this.state;
  }

  private remember(runId: string, revision: number, removed: boolean): void {
    const previous = this.revisions.get(runId);
    if (previous && previous.revision > revision) return;
    this.revisions.set(runId, { revision, removed });
    if (this.revisions.size > MAX_REVISIONS) throw new Error('Run revision cache exceeds limit');
  }
}

type Subscriber = (state: RunFeedState) => void;

class RunEventConnection {
  readonly subscribers = new Set<Subscriber>();
  private state = EMPTY_RUN_FEED;
  private controller: AbortController | null = null;
  private timer: ReturnType<typeof setTimeout> | null = null;
  private stopped = false;
  private failures = 0;
  private hasSnapshot = false;

  constructor(private readonly path: string, private readonly detail: boolean) {
    document.addEventListener('visibilitychange', this.visibilityChanged);
  }

  add(subscriber: Subscriber): void {
    this.subscribers.add(subscriber);
    subscriber(this.state);
    if (!document.hidden && !this.controller && !this.timer) void this.open();
  }

  close(): void {
    this.stopped = true;
    this.controller?.abort();
    if (this.timer !== null) clearTimeout(this.timer);
    document.removeEventListener('visibilitychange', this.visibilityChanged);
    if (!this.state.invalidated) this.publish(EMPTY_RUN_FEED);
  }

  private readonly visibilityChanged = (): void => {
    if (document.hidden) {
      this.controller?.abort();
      if (this.timer !== null) clearTimeout(this.timer);
      this.timer = null;
      this.publish({ ...this.state, ready: false });
    } else if (!this.stopped && !this.controller && this.timer === null) {
      void this.open();
    }
  };

  private publish(state: RunFeedState): void {
    if (state === this.state) return;
    this.state = state;
    this.subscribers.forEach((subscriber) => subscriber(state));
  }

  private invalidate(): void {
    this.hasSnapshot = false;
    if (!this.state.invalidated) this.publish({ ...EMPTY_RUN_FEED, invalidated: true });
  }

  private async open(): Promise<void> {
    const controller = new AbortController();
    this.controller = controller;
    const reducer = new RunFeedReducer(this.detail);
    let disabled = false;
    let idleTimer: ReturnType<typeof setTimeout> | null = null;
    const touch = () => {
      if (idleTimer !== null) clearTimeout(idleTimer);
      idleTimer = setTimeout(() => controller.abort(), 45_000);
    };
    touch();
    const snapshotTimer = setTimeout(() => controller.abort(), 30_000);
    try {
      disabled = await streamSseEvents({ path: this.path, signal: controller.signal, allowDisabled: true, onActivity: touch,
        onEvent: (frame) => {
          if (controller.signal.aborted || this.stopped) return;
          const state = reducer.accept(frame);
          if (state.ready) {
            clearTimeout(snapshotTimer);
            this.failures = 0;
            this.hasSnapshot = true;
            this.publish(state);
          }
        },
      }) === 'disabled';
      if (disabled && this.hasSnapshot) this.invalidate();
    } catch (error) {
      if (!controller.signal.aborted && error instanceof RunResyncError && error.scopeChanged) {
        this.invalidate();
      }
      const unauthorized = (error as Error)?.message?.startsWith('401') || (error instanceof ApiRequestError && error.status === 401);
      if (!controller.signal.aborted && (unauthorized || (error instanceof ApiRequestError && error.status === 403))) {
        this.publish({ ...EMPTY_RUN_FEED, invalidated: true, accessDenied: true });
        if (unauthorized || this.detail) this.close();
      }
    } finally {
      if (idleTimer !== null) clearTimeout(idleTimer);
      clearTimeout(snapshotTimer);
      if (this.controller === controller) this.controller = null;
      if (!this.stopped) {
        this.publish({ ...this.state, ready: false });
        if (!document.hidden) {
          const delay = disabled ? 60_000 : Math.min(30_000, 1_000 * 2 ** Math.min(this.failures++, 5));
          this.timer = setTimeout(() => {
            this.timer = null;
            if (!this.stopped && !document.hidden) void this.open();
          }, delay * (0.8 + Math.random() * 0.4));
        }
      }
    }
  }
}

// Consumers with the same authorized scope share one network stream. No cached data survives the last subscriber.
const connections = new Map<string, RunEventConnection>();

export function subscribeRunFeed(session: string, path: string, detail: boolean, subscriber: Subscriber): () => void {
  const key = JSON.stringify([session, path]);
  let connection = connections.get(key);
  if (!connection) {
    if (connections.size >= 16) {
      subscriber(EMPTY_RUN_FEED);
      return () => undefined;
    }
    connection = new RunEventConnection(path, detail);
    connections.set(key, connection);
  }
  const current = connection;
  current.add(subscriber);
  return () => {
    if (!current.subscribers.delete(subscriber)) return;
    if (!current.subscribers.size) {
      current.close();
      connections.delete(key);
    }
  };
}
