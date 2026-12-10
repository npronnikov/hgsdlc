import { useState } from 'react';
import { useRunPolling } from '@shared/index';
import { getServerStateWorkers } from '../api';
import type { ServerStateWorker, ServerStateWorkers } from '../model';

export interface WorkerSelection {
  workers: ServerStateWorker[];
  workerSelectionRequired: boolean;
  workerDiscoveryFailed: boolean;
  workerDirectoryLoaded: boolean;
  selectedWorker: ServerStateWorker | undefined;
  selectWorker: (workerId: string) => void;
}

export function useWorkerSelection(enabled: boolean): WorkerSelection {
  const [directory, setDirectory] = useState<ServerStateWorkers>();
  const [workerDiscoveryFailed, setWorkerDiscoveryFailed] = useState(false);
  const [workerChoice, selectWorker] = useState<string>();
  const workerSelectionRequired = directory?.selection_required ?? false;
  const workers = directory?.workers ?? [];
  const selectedWorker = workers.find((worker) => worker.worker_id === workerChoice) ?? workers[0];

  useRunPolling(
    async (signal) => {
      try {
        const data = await getServerStateWorkers(signal);
        if (!signal.aborted) {
          setDirectory(data);
          setWorkerDiscoveryFailed(false);
        }
      } catch {
        if (!signal.aborted) setWorkerDiscoveryFailed(true);
      }
    },
    [],
    { enabled: enabled && (directory == null || workerSelectionRequired), intervalMs: 15_000 },
  );

  return { workers, workerSelectionRequired, workerDiscoveryFailed, workerDirectoryLoaded: directory != null,
    selectedWorker, selectWorker };
}
