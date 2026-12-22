import { RunEventSessionContext } from '@shared/auth/RunEventSessionContext';
import { useContext, useCallback, useEffect, useRef, useState } from 'react';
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
  staleSince?: number;
  nodesStale?: boolean;
  denied?: boolean;
  revoke: () => void;
  onReadError: (error: unknown) => void;
  reload: (options?: { silent?: boolean; includeRuntimeSettings?: boolean; signal?: AbortSignal }) => Promise<void>;
}

const POLL_INTERVAL_MS = 5000;

export function useRunDetail({ runId }: UseRunDetailArgs): UseRunDetailResult {
  const { t } = useTranslation();
  const [run, setRun] = useState<any>(null);
  const [nodes, setNodes] = useState<any[]>([]);
  const [runtimeSettings, setRuntimeSettings] = useState<any>(null);
  const [auditEventsCount, setAuditEventsCount] = useState(0);
  const [staleSince, setStaleSince] = useState<number>();
  const lastRead = useRef(Date.now());
  const lastNodesRead = useRef(Date.now());
  const nodesFailure = useRef(0);
  const [nodesStaleSince, setNodesStaleSince] = useState<number>();
  const [loading, setLoading] = useState(false);
  const [dataOwner, setDataOwner] = useState('');
  const session = useContext(RunEventSessionContext);
  const scope = JSON.stringify([runId, session]);
  const [blocked, setBlocked] = useState('');
  const revoked = useRef('');
  const stream = useRunEventFeed(runId ? { runIds: [runId] } : null, blocked === scope);
  const missing = stream.ready && !stream.runs.some(item => item.runId === runId);
  const denied = blocked === scope || stream.accessDenied === true || missing;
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

  const revoke = useCallback(() => {
    if (!mountedRef.current || ownerKeyRef.current !== ownerKey || revoked.current === scope) return;
    revoked.current = scope;
    pending.current.forEach(request => request.abort());
    targeted.current.run?.abort();
    targeted.current.nodes?.abort();
    observed.current = undefined;
    setBlocked(scope);
    setRun(null);
    setNodes([]);
    setNodesStaleSince(undefined);
    setAuditEventsCount(0);
    setRuntimeSettings(null);
    setStaleSince(undefined);
    setLoading(false);
  }, [scope, ownerKey]);

  const reload = useCallback(
    async ({ silent = false, includeRuntimeSettings = true, signal, target = 'all' }: {
      silent?: boolean; includeRuntimeSettings?: boolean; signal?: AbortSignal; target?: 'all' | 'run' | 'nodes';
    } = {}): Promise<void> => {
      if (denied || revoked.current === scope || !runId || !mountedRef.current || ownerKeyRef.current !== ownerKey) {
        return;
      }
      const requestId = ++requestRef.current;
      const requestOwner = runId;
      const requestContext = ownerKeyRef.current;
      const ownedController = new AbortController();
      pending.current.add(ownedController);
      const abort = () => ownedController.abort();
      if (signal?.aborted) abort();
      else signal?.addEventListener('abort', abort, { once: true });
      const requestSignal = ownedController.signal;
      const requestedRun = target !== 'nodes';
      const requestedNodes = target !== 'run';
      const activeProjection = streamRef.current.ready
        ? streamRef.current.runs.find((item) => item.runId === runId) : undefined;
      const requestedAudit = target === 'all' && activeProjection?.auditCount == null;
      const settingsRequestId = includeRuntimeSettings ? ++settingsRequestRef.current : null;
      const ownsContext = (): boolean => (
        mountedRef.current
        && revoked.current !== scope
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
        // All three endpoints enforce the same Run visibility permission. A nodes-only
        // refresh can be the first call to observe revocation while SSE is connected.
        const onRunReadError = (error: unknown): never => {
          const status = (error as { status?: number } | null)?.status;
          if (ownsContext() && !requestSignal.aborted && status && [401, 403, 404, 410].includes(status)) revoke();
          throw error;
        };
        const [runResult, nodeResult, settingsResult, auditResult] = await Promise.allSettled([
          requestedRun ? fetchRun(runId, requestSignal).catch(onRunReadError) : Promise.resolve(null),
          requestedNodes ? fetchRunNodes(runId, requestSignal).catch(onRunReadError) : Promise.resolve(null),
          settingsRequest,
          requestedAudit ? fetchRunAuditCount(runId, requestSignal).catch(onRunReadError) : Promise.resolve(null),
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
        if (requestedRun && requestId >= runCommittedRequestRef.current && runResult.status === 'rejected') {
          setStaleSince(lastRead.current);
        }
        if (canCommitRun) {
          lastRead.current = Date.now();
          setStaleSince(undefined);
          runCommittedRequestRef.current = requestId;
          const nextRun = projection ? mergeRunProjection(runResult.value as object, projection) : runResult.value;
          setRun((prev: any) => (isSamePollPayload(prev, nextRun) ? prev : nextRun));
          setDataOwner(requestContext);
          if (loadingRequestRef.current !== 0 && requestId >= loadingRequestRef.current) {
            loadingRequestRef.current = 0;
            setLoading(false);
          }
        }
        if (requestedNodes && requestId >= nodesCommittedRequestRef.current && nodeResult.status === 'rejected') {
          setNodesStaleSince(lastNodesRead.current);
          nodesFailure.current = requestId;
        }
        if (canCommitNodes) {
          if (requestId >= nodesFailure.current || canCommitRun) {
            lastNodesRead.current = Date.now();
            setNodesStaleSince(undefined);
          }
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
        signal?.removeEventListener('abort', abort);
        pending.current.delete(ownedController);
        if (ownsContext() && loadingRequestRef.current === requestId) {
          loadingRequestRef.current = 0;
          setLoading(false);
        }
      }
    },
    [runId, scope, ownerKey, denied, revoke, t],
  );

  // Older servers and missing log files can return 404 independently of Run access.
  const onReadError = useCallback((error: unknown) => {
    const status = (error as { status?: number } | null)?.status;
    if (status === 401 || status === 403) revoke();
    if (status === 404 || status === 410) {
      void reload({ silent: true, includeRuntimeSettings: false, target: 'run' });
    }
  }, [reload, revoke]);

  // Стабильная ссылка на актуальный reload для поллинга — чтобы интервал не пересоздавался.
  const reloadRef = useRef(reload);
  reloadRef.current = reload;

  useEffect(() => {
    if (revoked.current === scope) return;
    revoked.current = '';
    setBlocked('');
    lastRead.current = lastNodesRead.current = Date.now();
    setStaleSince(undefined);
    const requests = pending.current;
    requestRef.current += 1;
    runCommittedRequestRef.current = requestRef.current;
    nodesCommittedRequestRef.current = requestRef.current;
    auditCommittedRequestRef.current = requestRef.current;
    loadingRequestRef.current = 0;
    settingsRequestRef.current += 1;
    setRun(null);
    setNodes([]);
    setNodesStaleSince(undefined);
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
  }, [runId, stream.scopeKey, scope]);

  useEffect(() => {
    if (denied) {
      revoke();
      return;
    }
    if (revoked.current === scope) return;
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
    if (!projection) return;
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
  }, [stream.invalidated, stream.ready, stream.runs, runId, denied, scope, revoke]);

  // Поллинг каждые 5с, пока run активен (или до первой загрузки, пока run ещё null).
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
      enabled: !denied && Boolean(runId) && (staleSince != null || nodesStaleSince != null || (!stream.ready && (!run || isRunActive(run.status)))),
    },
  );

  const readable = dataOwner === ownerKey && !denied;
  return {
    staleSince: readable ? (nodesStaleSince ?? staleSince) : undefined, denied, revoke, onReadError,
    run: readable ? run : null,
    nodes: readable ? nodes : [],
    nodesStale: readable && nodesStaleSince != null,
    runtimeSettings: readable ? runtimeSettings : null,
    auditEventsCount: readable ? auditEventsCount : 0,
    loading: !denied && Boolean(runId) && (dataOwner !== ownerKey || loading),
    reload,
  };
}
