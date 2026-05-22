import { useCallback, useEffect, useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { message, writeLastRunId } from '@shared/index';
import { isRunActive } from '@shared/lib/ACTIVE_RUN_STATUSES';
import { useRunPolling } from '@shared/lib/useRunPolling';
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
    async ({ silent = false, includeRuntimeSettings = true, signal }: { silent?: boolean; includeRuntimeSettings?: boolean; signal?: AbortSignal } = {}): Promise<void> => {
      if (!runId || !mountedRef.current || runOwnerRef.current !== runId) {
        return;
      }
      const requestId = ++requestRef.current;
      const requestOwner = runId;
      const settingsRequestId = includeRuntimeSettings ? ++settingsRequestRef.current : null;
      const ownsContext = (): boolean => (
        mountedRef.current
        && runOwnerRef.current === requestOwner
      );
      if (!silent) {
        loadingRequestRef.current = requestId;
        setLoading(true);
      }
      try {
        const settingsRequest: Promise<any> = includeRuntimeSettings
          ? fetchRuntimeSettings(signal)
          : Promise.resolve(null);
        const [runResult, nodeResult, settingsResult, auditResult] = await Promise.allSettled([
          fetchRun(runId, signal),
          fetchRunNodes(runId, signal),
          settingsRequest,
          fetchRunAuditCount(runId, signal),
        ]);

        const ownsSettings = includeRuntimeSettings
          && settingsRequestId === settingsRequestRef.current
          && mountedRef.current
          && runOwnerRef.current === requestOwner
          && !signal?.aborted;
        if (ownsSettings && settingsResult.status === 'fulfilled') {
          setRuntimeSettings(settingsResult.value || null);
        }

        if (!ownsContext() || signal?.aborted) {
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
        const expectedFailures = 3;
        const hasUsableRun = runResult.status === 'fulfilled' && runResult.value != null;
        const canCommitRun = hasUsableRun && requestId >= runCommittedRequestRef.current;
        const canCommitNodes = hasUsableRun
          && nodeResult.status === 'fulfilled'
          && requestId >= nodesCommittedRequestRef.current;
        const canCommitAudit = hasUsableRun
          && auditResult.status === 'fulfilled'
          && requestId >= auditCommittedRequestRef.current;
        if (canCommitRun) {
          runCommittedRequestRef.current = requestId;
          setRun((prev: any) => (isSamePollPayload(prev, runResult.value) ? prev : runResult.value));
          setDataOwner(requestOwner);
          if (loadingRequestRef.current !== 0 && requestId >= loadingRequestRef.current) {
            loadingRequestRef.current = 0;
            setLoading(false);
          }
        }
        if (canCommitNodes) {
          nodesCommittedRequestRef.current = requestId;
          const nextNodes = nodeResult.value || [];
          setNodes((prev: any[]) => (isSamePollPayload(prev, nextNodes) ? prev : nextNodes));
        }
        if (canCommitAudit) {
          auditCommittedRequestRef.current = requestId;
          setAuditEventsCount(Number(auditResult.value?.count) || 0);
        }
        if (!silent && errors.length === expectedFailures && requestId >= runCommittedRequestRef.current) {
          message.errorFrom(errors[0], t('runConsole.loadRunFailed'));
        }
      } finally {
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
    setDataOwner(runId);
    setLoading(Boolean(runId));
    writeLastRunId(runId);
    void reloadRef.current();
    return () => {
      requestRef.current += 1;
      loadingRequestRef.current = 0;
      settingsRequestRef.current += 1;
    };
  }, [runId]);

  // Поллинг каждые 2с, пока run активен (или до первой загрузки, пока run ещё null).
  // На терминальном статусе планировщик отключается. useRunPolling закрывает три бага
  // v1-интервала: рекурсивный setTimeout + abort предыдущего тика (race), pause на
  // скрытой вкладке (document.hidden — больше нет «90 запросов/мин» в фоне), реальная
  // отмена запроса через AbortSignal. Promise.allSettled в reload глотает abort-реджекты,
  // а silent-режим не показывает ошибку — ложных алертов при отмене нет.
  useRunPolling(
    async (signal) => {
      await reloadRef.current({ silent: true, includeRuntimeSettings: false, signal });
    },
    [runId, run?.status],
    {
      intervalMs: POLL_INTERVAL_MS,
      enabled: Boolean(runId) && (!run || isRunActive(run.status)),
    },
  );

  return {
    run: dataOwner === runId ? run : null,
    nodes: dataOwner === runId ? nodes : [],
    runtimeSettings: dataOwner === runId ? runtimeSettings : null,
    auditEventsCount: dataOwner === runId ? auditEventsCount : 0,
    loading: Boolean(runId) && (dataOwner !== runId || loading),
    reload,
  };
}
