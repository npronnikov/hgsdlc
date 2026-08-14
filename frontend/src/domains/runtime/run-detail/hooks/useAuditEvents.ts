/**
 * useAuditEvents — обёртка-хук над api/fetchAuditEvents для AuditTab. Машиная
 * граница: AuditTab (ui) вызывает ТОЛЬКО хук, никаких apiRequest напрямую.
 *
 * Перенос useEffect/useCallback из v1 AuditTab в dedicated hook.
 */

import { useCallback, useEffect, useMemo, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { message } from '@shared/index';
import { fetchAuditEvents } from '../api';
import type { AuditEvent, NodeExecutionLike } from '../model';

export interface UseAuditEventsArgs {
  runId?: string | null;
  nodeExecutions?: NodeExecutionLike[];
  preFilterNodeExecutionId?: string | null;
  hideNodeExecutionFilter?: boolean;
  autoRefresh?: boolean;
  refreshIntervalMs?: number;
}

export interface UseAuditEventsResult {
  events: AuditEvent[];
  loading: boolean;
  hasMore: boolean;
  nextCursor: string | null;
  filterNodeExecutionId: string | undefined;
  setFilterNodeExecutionId: (value: string | undefined) => void;
  filterEventType: string | undefined;
  setFilterEventType: (value: string | undefined) => void;
  filterActorType: string | undefined;
  setFilterActorType: (value: string | undefined) => void;
  expandedEventKeys: string[];
  setExpandedEventKeys: (value: string[]) => void;
  nodeExecutionOptions: Array<{ value: string; label: string }>;
  fetchMore: (cursor: string | null) => Promise<void>;
}

export function useAuditEvents({
  runId,
  nodeExecutions = [],
  preFilterNodeExecutionId,
  hideNodeExecutionFilter = false,
  autoRefresh = false,
  refreshIntervalMs = 2000,
}: UseAuditEventsArgs): UseAuditEventsResult {
  const [events, setEvents] = useState<AuditEvent[]>([]);
  const [filterNodeExecutionId, setFilterNodeExecutionId] = useState<string | undefined>(undefined);
  const [filterEventType, setFilterEventType] = useState<string | undefined>(undefined);
  const [filterActorType, setFilterActorType] = useState<string | undefined>(undefined);
  const [expandedEventKeys, setExpandedEventKeys] = useState<string[]>([]);
  const [nextCursor, setNextCursor] = useState<string | null>(null);
  const [hasMore, setHasMore] = useState(false);
  const [loading, setLoading] = useState(false);

  const { t } = useTranslation();

  const nodeExecutionOptions = useMemo(() => {
    const seen = new Map<string, { value: string; label: string }>();
    for (const execution of nodeExecutions) {
      if (execution.node_execution_id && !seen.has(execution.node_execution_id)) {
        seen.set(execution.node_execution_id, {
          value: execution.node_execution_id,
          label: `${execution.node_id} #${execution.attempt_no}`,
        });
      }
    }
    return Array.from(seen.values());
  }, [nodeExecutions]);

  useEffect(() => {
    if (hideNodeExecutionFilter) {
      setFilterNodeExecutionId(undefined);
      return;
    }
    setFilterNodeExecutionId(preFilterNodeExecutionId || undefined);
  }, [preFilterNodeExecutionId, runId, hideNodeExecutionFilter]);

  const effectiveNodeExecutionId = hideNodeExecutionFilter
    ? (preFilterNodeExecutionId || undefined)
    : filterNodeExecutionId;

  const fetchMore = useCallback(
    async (cursor: string | null) => {
      if (!runId) {
        setEvents([]);
        setNextCursor(null);
        setHasMore(false);
        return;
      }
      setLoading(true);
      try {
        const data = await fetchAuditEvents(runId, {
          nodeExecutionId: effectiveNodeExecutionId || undefined,
          eventType: filterEventType,
          actorType: filterActorType,
          cursor,
          limit: 50,
        });
        if (cursor) {
          setEvents((prev) => [...prev, ...(data.events || [])]);
        } else {
          setEvents(data.events || []);
        }
        setNextCursor(data.next_cursor || null);
        setHasMore(Boolean(data.has_more));
      } catch (err) {
        message.errorFrom(err, t('runInfo.failedToLoadAudit'));
      } finally {
        setLoading(false);
      }
    },
    [effectiveNodeExecutionId, filterActorType, filterEventType, runId, t],
  );

  useEffect(() => {
    fetchMore(null);
  }, [fetchMore]);

  useEffect(() => {
    if (!autoRefresh || !runId) {
      return undefined;
    }
    const timerId = window.setInterval(() => {
      fetchMore(null);
    }, Math.max(1000, refreshIntervalMs));
    return () => window.clearInterval(timerId);
  }, [autoRefresh, fetchMore, refreshIntervalMs, runId]);

  useEffect(() => {
    setExpandedEventKeys([]);
  }, [runId, effectiveNodeExecutionId, filterEventType, filterActorType]);

  return {
    events,
    loading,
    hasMore,
    nextCursor,
    filterNodeExecutionId,
    setFilterNodeExecutionId,
    filterEventType,
    setFilterEventType,
    filterActorType,
    setFilterActorType,
    expandedEventKeys,
    setExpandedEventKeys,
    nodeExecutionOptions,
    fetchMore,
  };
}
