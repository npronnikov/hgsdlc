import { describe, expect, it } from 'vitest';
import { observeSystemJobs, retiredSchedulerJobs, systemJobCatalog, type SchedulerSchedule, type SystemJobSchedules } from './systemJobs';

describe('system job catalog', () => {
  it('covers the 15 scheduler jobs and six local jobs once with their actual sources', () => {
    expect(systemJobCatalog.filter((job) => job.mechanism === 'scheduler').map((job) => job.id).sort()).toEqual([
      'assistant-chat-expiry', 'benchmark-dispatch', 'benchmark-evidence', 'benchmark-judge', 'benchmark-report',
      'catalog-pr-queue', 'notification-delivery', 'pr-queue', 'run-retention-purge', 'run-schedule-dispatch',
      'scheduler-worker-sync', 'system-data-prune', 'user-activity-cleanup', 'user-activity-integrity-check',
      'worker-external-gate-poll',
    ]);
    expect(systemJobCatalog.filter((job) => job.mechanism === 'local').map((job) => job.id).sort()).toEqual([
      'acp-deferred-cleanup', 'server-metric-sample', 'session-expiry-sweep', 'worker-heartbeat', 'worker-run-queue',
      'workspace-cleanup-queue',
    ]);
    expect(new Set(systemJobCatalog.map((job) => job.id)).size).toBe(21);
    const lookup = (id: string) => systemJobCatalog.find((job) => job.id === id);
    expect(lookup('benchmark-report')).toMatchObject({ scope: 'control-plane', group: 'benchmarks' });
    expect(lookup('benchmark-judge')?.parameters[0]).toMatchObject({
      source: 'deployment', env: 'BENCHMARK_JUDGE_INTERVAL_MS', sharedWith: 'benchmark-report',
    });
    expect(lookup('worker-heartbeat')?.parameters[0]).toMatchObject({ source: 'database', property: 'runtime.worker.heartbeat-interval' });
    expect(lookup('run-retention-purge')).toMatchObject({ scope: 'control-plane', mechanism: 'scheduler' });
    expect(lookup('workspace-cleanup-queue')?.parameters.every((parameter) => parameter.source === 'fixed')).toBe(true);
    expect(lookup('system-data-prune')).toMatchObject({
      scope: 'control-plane', group: 'data', mechanism: 'scheduler',
      parameters: [
        { label: 'period', defaultValue: '0 0 4 * * *', unit: 'cron', source: 'fixed' },
        { label: 'sessionTtl', property: 'auth.session-ttl-seconds', defaultValue: '86400', source: 'deployment' },
        { property: 'runtime.server_metric_retention_days', source: 'ui', focus: 'metrics', defaultValue: '7' },
        { label: 'receiptRetention', source: 'fixed', defaultValue: '24', unit: 'hours' },
        { property: 'runtime.scheduler_history_retention_days', source: 'ui', focus: 'history', defaultValue: '7' },
      ],
    });
  });

  it('excludes retired schedules from the active catalog even in a stale observation', () => {
    const entry: SchedulerSchedule = {
      jobName: 'system-data-prune', instanceId: 'global', targetKind: 'GLOBAL', workerId: null, incarnationId: null,
      timing: { cron: '0 0 4 * * *', zone: 'UTC', intervalMillis: null, initialDelayMillis: null, fixedRate: false },
      status: 'SCHEDULED', nextExecution: null, overdueMillis: 0, picked: false, pickedBy: null, lastSuccess: null,
      lastFailure: null, consecutiveFailures: 0, currentExecution: null, lastExecution: null, latestDelivery: null,
    };
    const snapshot: SystemJobSchedules = {
      local: [], worker: null,
      scheduler: { running: true, databaseAvailable: true, observedAt: '', lastSuccessfulReadAt: null,
        entries: [entry, ...retiredSchedulerJobs.map((jobName) => ({ ...entry, jobName }))] },
    };
    const jobs = observeSystemJobs(snapshot, { kind: 'control-plane' }, false);
    expect(jobs.find((job) => job.id === 'system-data-prune')?.states).toEqual(['SCHEDULED']);
    expect(jobs.some((job) => retiredSchedulerJobs.includes(job.id))).toBe(false);
  });

  it('does not imply successful execution for local timers and deduplicates standalone observations', () => {
    const timing = { intervalMillis: 10000, initialDelayMillis: 0, fixedRate: true, cron: null, zone: null };
    const schedules: SystemJobSchedules = {
      local: [{ name: 'server-metric-sample', timing }, { name: 'unknown-local', timing: null }],
      worker: { workerId: 'worker_solo', incarnationId: 'i1', value: [{ name: 'server-metric-sample', timing }] },
    };
    const all = observeSystemJobs(schedules, { kind: 'all' }, false);
    expect(all.find((row) => row.id === 'server-metric-sample')).toMatchObject({ states: ['timingReceived'] });
    expect(all.find((row) => row.id === 'unknown-local')).toMatchObject({ scope: 'current-process', states: ['timingUnavailable'] });
    expect(all.find((row) => row.id === 'worker-heartbeat')?.states).toEqual(['selectWorker']);
    const worker = observeSystemJobs(schedules, { kind: 'worker', workerId: 'worker_solo' }, false);
    expect(worker.find((row) => row.id === 'server-metric-sample')?.localEntries).toHaveLength(1);
    expect(worker.some((row) => row.id === 'benchmark-report')).toBe(false);
  });

  it('distinguishes disabled, unavailable and missing registrations', () => {
    const disabled: SystemJobSchedules = { local: [], worker: null };
    const row = (snapshot: SystemJobSchedules | undefined) => observeSystemJobs(snapshot, { kind: 'all' }, false)
      .find((job) => job.id === 'system-data-prune');
    expect(row(undefined)?.states).toEqual(['unavailable']);
    expect(row(disabled)?.states).toEqual(['disabled']);
    const scheduler = { running: true, databaseAvailable: false, observedAt: '', lastSuccessfulReadAt: null, entries: [] };
    expect(row({ ...disabled, scheduler })?.states).toEqual(['unavailable']);
    expect(row({ ...disabled, scheduler: { ...scheduler, databaseAvailable: true } })?.states).toEqual(['unregistered']);
  });
});
