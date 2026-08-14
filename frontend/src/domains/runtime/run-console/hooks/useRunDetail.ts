import { useCallback, useEffect, useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { message, writeLastRunId } from '@shared/index';
import { ACTIVE_RUN_STATUSES } from '@shared/lib/ACTIVE_RUN_STATUSES';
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

  const reload = useCallback(
    async ({ silent = false, includeRuntimeSettings = true, signal }: { silent?: boolean; includeRuntimeSettings?: boolean; signal?: AbortSignal } = {}): Promise<void> => {
      if (!runId) {
        return;
      }
      if (!silent) {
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

        const errors: unknown[] = [];
        if (runResult.status === 'fulfilled') {
          setRun((prev: any) => (isSamePollPayload(prev, runResult.value) ? prev : runResult.value));
        } else {
          errors.push(runResult.reason);
        }

        if (nodeResult.status === 'fulfilled') {
          const nextNodes = nodeResult.value || [];
          setNodes((prev: any[]) => (isSamePollPayload(prev, nextNodes) ? prev : nextNodes));
        } else {
          errors.push(nodeResult.reason);
        }

        if (includeRuntimeSettings) {
          if (settingsResult.status === 'fulfilled') {
            setRuntimeSettings(settingsResult.value || null);
          } else {
            errors.push(settingsResult.reason);
          }
        }

        if (auditResult.status === 'fulfilled') {
          setAuditEventsCount(Number(auditResult.value?.count) || 0);
        } else {
          errors.push(auditResult.reason);
        }

        const expectedFailures = includeRuntimeSettings ? 4 : 3;
        if (!silent && errors.length === expectedFailures) {
          message.errorFrom(errors[0], t('runConsole.loadRunFailed'));
        }
      } finally {
        if (!silent) {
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
    writeLastRunId(runId);
    void reloadRef.current();
  }, [runId, reload]);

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
      enabled: Boolean(runId) && (!run || ACTIVE_RUN_STATUSES.includes(run.status)),
    },
  );

  return {
    run,
    nodes,
    runtimeSettings,
    auditEventsCount,
    loading,
    reload,
  };
}
