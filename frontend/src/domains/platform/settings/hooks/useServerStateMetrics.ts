/**
 * useServerStateMetrics — окно + загрузка сэмплов для графика «Состояние сервера».
 *
 * Текущее окно (stepsBack=0) анкерится к now и авто-обновляется poll-ом с интервалом
 * сэмплирования из runtime-настроек; шаг назад переключает на разовую загрузку.
 * readOnly — ни метрик, ни настроек не запрашиваем.
 */

import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { message, useRunPolling } from '@shared/index';
import { getRuntimeSettings, getServerStateMetrics } from '../api';
import type { ServerMetricSample } from '../model';
import {
  canStepForward,
  deriveLatest,
  windowBounds,
  type LatestServerState,
  type ServerStateWindowBounds,
  type ServerStateWindowMinutes,
} from '../model';

const DEFAULT_INTERVAL_SECONDS = 10;

export interface UseServerStateMetricsResult {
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
}

export function useServerStateMetrics(readOnly = false): UseServerStateMetricsResult {
  const { t } = useTranslation();
  const [windowMinutes, setWindowMinutesState] = useState<ServerStateWindowMinutes>(60);
  const [stepsBack, setStepsBack] = useState(0);
  const [bounds, setBounds] = useState<ServerStateWindowBounds>(() => windowBounds(Date.now(), 60, 0));
  const [samples, setSamples] = useState<ServerMetricSample[]>([]);
  const [intervalSeconds, setIntervalSeconds] = useState(DEFAULT_INTERVAL_SECONDS);
  const reqSeq = useRef(0);

  // windowMinutes/stepsBack — в ref: poll-фетчер берёт актуальное окно без пересоздания poll-а
  const windowMinutesRef = useRef(windowMinutes);
  windowMinutesRef.current = windowMinutes;
  const stepsBackRef = useRef(stepsBack);
  stepsBackRef.current = stepsBack;

  useEffect(() => {
    if (readOnly) return;
    let alive = true;
    getRuntimeSettings()
      .then((settings) => {
        if (!alive) return;
        const seconds = Number(settings?.server_metric_interval_seconds);
        if (Number.isFinite(seconds) && seconds > 0) {
          setIntervalSeconds(seconds);
        }
      })
      .catch(() => {
        // интервал остаётся дефолтным — график не должен падать из-за настроек
      });
    return () => {
      alive = false;
    };
  }, [readOnly]);

  const loadOnce = useCallback(
    async (signal?: AbortSignal, silent = false): Promise<void> => {
      const seq = ++reqSeq.current;
      const nextBounds = windowBounds(Date.now(), windowMinutesRef.current, stepsBackRef.current);
      try {
        const data = await getServerStateMetrics(
          new Date(nextBounds.from).toISOString(),
          new Date(nextBounds.to).toISOString(),
          signal,
        );
        // поздно резолвившийся запрос не должен перезатирать более свежее окно
        if (reqSeq.current === seq) {
          setSamples(Array.isArray(data?.samples) ? data.samples : []);
          setBounds(nextBounds);
        }
      } catch (err) {
        if (!silent && reqSeq.current === seq) {
          message.errorFrom(err as Error, t('settingsPage.serverState.failedLoad'));
        }
      }
    },
    [t],
  );

  // Разовая загрузка исторического окна: poll на нём выключен
  useEffect(() => {
    if (readOnly || stepsBack === 0) return;
    void loadOnce(undefined, false);
  }, [loadOnce, readOnly, stepsBack, windowMinutes]);

  useRunPolling(
    (signal) => loadOnce(signal, true),
    [windowMinutes, stepsBack],
    {
      intervalMs: intervalSeconds * 1000,
      enabled: !readOnly && stepsBack === 0,
      pauseWhenHidden: true,
    },
  );

  // Смена размера окна возвращает к текущему — «вперёд» дальше now невозможно по смыслу
  const setWindowMinutes = useCallback((minutes: ServerStateWindowMinutes) => {
    setWindowMinutesState(minutes);
    setStepsBack(0);
  }, []);

  const stepBack = useCallback(() => {
    setStepsBack((prev) => prev + 1);
  }, []);

  const stepForward = useCallback(() => {
    setStepsBack((prev) => Math.max(0, prev - 1));
  }, []);

  const latest = useMemo(() => deriveLatest(samples), [samples]);

  return {
    windowMinutes,
    setWindowMinutes,
    stepsBack,
    stepBack,
    stepForward,
    canGoForward: canStepForward(bounds, Date.now()),
    bounds,
    samples,
    latest,
    intervalSeconds,
  };
}
