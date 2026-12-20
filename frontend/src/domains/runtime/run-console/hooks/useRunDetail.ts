import { useCallback, useEffect, useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { message, writeLastRunId } from '@shared/index';
import { isRunActive } from '@shared/lib/ACTIVE_RUN_STATUSES';
import { useRunPolling } from '@shared/lib/useRunPolling';
import { useRunEventFeed } from '@shared/lib/useRunEventFeed';
import type { RunProjection } from '@shared/lib/runEventFeed';
import { attemptDetailsChanged, mergeAttemptProjections, mergeRunProjection, runDetailChanged } from '@shared/lib/runEventProjection';
import { isSamePollPayload } from '@domains/runtime/lib';
import {
  fetchRun,
  fetchRunAuditCount,
  fetchRunNodes,
  fetchRuntimeSettings,
} from '../api';

/**
 * useRunDetail — композитор данных детального вида прогона (RunDetailView).
 *
 * Загружает run / nodes / runtime-settings / audit-count в одном Promise.allSettled,
 * сохраняя прежние ссылки через isSamePollPayload (LiveGraph/NodeDetailPanel мемоизированы).
 * На фоновом (silent) поллинге не трогает loading — флаг нужен только для первичного скелетона.
 *
 * Машиная граница ui→api: единственное место, где RunDetailView касается сети.
 */

/* eslint-disable @typescript-eslint/no-explicit-any */

export interface UseRunDetailArgs {
  runId: string;
}

export interface UseRunDetailResult {
  run: any;
  nodes: any[];
  runtimeSettings: any;
  auditEventsCount: number;
  loading: boolean;
  reload: (options?: { silent?: boolean; includeRuntimeSettings?: boolean; signal?: AbortSignal }) => Promise<void>;
}

const POLL_INTERVAL_MS = 2000;

export function useRunDetail({ runId }: UseRunDetailArgs): UseRunDetailResult {
  const { t } = useTranslation();
  const [run, setRun] = useState<any>(null);
  const [nodes, setNodes] = useState<any[]>([]);
  const [runtimeSettings, setRuntimeSettings] = useState<any>(null);
  const [auditEventsCount, setAuditEventsCount] = useState(0);
  const [loading, setLoading] = useState(false);
  const [dataOwner, setDataOwner] = useState('');
  const stream = useRunEventFeed(runId ? { runIds: [runId] } : null);
  const streamRef = useRef(stream);
  streamRef.current = stream;
  const authority = useRef({ scope: stream.scopeKey, invalidated: false, epoch: 0 });
  if (authority.current.scope !== stream.scopeKey || (stream.invalidated && !authority.current.invalidated)) {
    authority.current.epoch++;
  }
  authority.current.scope = stream.scopeKey;
  authority.current.invalidated = stream.invalidated === true;
  const ownerKey = JSON.stringify([runId, stream.scopeKey, authority.current.epoch]);
  const ownerKeyRef = useRef(ownerKey);
  ownerKeyRef.current = ownerKey;
  const pending = useRef(new Set<AbortController>());
  const observed = useRef<RunProjection>();
  const targeted = useRef<{ run?: AbortController; nodes?: AbortController }>({});
  const requestRef = useRef(0);
  const runCommittedRequestRef = useRef(0);
  const nodesCommittedRequestRef = useRef(0);
  const auditCommittedRequestRef = useRef(0);
  const loadingRequestRef = useRef(0);
  const settingsRequestRef = useRef(0);
  const runOwnerRef = useRef(runId);
  const mountedRef = useRef(true);
  runOwnerRef.current = runId;

  useEffect(() => {
    mountedRef.current = true;
    return () => {
      mountedRef.current = false;
      requestRef.current += 1;
      settingsRequestRef.current += 1;
    };
  }, []);

  const reload = useCallback(
    async ({ silent = false, includeRuntimeSettings = true, signal, target = 'all' }: {
      silent?: boolean; includeRuntimeSettings?: boolean; signal?: AbortSignal; target?: 'all' | 'run' | 'nodes';
    } = {}): Promise<void> => {
      if (!runId || !mountedRef.current || runOwnerRef.current !== runId) {
        return;
      }
      const requestId = ++requestRef.current;
      const requestOwner = runId;
      const requestContext = ownerKeyRef.current;
      const ownedController = signal ? null : new AbortController();
      if (ownedController) pending.current.add(ownedController);
      const requestSignal = signal ?? ownedController!.signal;
      const requestedRun = target !== 'nodes';
      const requestedNodes = target !== 'run';
      const activeProjection = streamRef.current.ready
        ? streamRef.current.runs.find((item) => item.runId === runId) : undefined;
      const requestedAudit = target === 'all' && activeProjection?.auditCount == null;
      const settingsRequestId = includeRuntimeSettings ? ++settingsRequestRef.current : null;
      const ownsContext = (): boolean => (
        mountedRef.current
        && runOwnerRef.current === requestOwner
        && ownerKeyRef.current === requestContext
      );
      if (!silent) {
        loadingRequestRef.current = requestId;
        setLoading(true);
      }
      try {
        const settingsRequest: Promise<any> = includeRuntimeSettings
          ? fetchRuntimeSettings(requestSignal)
          : Promise.resolve(null);
        const [runResult, nodeResult, settingsResult, auditResult] = await Promise.allSettled([
          requestedRun ? fetchRun(runId, requestSignal) : Promise.resolve(null),
          requestedNodes ? fetchRunNodes(runId, requestSignal) : Promise.resolve(null),
          settingsRequest,
          requestedAudit ? fetchRunAuditCount(runId, requestSignal) : Promise.resolve(null),
        ]);

        const ownsSettings = includeRuntimeSettings
          && settingsRequestId === settingsRequestRef.current
          && ownsContext()
          && !requestSignal.aborted;
        if (ownsSettings && settingsResult.status === 'fulfilled') {
          setRuntimeSettings(settingsResult.value || null);
        }

        if (!ownsContext() || requestSignal.aborted) {
          return;
        }

        const feed = streamRef.current;
        const projection = feed.ready ? feed.runs.find((item) => item.runId === requestOwner) : undefined;
        if (feed.ready && !projection) {
          setRun(null);
          setNodes([]);
          setAuditEventsCount(0);
          return;
        }
        const errors: unknown[] = [];
        if (runResult.status === 'rejected') {
          errors.push(runResult.reason);
        }

        if (nodeResult.status === 'rejected') {
          errors.push(nodeResult.reason);
        }

        if (auditResult.status === 'rejected') {
          errors.push(auditResult.reason);
        }

        // Runtime settings are optional and their real adapter intentionally converts
        // transport errors to null. Ownership and total-load failure therefore depend
        // only on the required run/nodes/audit resources. In particular, a nodes-only
        // silent poll must not poison the pending initial run request or clear loading.
        const expectedFailures = Number(requestedRun) + Number(requestedNodes) + Number(requestedAudit);
        const hasUsableRun = runResult.status === 'fulfilled' && runResult.value != null;
        const canCommitRun = requestedRun && hasUsableRun && requestId >= runCommittedRequestRef.current;
        const canCommitNodes = requestedNodes && (hasUsableRun || Boolean(projection))
          && nodeResult.status === 'fulfilled'
          && requestId >= nodesCommittedRequestRef.current;
        const canCommitAudit = requestedAudit && hasUsableRun && projection?.auditCount == null
          && auditResult.status === 'fulfilled'
          && requestId >= auditCommittedRequestRef.current;
        if (canCommitRun) {
          runCommittedRequestRef.current = requestId;
          const nextRun = projection ? mergeRunProjection(runResult.value as object, projection) : runResult.value;
          setRun((prev: any) => (isSamePollPayload(prev, nextRun) ? prev : nextRun));
          setDataOwner(requestContext);
          if (loadingRequestRef.current !== 0 && requestId >= loadingRequestRef.current) {
            loadingRequestRef.current = 0;
            setLoading(false);
          }
        }
        if (canCommitNodes) {
          nodesCommittedRequestRef.current = requestId;
          const nextNodes = projection ? mergeAttemptProjections((nodeResult.value || []) as object[], projection) : nodeResult.value || [];
          setNodes((prev: any[]) => (isSamePollPayload(prev, nextNodes) ? prev : nextNodes));
        }
        if (canCommitAudit) {
          auditCommittedRequestRef.current = requestId;
          setAuditEventsCount(Number(auditResult.value?.count) || 0);
        }
        if (errors.length === expectedFailures && requestId >= runCommittedRequestRef.current) {
          setDataOwner(requestContext);
          if (!silent) message.errorFrom(errors[0], t('runConsole.loadRunFailed'));
        }
      } finally {
        if (ownedController) pending.current.delete(ownedController);
        if (ownsContext() && loadingRequestRef.current === requestId) {
          loadingRequestRef.current = 0;
          setLoading(false);
        }
      }
    },
    [runId, t],
  );

  // Стабильная ссылка на актуальный reload для поллинга — чтобы интервал не пересоздавался.
  const reloadRef = useRef(reload);
  reloadRef.current = reload;

  useEffect(() => {
    const requests = pending.current;
    requestRef.current += 1;
    runCommittedRequestRef.current = requestRef.current;
    nodesCommittedRequestRef.current = requestRef.current;
    auditCommittedRequestRef.current = requestRef.current;
    loadingRequestRef.current = 0;
    settingsRequestRef.current += 1;
    setRun(null);
    setNodes([]);
    setRuntimeSettings(null);
    setAuditEventsCount(0);
    setDataOwner(ownerKeyRef.current);
    setLoading(Boolean(runId));
    writeLastRunId(runId);
    observed.current = undefined;
    void reloadRef.current();
    return () => {
      requests.forEach((request) => request.abort());
      requests.clear();
      targeted.current.run?.abort();
      targeted.current.nodes?.abort();
      targeted.current = {};
      requestRef.current += 1;
      loadingRequestRef.current = 0;
      settingsRequestRef.current += 1;
    };
  }, [runId, stream.scopeKey]);

  useEffect(() => {
    if (stream.invalidated) {
      pending.current.forEach((request) => request.abort());
      pending.current.clear();
      targeted.current.run?.abort();
      targeted.current.nodes?.abort();
      setRun(null);
      setNodes([]);
      setRuntimeSettings(null);
      setAuditEventsCount(0);
      observed.current = undefined;
      return;
    }
    if (!stream.ready || !runId) return;
    const projection = stream.runs.find((item) => item.runId === runId);
    if (!projection) {
      setRun(null);
      setNodes([]);
      setAuditEventsCount(0);
      setDataOwner(ownerKeyRef.current);
      setLoading(false);
      return;
    }
    const previous = observed.current;
    observed.current = projection;
    setRun((current: any) => mergeRunProjection(current, projection));
    setNodes((current: any[]) => mergeAttemptProjections(current, projection));
    if (projection.auditCount != null) setAuditEventsCount(projection.auditCount);
    setDataOwner(ownerKeyRef.current);
    const refresh = (target: 'run' | 'nodes') => {
      targeted.current[target]?.abort();
      const controller = new AbortController();
      targeted.current[target] = controller;
      void reloadRef.current({ silent: true, includeRuntimeSettings: false, signal: controller.signal, target });
    };
    if (runDetailChanged(previous, projection)) refresh('run');
    if (attemptDetailsChanged(previous, projection)) refresh('nodes');
  }, [stream.invalidated, stream.ready, stream.runs, runId]);

  // Поллинг каждые 2с, пока run активен (или до первой загрузки, пока run ещё null).
  // На терминальном статусе планировщик отключается. useRunPolling закрывает три бага
  // v1-интервала: рекурсивный setTimeout + abort предыдущего тика (race), pause на
  // скрытой вкладке (document.hidden — больше нет «90 запросов/мин» в фоне), реальная
  // отмена запроса через AbortSignal. Promise.allSettled в reload глотает abort-реджекты,
  // а silent-режим не показывает ошибку — ложных алертов при отмене нет.
  useRunPolling(
    async (signal, reason) => {
      await reloadRef.current({ silent: true, includeRuntimeSettings: reason === 'initial' && stream.invalidated === true, signal });
    },
    [runId, run?.status, stream.scopeKey, stream.invalidated],
    {
      intervalMs: POLL_INTERVAL_MS,
      enabled: Boolean(runId) && !stream.ready && (!run || isRunActive(run.status)),
    },
  );

  return {
    run: dataOwner === ownerKey ? run : null,
    nodes: dataOwner === ownerKey ? nodes : [],
    runtimeSettings: dataOwner === ownerKey ? runtimeSettings : null,
    auditEventsCount: dataOwner === ownerKey ? auditEventsCount : 0,
    loading: Boolean(runId) && (dataOwner !== ownerKey || loading),
    reload,
  };
}
