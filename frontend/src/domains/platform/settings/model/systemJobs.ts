export interface SystemJobTiming {
  intervalMillis: number | null;
  initialDelayMillis: number | null;
  fixedRate: boolean;
  cron: string | null;
  zone: string | null;
}

export interface SystemJobSchedule {
  name: string;
  timing: SystemJobTiming | null;
}

export type SchedulerExecutionState = 'PENDING' | 'RUNNING' | 'SUCCEEDED' | 'DEFERRED' | 'FAILED';
export type SchedulerScheduleStatus = 'SCHEDULED' | 'RUNNING' | 'DEFERRED' | 'FAILED' | 'OFFLINE';
export type SchedulerDeliveryOutcome = 'PENDING' | 'ACCEPTED' | 'SUCCEEDED' | 'DEFERRED' | 'FAILED' | 'UNKNOWN';

export interface SchedulerTarget {
  kind: 'GLOBAL' | 'WORKER';
  workerId: string | null;
  incarnationId: string | null;
}

export interface SchedulerExecution {
  task: {
    jobName: string;
    instanceId: string;
    invocationId: string;
    scheduledFor: string;
  };
  target: SchedulerTarget;
  state: SchedulerExecutionState;
  attemptGeneration: number;
  startedAt: string | null;
  lastHeartbeatAt: string | null;
  leaseExpiresAt: string | null;
  finishedAt: string | null;
  result: {
    state: SchedulerExecutionState;
    code: string;
    summary: { processed: number; created: number; skipped: number; failed: number };
  } | null;
  advancedAt: string | null;
}

export interface SchedulerDeliveryAttempt {
  id: string;
  invocationId: string;
  action: 'EXECUTE' | 'STATUS' | 'WAKE';
  target: SchedulerTarget;
  runId: string | null;
  sentAt: string;
  responseAt: string | null;
  outcome: SchedulerDeliveryOutcome;
  httpStatus: number | null;
  errorCode: string | null;
}

export interface SchedulerSchedule {
  jobName: string;
  instanceId: string;
  targetKind: SchedulerTarget['kind'];
  workerId: string | null;
  incarnationId: string | null;
  timing: SystemJobTiming;
  status: SchedulerScheduleStatus;
  nextExecution: string | null;
  overdueMillis: number;
  picked: boolean;
  pickedBy: string | null;
  lastSuccess: string | null;
  lastFailure: string | null;
  consecutiveFailures: number;
  currentExecution: SchedulerExecution | null;
  lastExecution: SchedulerExecution | null;
  latestDelivery: SchedulerDeliveryAttempt | null;
}

export interface SchedulerSnapshot {
  running: boolean;
  databaseAvailable: boolean;
  observedAt: string;
  lastSuccessfulReadAt: string | null;
  entries: SchedulerSchedule[];
}

export interface SchedulerHistoryFilter {
  jobName?: string;
  workerId?: string;
  state?: SchedulerExecutionState;
  offset: number;
  limit: number;
}

export interface SchedulerHistoryPage<T> {
  enabled: boolean;
  offset: number;
  limit: number;
  hasMore: boolean;
  entries: T[];
}

export interface SystemJobSchedules {
  local: SystemJobSchedule[];
  scheduler?: SchedulerSnapshot | null;
  worker: {
    workerId: string;
    incarnationId: string;
    value: SystemJobSchedule[];
  } | null;
}

export const backgroundJobs = [
  { id: 'run-schedule-dispatch', location: 'leader' },
  { id: 'worker-run-queue', location: 'worker' },
  { id: 'worker-external-gate-poll', location: 'worker' },
  { id: 'pr-queue', location: 'worker' },
  { id: 'catalog-pr-queue', location: 'api' },
  { id: 'benchmark-dispatch', location: 'worker' },
  { id: 'benchmark-evidence', location: 'worker' },
  { id: 'benchmark-judge', location: 'workerAndLeader' },
  { id: 'worker-heartbeat', location: 'worker' },
  { id: 'acp-process-sweep', location: 'worker' },
  { id: 'acp-deferred-cleanup', location: 'worker' },
  { id: 'assistant-acp-session-sweep', location: 'worker' },
  { id: 'assistant-chat-expiry', location: 'apiAndWorker' },
] as const;

export const cleanupAndMetricJobs = [
  { id: 'workspace-cleanup-queue', location: 'worker' },
  { id: 'server-metric-sample', location: 'worker' },
  { id: 'worker-metric-prune', location: 'leader' },
  { id: 'idempotency-prune', location: 'leader' },
] as const;
