import { useState } from 'react';
import { useRunPolling } from '@shared/index';
import { getSchedulerDeliveries, getSchedulerHistory } from '../api';
import type { SchedulerDeliveryAttempt, SchedulerExecution, SchedulerHistoryFilter, SchedulerHistoryPage } from '../model/systemJobs';

export function useSchedulerHistory(filter: SchedulerHistoryFilter, enabled = true) {
  const key = JSON.stringify(filter);
  const [snapshot, setSnapshot] = useState<{ key: string; page?: SchedulerHistoryPage<SchedulerExecution> }>();
  useRunPolling(async (signal) => {
    try {
      const page = await getSchedulerHistory(filter, signal);
      if (!signal.aborted) setSnapshot({ key, page });
    } catch {
      if (!signal.aborted) setSnapshot({ key });
    }
  }, [key], { enabled, intervalMs: 30_000 });
  const current = snapshot?.key === key ? snapshot : undefined;
  return { page: current?.page, loading: enabled && current == null, failed: current != null && !current.page };
}

export function useSchedulerDeliveries(invocationId: string | undefined, offset: number, limit: number) {
  const key = `${invocationId ?? ''}/${offset}/${limit}`;
  const [snapshot, setSnapshot] = useState<{ key: string; page?: SchedulerHistoryPage<SchedulerDeliveryAttempt> }>();
  useRunPolling(async (signal) => {
    if (!invocationId) return;
    try {
      const page = await getSchedulerDeliveries(invocationId, offset, limit, signal);
      if (!signal.aborted) setSnapshot({ key, page });
    } catch {
      if (!signal.aborted) setSnapshot({ key });
    }
  }, [key], { enabled: invocationId != null, intervalMs: 30_000 });
  const current = snapshot?.key === key ? snapshot : undefined;
  return { page: current?.page, loading: invocationId != null && current == null, failed: current != null && !current.page };
}
