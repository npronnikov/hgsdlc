import { useReducer, useState } from 'react';
import { useRunPolling } from '@shared/index';
import { getServerStateWorkers } from '../api';
import type { ServerStateWorker, ServerStateWorkers } from '../model';

export interface WorkerSelection {
  workers: ServerStateWorker[];
  executionSettingsRevision?: number;
  workerSelectionRequired: boolean;
  schedulerEmbedded?: boolean;
  workerDiscoveryFailed: boolean;
  workerDirectoryLoaded: boolean;
  selectedWorker: ServerStateWorker | undefined;
  selectWorker: (workerId: string) => void;
}

export function useWorkerSelection(enabled: boolean): WorkerSelection & { refreshDirectory: () => void } {
  const [directory, setDirectory] = useState<ServerStateWorkers>();
  const [workerDiscoveryFailed, setWorkerDiscoveryFailed] = useState(false);
  const [workerChoice, selectWorker] = useState<string>();
  const [directoryRevision, refreshDirectory] = useReducer((revision: number) => revision + 1, 0);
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
    [directoryRevision],
    { enabled: enabled && (directory == null || workerSelectionRequired), intervalMs: 15_000 },
  );

  return { workers, executionSettingsRevision: directory?.execution_settings_revision,
    schedulerEmbedded: directory?.scheduler_embedded,
    workerSelectionRequired, workerDiscoveryFailed, workerDirectoryLoaded: directory != null,
    selectedWorker, selectWorker, refreshDirectory };
}
