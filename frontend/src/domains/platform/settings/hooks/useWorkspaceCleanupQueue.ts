import { useState } from 'react';
import { useRunPolling } from '@shared/index';
import { getWorkspaceCleanupQueue } from '../api';
import type { WorkspaceCleanupQueueStatus } from '../model';

export function useWorkspaceCleanupQueue(enabled: boolean, revision: number) {
  const [entries, setEntries] = useState<WorkspaceCleanupQueueStatus[]>([]);
  const [failed, setFailed] = useState(false);

  useRunPolling(async (signal) => {
    try {
      const next = await getWorkspaceCleanupQueue(signal);
      if (!signal.aborted) {
        setEntries(next);
        setFailed(false);
      }
    } catch {
      if (!signal.aborted) setFailed(true);
    }
  }, [revision], { enabled, intervalMs: 30000 });

  return { entries, failed };
}
