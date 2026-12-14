import { useState } from 'react';
import { useRunPolling } from '@shared/index';
import { getAcpStatus, getWorkspaceCleanupStatus } from '../api';
import type { WorkerSelection } from './useWorkerSelection';

interface Measurement {
  worker_id?: string;
  incarnation_id?: string;
}

function useWorkerProbe<T extends Measurement>(
  selection: WorkerSelection | undefined,
  enabled: boolean,
  probe: (workerId?: string, signal?: AbortSignal) => Promise<T | null>,
): T | null {
  const worker = selection?.selectedWorker;
  const required = selection?.workerSelectionRequired;
  const key = worker?.incarnation_id ?? '';
  const [snapshot, setSnapshot] = useState<{ key: string; value: T | null }>();
  const canLoad = enabled && selection?.workerDirectoryLoaded === true && (!required || worker?.online === true);
  useRunPolling(async (signal) => {
    let value: T | null = null;
    try {
      value = await probe(worker?.worker_id, signal);
    } catch {
      // The panel shows live data as unavailable until the worker responds.
    }
    if (!signal.aborted) {
      const current = !worker || (value?.worker_id === worker.worker_id && value.incarnation_id === key);
      setSnapshot({ key, value: current ? value : null });
    }
  }, [key, worker?.worker_id], { enabled: canLoad, intervalMs: 15_000 });
  return canLoad && snapshot?.key === key ? snapshot.value : null;
}

export function useWorkerAcpStatus(selection: WorkerSelection, enabled: boolean) {
  return useWorkerProbe(selection, enabled, getAcpStatus);
}

export function useWorkerDiskSpace(selection: WorkerSelection | undefined, enabled: boolean) {
  return useWorkerProbe(selection, enabled, getWorkspaceCleanupStatus)?.disk;
}
