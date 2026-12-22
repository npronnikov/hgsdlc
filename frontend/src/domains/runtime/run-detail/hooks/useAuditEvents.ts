/**
 * useAuditEvents — обёртка-хук над api/fetchAuditEvents для AuditTab. Машиная
 * граница: AuditTab (ui) вызывает ТОЛЬКО хук, никаких apiRequest напрямую.
 *
 * Перенос useEffect/useCallback из v1 AuditTab в dedicated hook.
 */

import { useCallback, useContext, useEffect, useLayoutEffect, useMemo, useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { message } from '@shared/index';
import { RunEventSessionContext } from '@shared/auth/RunEventSessionContext';
import { useRunSectionRefresh } from '@shared/lib/useRunSectionRefresh';
import { fetchAuditEvents } from '../api';
import type { AuditEvent, NodeExecutionLike } from '../model';

export interface UseAuditEventsArgs {
  runId?: string | null;
  nodeExecutions?: NodeExecutionLike[];
  preFilterNodeExecutionId?: string | null;
  hideNodeExecutionFilter?: boolean;
  autoRefresh?: boolean;
  enabled?: boolean;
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
  enabled = true,
  refreshIntervalMs = 5000,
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
  const session = useContext(RunEventSessionContext);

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

  const context = JSON.stringify([runId, session, effectiveNodeExecutionId, filterEventType, filterActorType]);
  const pages = useRef(1);
  const sequence = useRef(0);
  const pagination = useRef<AbortController | null>(null);
  const activeRead = useRef(false);
  const contextRef = useRef(context);
  contextRef.current = context;
  const clearRead = useCallback(() => {
    sequence.current += 1;
    pagination.current?.abort();
    pagination.current = null;
    activeRead.current = false;
    pages.current = 1;
    setEvents([]);
    setNextCursor(null);
    setHasMore(false);
    setLoading(false);
    setExpandedEventKeys([]);
  }, []);

  useLayoutEffect(clearRead, [context, clearRead]);
  useLayoutEffect(() => {
    if (!enabled) setLoading(false);
    return () => {
      sequence.current += 1;
      pagination.current?.abort();
      activeRead.current = false;
    };
  }, [enabled]);

  const readPage = useCallback((cursor: string | null, signal: AbortSignal) =>
    fetchAuditEvents(runId!, {
      nodeExecutionId: effectiveNodeExecutionId || undefined,
      eventType: filterEventType,
      actorType: filterActorType,
      cursor,
      limit: 50,
    }, signal), [runId, effectiveNodeExecutionId, filterEventType, filterActorType]);

  const refresh = useRunSectionRefresh(async (signal) => {
    if (!runId) return;
    pagination.current?.abort();
    pagination.current = null;
    const request = ++sequence.current;
    const owns = () => !signal.aborted && contextRef.current === context && sequence.current === request;
    activeRead.current = true;
    setLoading(true);
    try {
      const loaded: AuditEvent[] = [];
      let cursor: string | null = null;
      let more = false;
      for (let page = 0; page < pages.current; page += 1) {
        const data = await readPage(cursor, signal);
        if (!owns()) return;
        loaded.push(...(data.events || []));
        cursor = data.next_cursor || null;
        more = Boolean(data.has_more);
        if (!more || !cursor) break;
      }
      if (owns()) {
        setEvents(loaded);
        setNextCursor(cursor);
        setHasMore(more);
      }
    } catch (err) {
      if (owns()) {
        message.errorFrom(err, t('runInfo.failedToLoadAudit'));
        if ([401, 403].includes((err as { status?: number }).status ?? 0)) clearRead();
        throw err;
      }
    } finally {
      if (owns()) {
        activeRead.current = false;
        setLoading(false);
      }
    }
  }, {
    runId, section: 'audit', resourceKey: JSON.stringify([context, autoRefresh]), enabled: enabled && Boolean(runId),
    repeat: autoRefresh, intervalMs: Math.max(1000, refreshIntervalMs), onInvalidate: clearRead,
  });

  const fetchMore = useCallback(async (cursor: string | null) => {
    if (!cursor) return refresh();
    if (!runId || !enabled || activeRead.current || pagination.current) return;
    const controller = new AbortController();
    pagination.current = controller;
    const request = ++sequence.current;
    const owns = () => !controller.signal.aborted && contextRef.current === context && sequence.current === request;
    setLoading(true);
    try {
      const data = await readPage(cursor, controller.signal);
      if (!owns()) return;
      pages.current += 1;
      setEvents((prev) => [...prev, ...(data.events || [])]);
      setNextCursor(data.next_cursor || null);
      setHasMore(Boolean(data.has_more));
    } catch (err) {
      if (owns()) {
        message.errorFrom(err, t('runInfo.failedToLoadAudit'));
        if ([401, 403].includes((err as { status?: number }).status ?? 0)) clearRead();
      }
    } finally {
      if (pagination.current === controller) pagination.current = null;
      if (owns()) setLoading(false);
    }
  }, [context, enabled, readPage, refresh, runId, t, clearRead]);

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
