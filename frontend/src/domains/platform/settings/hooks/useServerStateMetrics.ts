/**
 * useServerStateMetrics — окно + загрузка сэмплов для графика «Состояние сервера».
 *
 * Текущее окно (stepsBack=0) анкерится к now и авто-обновляется poll-ом с интервалом
 * сэмплирования из runtime-настроек; шаг назад переключает на разовую загрузку.
 * readOnly выключает опрос, когда панель «Память» не открыта.
 */

import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { message, useRunPolling } from '@shared/index';
import { getRuntimeSettings, getServerStateMetrics } from '../api';
import type { ServerMetricSample, ServerStateMetrics } from '../model';
import {
  deriveLatest,
  windowBounds,
  type LatestServerState,
  type ServerStateWindowBounds,
  type ServerStateWindowMinutes,
} from '../model';
import { useWorkerSelection, type WorkerSelection } from './useWorkerSelection';

const DEFAULT_INTERVAL_SECONDS = 10;
const STALE_AFTER_INTERVALS = 2;
const NO_SAMPLES: ServerMetricSample[] = [];

export interface UseServerStateMetricsResult extends WorkerSelection {
  windowMinutes: ServerStateWindowMinutes;
  setWindowMinutes: (minutes: ServerStateWindowMinutes) => void;
  stepsBack: number;
  stepBack: () => void;
  stepForward: () => void;
  canGoForward: boolean;
  bounds: ServerStateWindowBounds;
  samples: ServerMetricSample[];
  latest: LatestServerState | null;
  /** Фактический интервал авто-рефреша, секунды (из runtime-настроек, дефолт 10). */
  intervalSeconds: number;
  /** Перечитать интервал из runtime-настроек (после Save секции) — poll подхватит на следующем тике. */
  refreshInterval: () => Promise<void>;
  /** Живое окно не обновляется (тики полла падают дольше 2 интервалов). */
  stale: boolean;
}

