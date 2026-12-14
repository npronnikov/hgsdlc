import { useEffect, useState } from 'react';
import { getWorkspaceCleanupLog } from '../api';
import type { WorkspaceCleanupLogEntry } from '../model';

interface CleanupLog {
  workerId: string | undefined;
  entries: WorkspaceCleanupLogEntry[];
  failed: boolean;
}

export function useWorkspaceCleanupLog(enabled: boolean, workerId?: string) {
  const [snapshot, setSnapshot] = useState<CleanupLog>();

  useEffect(() => {
    if (!enabled) return;
    const request = new AbortController();
    void getWorkspaceCleanupLog(workerId, request.signal).then(
      (entries) => {
        if (!request.signal.aborted) setSnapshot({ workerId, entries, failed: false });
      },
      () => {
        if (!request.signal.aborted) setSnapshot({ workerId, entries: [], failed: true });
      },
    );
    return () => request.abort();
  }, [enabled, workerId]);

  const current = enabled && snapshot?.workerId === workerId ? snapshot : undefined;
  return { entries: current?.entries ?? [], failed: current?.failed ?? false, loading: enabled && !current };
}
