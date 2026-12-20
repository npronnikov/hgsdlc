import { useMemo, useState } from 'react';
import { useRunPolling } from '@shared/index';
import { getSystemJobSchedules } from '../api';
import type { ServerStateWorker } from '../model';
import type { SchedulerSchedule, SystemJobSchedules } from '../model/systemJobs';

export function useSystemJobSchedules(worker?: ServerStateWorker, enabled = true) {
  const workerId = worker?.online ? worker.worker_id : undefined;
  const incarnation = worker?.incarnation_id;
  const key = JSON.stringify([worker?.worker_id, worker?.online, incarnation]);
  const request = useMemo(() => ({ key }), [key]);
  const [snapshot, setSnapshot] = useState<{
    request: typeof request;
    schedules?: SystemJobSchedules;
    lastSchedulerEntries: SchedulerSchedule[];
  }>();

  useRunPolling(async (signal) => {
    try {
      const schedules = await getSystemJobSchedules(workerId, signal);
      if (!signal.aborted) {
        const observedWorker = schedules.worker;
        const current = Boolean(workerId && incarnation && observedWorker?.workerId === workerId && observedWorker?.incarnationId === incarnation);
        setSnapshot({
          request,
          schedules: { local: schedules.local, scheduler: schedules.scheduler, worker: current ? observedWorker : null },
          lastSchedulerEntries: schedules.scheduler?.entries ?? [],
        });
      }
    } catch {
      if (!signal.aborted) setSnapshot((previous) => ({ request, lastSchedulerEntries: previous?.lastSchedulerEntries ?? [] }));
    }
  }, [request], { enabled, intervalMs: 15_000 });

  const current = snapshot?.request === request ? snapshot : undefined;
  return {
    schedules: current?.schedules,
    lastSchedulerEntries: snapshot?.lastSchedulerEntries ?? [],
    loading: enabled && current == null,
    failed: current != null && !current.schedules,
  };
}
