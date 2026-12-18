import { useState } from 'react';
import { useRunPolling } from '@shared/index';
import { getSystemJobSchedules } from '../api';
import type { SystemJobSchedules } from '../model/systemJobs';
import type { WorkerSelection } from './useWorkerSelection';

export function useSystemJobSchedules(selection: WorkerSelection) {
  const worker = selection.selectedWorker;
  const workerId = selection.workerSelectionRequired && worker?.online ? worker.worker_id : undefined;
  const incarnation = workerId ? worker?.incarnation_id : undefined;
  const key = workerId && incarnation ? `${workerId}/${incarnation}` : '';
  const [snapshot, setSnapshot] = useState<{ key: string; schedules?: SystemJobSchedules }>();

  useRunPolling(async (signal) => {
    try {
      const schedules = await getSystemJobSchedules(workerId, signal);
      if (!signal.aborted) {
        const observedWorker = schedules.worker;
        const current = observedWorker?.workerId === workerId && observedWorker?.incarnationId === incarnation;
        setSnapshot({ key, schedules: { local: schedules.local, scheduler: schedules.scheduler, worker: current ? observedWorker : null } });
      }
    } catch {
      if (!signal.aborted) setSnapshot({ key });
    }
  }, [key], { intervalMs: 15_000 });

  const current = snapshot?.key === key ? snapshot : undefined;
  return { schedules: current?.schedules, loading: current == null, failed: current != null && !current.schedules };
}
