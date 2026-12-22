import type { RunProjection, RunAttemptProjection } from './runEventFeed';

type RecordData = Record<string, unknown>;

function fields(value: unknown): RecordData {
  return value && typeof value === 'object' && !Array.isArray(value) ? value as RecordData : {};
}

function lower(value: string | null | undefined): string | null {
  return typeof value === 'string' ? value.toLowerCase() : null;
}

/** Merge the compact wire view into the established snake_case REST model without dropping richer fields. */
export function mergeRunProjection<T extends object>(previous: T | null | undefined, projection: RunProjection): T {
  const prior = fields(previous);
  const old = prior.run_id === projection.runId || prior.id === projection.runId ? prior : {};
  if (typeof old.resource_version === 'number' && old.resource_version > projection.resourceVersion) return previous as T;
  const gate = projection.currentGate;
  const oldGate = fields(old.current_gate);
  const repositories = Array.isArray(old.repositories) ? old.repositories.map(fields) : [];
  const byAlias = new Map(repositories.map((repo) => [repo.alias, repo]));
  const nextRepositories = projection.repositories.map((repo) => {
    const previousRepo = byAlias.get(repo.alias);
    if (typeof previousRepo?.resource_version === 'number' && previousRepo.resource_version > repo.resourceVersion) {
      return previousRepo;
    }
    return {
      ...previousRepo,
      alias: repo.alias,
      publish_status: lower(repo.publishStatus),
      push_status: lower(repo.pushStatus),
      pr_status: lower(repo.prStatus),
      publish_commit_sha: repo.publishCommitSha,
      pr_number: repo.prNumber,
      pr_url: previousRepo?.pr_number === repo.prNumber ? previousRepo?.pr_url : undefined,
      resource_version: repo.resourceVersion,
    };
  });
  if (!projection.repositoriesComplete) {
    const present = new Set(projection.repositories.map((repo) => repo.alias));
    nextRepositories.push(...repositories.filter((repo) => !present.has(String(repo.alias))));
  }
  const previewOnly = old.feature_request_preview === true || old.feature_request == null;
  return {
    ...old,
    run_id: projection.runId,
    project_id: projection.projectId,
    project_name: projection.projectName,
    status: lower(projection.status),
    current_node_id: projection.currentNodeId,
    queued_reason: projection.queuedReason,
    queued_gate_id: projection.queuedGateId,
    created_at: projection.createdAt,
    started_at: projection.startedAt,
    finished_at: projection.finishedAt,
    cleared_at: projection.clearedAt,
    failure_snapshot_available: !projection.clearedAt && lower(projection.status) === 'failed'
      && old.status === 'failed' ? old.failure_snapshot_available : undefined,
    created_by: projection.createdBy,
    flow_canonical_name: projection.flowCanonicalName,
    launch_source: lower(projection.launchSource),
    debug_mode: projection.debugMode,
    target_branch: projection.targetBranch,
    work_branch: projection.workBranch,
    publish_mode: lower(projection.publishMode),
    publish_status: lower(projection.publishStatus),
    publish_error_step: projection.publishErrorStep,
    error_code: projection.errorCode,
    worker_id: projection.workerId,
    feature_request: previewOnly ? projection.featureRequestPreview : old.feature_request,
    feature_request_preview: previewOnly,
    resource_version: projection.resourceVersion,
    current_gate: gate ? (oldGate.gate_id === gate.gateId && typeof oldGate.resource_version === 'number'
      && oldGate.resource_version > gate.resourceVersion ? oldGate : {
      ...(oldGate.gate_id === gate.gateId ? oldGate : {}),
      gate_id: gate.gateId,
      run_id: projection.runId,
      node_execution_id: gate.nodeExecutionId,
      node_id: gate.nodeId,
      gate_kind: lower(gate.gateKind),
      status: lower(gate.status),
      assignee_role: gate.assigneeRole,
      opened_at: gate.openedAt,
      closed_at: gate.closedAt,
      resource_version: gate.resourceVersion,
      // Compact updates retain the payload for display but the inline form must wait for its current version.
      event_payload_pending: oldGate.gate_id !== gate.gateId || oldGate.resource_version !== gate.resourceVersion
        || oldGate.event_payload_pending === true,
    }) : null,
    repositories: nextRepositories,
  } as T;
}

