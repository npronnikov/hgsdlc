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

export type SystemJobGroup = 'runs' | 'benchmarks' | 'services' | 'workers' | 'data' | 'unknown';
export type JobScope = 'control-plane' | 'worker' | 'current-process';
export type JobMechanism = 'scheduler' | 'local';
export type JobParameterSource = 'ui' | 'deployment' | 'database' | 'fixed';
export type MaintenanceFocus = 'workspace' | 'metrics' | 'history' | 'assistant';

export interface JobParameter {
  label: string;
  source: JobParameterSource;
  property?: string;
  env?: string;
  defaultValue: string;
  unit?: 'ms' | 'duration' | 'seconds' | 'days' | 'hours' | 'gb' | 'cron';
  focus?: MaintenanceFocus;
  sharedWith?: string;
}

export interface SystemJobDefinition {
  id: string;
  group: SystemJobGroup;
  scope: JobScope;
  mechanism: JobMechanism;
  parameters: JobParameter[];
}

const deployment = (property: string, env: string, defaultValue: string, unit: JobParameter['unit'], sharedWith?: string): JobParameter =>
  ({ label: 'period', source: 'deployment', property, env, defaultValue, unit, sharedWith });

const fixed = (label: string, defaultValue: string, unit: JobParameter['unit']): JobParameter =>
  ({ label, source: 'fixed', defaultValue, unit });

const ui = (label: string, key: string, defaultValue: string, unit: JobParameter['unit'], focus: MaintenanceFocus): JobParameter =>
  ({ label, source: 'ui', property: 'runtime.' + key, defaultValue, unit, focus });

const database = (property: string, defaultValue: string): JobParameter =>
  ({ label: 'period', source: 'database', property, defaultValue, unit: 'duration' });

const scheduled = (id: string, group: SystemJobGroup, scope: JobScope, ...parameters: JobParameter[]): SystemJobDefinition =>
  ({ id, group, scope, mechanism: 'scheduler', parameters });

const local = (id: string, group: SystemJobGroup, ...parameters: JobParameter[]): SystemJobDefinition =>
  ({ id, group, scope: 'worker', mechanism: 'local', parameters });

const initial = (seconds: string) => fixed('firstDelay', seconds, 'seconds');

export const systemJobGroups: SystemJobGroup[] = ['runs', 'benchmarks', 'services', 'workers', 'data', 'unknown'];

export const schedulerParameters: JobParameter[] = [
  { label: 'schedulerEnabled', source: 'deployment', property: 'hgsdlc.scheduler.enabled',
    env: 'HGSDLC_SCHEDULER_ENABLED', defaultValue: 'true' },
  { label: 'schedulerZone', source: 'deployment', property: 'hgsdlc.scheduler.zone',
    env: 'HGSDLC_SCHEDULER_ZONE', defaultValue: 'jvmZone' },
];