export function useServerStateMetrics(
  readOnly = false,
  workerSelection?: WorkerSelection,
): UseServerStateMetricsResult {
  const { t } = useTranslation();
  const [windowMinutes, setWindowMinutesState] = useState<ServerStateWindowMinutes>(60);
  const [bounds, setBounds] = useState<ServerStateWindowBounds>(() => windowBounds(Date.now(), 60, 0));
  const ownSelection = useWorkerSelection(!readOnly && workerSelection == null);
  const selection = workerSelection ?? ownSelection;
  const workerId = selection.selectedWorker?.worker_id;
  const [navigation, setNavigation] = useState<{ workerId: string | undefined; steps: number }>();
  const stepsBack = navigation?.workerId === workerId ? navigation?.steps ?? 0 : 0;
  const canLoad = !readOnly && selection.workerDirectoryLoaded && (!selection.workerSelectionRequired || workerId != null);
  const [snapshot, setSnapshot] = useState<{ workerId: string | undefined; data: ServerStateMetrics }>();
  const [intervalSeconds, setIntervalSeconds] = useState(DEFAULT_INTERVAL_SECONDS);
  const [stale, setStale] = useState(false);
  const reqSeq = useRef(0);
  const lastSuccessAt = useRef<number | null>(null);

  // windowMinutes/stepsBack/intervalSeconds — в ref: poll-фетчер берёт актуальное окно без пересоздания poll-а
  const windowMinutesRef = useRef(windowMinutes);
  windowMinutesRef.current = windowMinutes;
  const stepsBackRef = useRef(stepsBack);
  stepsBackRef.current = stepsBack;
  const intervalSecondsRef = useRef(intervalSeconds);
  intervalSecondsRef.current = intervalSeconds;

  const refreshInterval = useCallback(async (): Promise<void> => {
    if (readOnly) return;
    try {
      const settings = await getRuntimeSettings();
      const seconds = Number(settings?.server_metric_interval_seconds);
      if (Number.isFinite(seconds) && seconds > 0) {
        setIntervalSeconds(seconds);
      }
    } catch {
      // интервал остаётся прежним — график не должен падать из-за настроек
    }
  }, [readOnly]);

  useEffect(() => {
    void refreshInterval();
  }, [refreshInterval]);

  const loadOnce = useCallback(
    async (signal?: AbortSignal, silent = false): Promise<void> => {
      const seq = ++reqSeq.current;
      const nextBounds = windowBounds(Date.now(), windowMinutesRef.current, stepsBackRef.current);
      try {
        const data = await getServerStateMetrics(
          new Date(nextBounds.from).toISOString(),
          new Date(nextBounds.to).toISOString(),
          signal,
          workerId,
        );
        // поздно резолвившийся запрос не должен перезатирать более свежее окно
        if (!signal?.aborted && reqSeq.current === seq) {
          setSnapshot({ workerId, data });
          setBounds(nextBounds);
          lastSuccessAt.current = Date.now();
          setStale(false);
        }
      } catch (err) {
        if (!signal?.aborted && reqSeq.current === seq) {
          // живой тик молчит (без тостов), но затянувшийся сбой помечаем устареванием
          const last = lastSuccessAt.current;
          if (last != null) {
            setStale(Date.now() - last > STALE_AFTER_INTERVALS * intervalSecondsRef.current * 1000);
          }
          if (!silent) {
            message.errorFrom(err as Error, t('settingsPage.serverState.failedLoad'));
          }
        }
      }
    },
    [t, workerId],
  );

  // Разовая загрузка исторического окна: poll на нём выключен
  useEffect(() => {
    if (!canLoad || stepsBack === 0) return;
    const controller = new AbortController();
    void loadOnce(controller.signal, false);
    return () => controller.abort();
  }, [canLoad, loadOnce, stepsBack, windowMinutes]);

  useRunPolling(
    (signal) => loadOnce(signal, true),
    [windowMinutes, stepsBack, workerId],
    {
      intervalMs: intervalSeconds * 1000,
      enabled: canLoad && stepsBack === 0,
      pauseWhenHidden: true,
    },
  );

  // Смена размера окна возвращает к текущему — «вперёд» дальше now невозможно по смыслу
  const setWindowMinutes = useCallback((minutes: ServerStateWindowMinutes) => {
    setWindowMinutesState(minutes);
    setNavigation({ workerId, steps: 0 });
  }, [workerId]);

  const stepBack = useCallback(() => {
    setNavigation((previous) => ({
      workerId,
      steps: (previous?.workerId === workerId ? previous?.steps ?? 0 : 0) + 1,
    }));
  }, [workerId]);

  const stepForward = useCallback(() => {
    setNavigation((previous) => ({
      workerId,
      steps: Math.max(0, (previous?.workerId === workerId ? previous?.steps ?? 0 : 0) - 1),
    }));
  }, [workerId]);

  const selectWorker = useCallback((nextWorkerId: string) => {
    if (nextWorkerId === workerId) return;
    reqSeq.current += 1;
    lastSuccessAt.current = null;
    selection.selectWorker(nextWorkerId);
    setSnapshot(undefined);
    setStale(false);
    setNavigation(undefined);
    setBounds(windowBounds(Date.now(), windowMinutesRef.current, 0));
  }, [selection, workerId]);

  const data = snapshot?.workerId === workerId ? snapshot?.data : undefined;
  const samples = data?.samples ?? NO_SAMPLES;
  const latest = useMemo(
    () => deriveLatest(stepsBack === 0 && data?.latest ? [data.latest] : samples),
    [data, samples, stepsBack],
  );

  return {
    ...selection,
    selectWorker,
    windowMinutes,
    setWindowMinutes,
    stepsBack,
    stepBack,
    stepForward,
    canGoForward: stepsBack > 0,
    bounds,
    samples,
    latest,
    intervalSeconds,
    refreshInterval,
    stale,
  };
}