function mergeAttempt(old: RecordData | undefined, runId: string, attempt: RunAttemptProjection): RecordData {
  if (old && typeof old.resource_version === 'number' && old.resource_version > attempt.resourceVersion) return old;
  return {
    ...old,
    run_id: runId,
    node_execution_id: attempt.nodeExecutionId,
    node_id: attempt.nodeId,
    node_kind: lower(attempt.nodeKind),
    attempt_no: attempt.attemptNo,
    status: lower(attempt.status),
    current_line: attempt.currentLine,
    started_at: attempt.startedAt,
    finished_at: attempt.finishedAt,
    error_code: attempt.errorCode,
    requested_model: attempt.requestedModel,
    effective_model: attempt.effectiveModel,
    resource_version: attempt.resourceVersion,
  };
}

export function mergeAttemptProjections<T extends object>(previous: readonly T[], projection: RunProjection): T[] {
  if (projection.attempts == null) return previous as T[];
  const previousById = new Map(previous.map((attempt) => [fields(attempt).node_execution_id, fields(attempt)]));
  const next = projection.attempts.map((attempt) => mergeAttempt(previousById.get(attempt.nodeExecutionId), projection.runId, attempt));
  if (projection.attemptsComplete !== true) {
    const present = new Set(projection.attempts.map((attempt) => attempt.nodeExecutionId));
    next.push(...previous.filter((attempt) => !present.has(String(fields(attempt).node_execution_id))).map(fields));
    next.sort((a, b) => String(a.started_at ?? '').localeCompare(String(b.started_at ?? '')));
  }
  return next as T[];
}

export function mergeRunPage<T extends object>(previous: readonly T[], projections: readonly RunProjection[]): T[] {
  const byId = new Map(previous.map((run) => [fields(run).run_id, run]));
  return projections.map((projection) => mergeRunProjection(byId.get(projection.runId), projection));
}

const TERMINAL = new Set(['COMPLETED', 'FAILED', 'PUBLISH_FAILED', 'CANCELLED', 'CRASHED', 'SUCCEEDED']);

function repositoriesChanged(previous: RunProjection, next: RunProjection): boolean {
  if (previous.repositoriesComplete !== next.repositoriesComplete
      || previous.repositories.length !== next.repositories.length) return true;
  return next.repositories.some((repo, index) => {
    const old = previous.repositories[index];
    return !old || old.alias !== repo.alias || old.resourceVersion !== repo.resourceVersion || old.publishStatus !== repo.publishStatus
      || old.pushStatus !== repo.pushStatus || old.prStatus !== repo.prStatus
      || old.publishCommitSha !== repo.publishCommitSha || old.prNumber !== repo.prNumber;
  });
}

/** Rich metadata changes are fetched only by the active detail surface, not by list subscribers. */
export function runDetailChanged(previous: RunProjection | undefined, next: RunProjection): boolean {
  if (!previous || previous.runId !== next.runId || next.revision <= previous.revision) return false;
  if (next.currentGate && (previous.currentGate?.gateId !== next.currentGate.gateId
      || previous.currentGate.resourceVersion !== next.currentGate.resourceVersion)) return true;
  if (previous.errorCode !== next.errorCode || previous.clearedAt !== next.clearedAt
      || previous.status !== next.status && TERMINAL.has(next.status.toUpperCase())) return true;
  if (next.debugMode && previous.resourceVersion !== next.resourceVersion) return true;
  if (previous.sectionRevisions != null && next.sectionRevisions != null && repositoriesChanged(previous, next)) return true;
  if (next.changes?.includes('REPOSITORY_CHANGED')
      && (previous.sectionRevisions == null || next.sectionRevisions == null
        || previous.sectionRevisions.pullRequests === next.sectionRevisions.pullRequests
        || repositoriesChanged(previous, next))) return true;
  if (next.changes?.includes('RUN_CHANGED') && previous.resourceVersion === next.resourceVersion) return true;
  // Reconnect snapshot has no change kinds. Refresh rich details once after a missed revision.
  return next.changes == null;
}

export function attemptDetailsChanged(previous: RunProjection | undefined, next: RunProjection): boolean {
  if (!previous || previous.runId !== next.runId || next.revision <= previous.revision || next.attempts == null) return false;
  const byId = new Map(previous.attempts?.map((attempt) => [attempt.nodeExecutionId, attempt]));
  return next.attempts.some((attempt) => {
    const old = byId.get(attempt.nodeExecutionId);
    // Detailed output and checkpoints become available at the start/finish of an attempt.
    return !old || (old.resourceVersion !== attempt.resourceVersion && (
      old.status !== attempt.status || TERMINAL.has(attempt.status.toUpperCase())
    ));
  }) || (next.changes == null && previous.attemptsComplete !== next.attemptsComplete);
}