export const systemJobCatalog: SystemJobDefinition[] = [
  scheduled('run-schedule-dispatch', 'runs', 'control-plane',
    deployment('runtime.scheduler.run-schedules.dispatch-interval-ms', 'RUN_SCHEDULE_DISPATCH_INTERVAL_MS', '30000', 'ms'), initial('10')),
  local('worker-run-queue', 'runs', database('runtime.worker.queue-poll-interval', '30s')),
  scheduled('pr-queue', 'runs', 'worker',
    deployment('runtime.pr-queue.interval-ms', 'RUNTIME_PR_QUEUE_INTERVAL_MS', '60000', 'ms', 'catalog-pr-queue'), initial('20')),
  scheduled('worker-external-gate-poll', 'runs', 'worker', fixed('period', '30', 'seconds'), initial('0')),
  scheduled('benchmark-dispatch', 'benchmarks', 'worker',
    deployment('benchmark.dispatch-interval-ms', 'BENCHMARK_DISPATCH_INTERVAL_MS', '60000', 'ms'), initial('15')),
  scheduled('benchmark-evidence', 'benchmarks', 'worker',
    deployment('benchmark.evidence-interval-ms', 'BENCHMARK_EVIDENCE_INTERVAL_MS', '60000', 'ms'), initial('18')),
  scheduled('benchmark-judge', 'benchmarks', 'worker',
    deployment('benchmark.judge-interval-ms', 'BENCHMARK_JUDGE_INTERVAL_MS', '60000', 'ms', 'benchmark-report'), initial('22')),
  scheduled('benchmark-report', 'benchmarks', 'control-plane',
    deployment('benchmark.judge-interval-ms', 'BENCHMARK_JUDGE_INTERVAL_MS', '60000', 'ms', 'benchmark-judge'), initial('22')),
  scheduled('catalog-pr-queue', 'services', 'control-plane',
    deployment('runtime.pr-queue.interval-ms', 'RUNTIME_PR_QUEUE_INTERVAL_MS', '60000', 'ms', 'pr-queue'), initial('20')),
  scheduled('notification-delivery', 'services', 'control-plane',
    deployment('hgsdlc.notifications.delivery-interval', 'HGSDLC_NOTIFICATIONS_DELIVERY_INTERVAL', '30s', 'duration'), initial('0')),
  scheduled('assistant-chat-expiry', 'services', 'control-plane', fixed('period', '0 11 * * * *', 'cron'),
    ui('chatRetention', 'assistant_chat_retention_days', '30', 'days', 'assistant')),
  local('worker-heartbeat', 'workers', database('runtime.worker.heartbeat-interval', '60s')),
  scheduled('scheduler-worker-sync', 'workers', 'control-plane',
    deployment('hgsdlc.scheduler.worker-sync-interval', 'HGSDLC_SCHEDULER_WORKER_SYNC_INTERVAL', '30s', 'duration'), initial('0')),
  local('acp-deferred-cleanup', 'workers', fixed('period', '60', 'seconds'), initial('60')),
  local('workspace-cleanup-queue', 'data', fixed('period', '120', 'seconds'), initial('0')),
  local('session-expiry-sweep', 'services',
    deployment('audit.user-activity.session-expiry-sweep-interval-ms',
      'AUDIT_USER_ACTIVITY_SESSION_EXPIRY_SWEEP_INTERVAL_MS', '60000', 'ms'), initial('60')),
  scheduled('run-retention-purge', 'data', 'control-plane',
    ui('period', 'workspace_cleanup_cron', '0 0 3 * * *', 'cron', 'workspace'),
    ui('terminalRetention', 'workspace_retention_days_terminal', '120', 'days', 'workspace')),
  local('server-metric-sample', 'data', ui('period', 'server_metric_interval_seconds', '30', 'seconds', 'metrics'), initial('0')),
  scheduled('system-data-prune', 'data', 'control-plane', fixed('period', '0 0 4 * * *', 'cron'),
    { label: 'sessionTtl', source: 'deployment', property: 'auth.session-ttl-seconds', defaultValue: '86400', unit: 'seconds' },
    ui('metricRetention', 'server_metric_retention_days', '7', 'days', 'metrics'),
    fixed('receiptRetention', '24', 'hours'),
    ui('historyRetention', 'scheduler_history_retention_days', '7', 'days', 'history')),
  // Журнал действий: задачи планировщика БД (глобальные) и локальный таймер записи истёкших сессий
  scheduled('user-activity-cleanup', 'data', 'control-plane',
    deployment('audit.user-activity.cleanup-cron', 'AUDIT_USER_ACTIVITY_CLEANUP_CRON', '0 17 3 * * *', 'cron')),
  scheduled('user-activity-integrity-check', 'data', 'control-plane',
    deployment('audit.user-activity.integrity-cron', 'AUDIT_USER_ACTIVITY_INTEGRITY_CRON', '0 47 3 * * *', 'cron')),
];

export const retiredSchedulerJobs = ['worker-metric-prune', 'idempotency-prune', 'scheduler-history-prune'];

