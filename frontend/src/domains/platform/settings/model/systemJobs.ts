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

export interface SystemJobSchedules {
  local: SystemJobSchedule[];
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
  { id: 'user-activity-cleanup', location: 'worker' },
  { id: 'session-expiry-sweep', location: 'apiAndWorker' },
  { id: 'user-activity-integrity-check', location: 'worker' },
] as const;