export type SystemJobScope = { kind: 'all' | 'control-plane' } | { kind: 'worker'; workerId: string };
export type JobObservationState = 'loading' | 'unavailable' | 'disabled' | 'unregistered' | 'selectWorker' |
  'notObserved' | 'timingReceived' | 'timingUnavailable' | SchedulerScheduleStatus;

export interface LocalJobObservation {
  name: string;
  timing: SystemJobTiming | null;
  source: 'current-process' | 'worker';
  workerId?: string;
  incarnationId?: string;
}

export interface SystemJobRow extends SystemJobDefinition {
  key: string;
  schedulerEntries: SchedulerSchedule[];
  localEntries: LocalJobObservation[];
  states: JobObservationState[];
}

// Each observation is scoped to its mechanism and the actual target, including unknown job types.
export function observeSystemJobs(snapshot: SystemJobSchedules | undefined, scope: SystemJobScope, loading: boolean): SystemJobRow[] {
  const definitions = [...systemJobCatalog];
  const scheduler = snapshot?.scheduler;
  const localEntries: LocalJobObservation[] = scope.kind === 'worker'
    ? (snapshot?.worker?.value ?? []).map((entry) => ({
      ...entry, source: 'worker', workerId: snapshot?.worker?.workerId, incarnationId: snapshot?.worker?.incarnationId,
    }))
    : (snapshot?.local ?? []).map((entry) => ({ ...entry, source: 'current-process' }));
  for (const entry of scheduler?.entries ?? []) {
    if (!retiredSchedulerJobs.includes(entry.jobName)
      && !definitions.some((job) => job.id === entry.jobName && job.mechanism === 'scheduler')) {
      definitions.push(scheduled(entry.jobName, 'unknown', entry.targetKind === 'GLOBAL' ? 'control-plane' : 'worker'));
    }
  }
  for (const entry of localEntries) {
    if (!definitions.some((job) => job.id === entry.name && job.mechanism === 'local')) {
      definitions.push({ id: entry.name, group: 'unknown', mechanism: 'local', scope: entry.source, parameters: [] });
    }
  }
  return definitions
    .filter((job) => scope.kind === 'all' || (scope.kind === 'control-plane' ? job.scope !== 'worker' : job.scope === 'worker'))
    .map((job) => {
      const schedulerEntries = job.mechanism === 'scheduler'
        ? (scheduler?.entries ?? []).filter((entry) => entry.jobName === job.id
          && (scope.kind === 'all' || (scope.kind === 'worker' ? entry.workerId === scope.workerId : entry.targetKind === 'GLOBAL')))
        : [];
      const local = job.mechanism === 'local' ? localEntries.filter((entry) => entry.name === job.id) : [];
      let states: JobObservationState[];
      if (loading) states = ['loading'];
      else if (!snapshot) states = ['unavailable'];
      else if (job.mechanism === 'scheduler') {
        if (!scheduler) states = ['disabled'];
        else if (!scheduler.databaseAvailable) states = ['unavailable'];
        else if (!scheduler.running) states = ['unavailable'];
        else states = schedulerEntries.length ? [...new Set(schedulerEntries.map((entry) => entry.status))] : ['unregistered'];
      } else if (local.length) {
        states = [...new Set(local.map((entry) => entry.timing ? 'timingReceived' as const : 'timingUnavailable' as const))];
      } else {
        states = [scope.kind === 'all' ? 'selectWorker' : snapshot.worker ? 'unregistered' : 'notObserved'];
      }
      return { ...job, key: job.mechanism + ':' + job.id, schedulerEntries, localEntries: local, states };
    });
}

export function isJobIssue(row: SystemJobRow): boolean {
  return row.states.some((state) => ['FAILED', 'DEFERRED', 'OFFLINE', 'unavailable', 'unregistered', 'timingUnavailable', 'notObserved'].includes(state))
    || row.schedulerEntries.some((entry) => entry.overdueMillis > 0 || entry.consecutiveFailures > 0);
}
