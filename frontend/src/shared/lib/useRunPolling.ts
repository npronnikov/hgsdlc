import { useCallback, useEffect, useRef } from 'react';

/**
 * Единый планировщик фонового опроса для frontend.
 *
 * Контракт:
 *   - рекурсивный setTimeout (НЕ setInterval): тик → fetch → setTimeout(tick, delay).
 *     Это позволяет адаптивный интервал — intervalMs может быть числом ИЛИ функцией,
 *     пересчитывающей задержку перед каждым тиком (2s для активного прогона / 10s для
 *     завершённого);
 *   - AbortSignal: перед каждым тиком предыдущий controller отменяется
 *     (`controller?.abort()`), а при размонтировании/смене deps висящий запрос
 *     отменяется в cleanup — поздний ответ от предыдущего тика не перезапишет свежие
 *     данные (закрывает race) и запросы реально отменяются (закрывает no-abort);
 *   - pauseWhenHidden: на скрытой вкладке (document.hidden) fetch не выполняется,
 *     тик перепланируется на обычный интервал — убирает «90 запросов/мин» в фоне;
 *   - стартовый немедленный вызов через setTimeout(tick, 0).
 *   - repeat=false: начальное чтение выполняется, регулярные запросы прекращаются;
 *     ручное обновление отменяет предыдущий запрос и согласуется с очередным тиком.
 *
 * intervalMs держится в ref (обновляется каждый рендер) и НЕ входит в dep-массив
 * эффекта — иначе при function-valued intervalMs эффект пересоздавался бы каждый
 * рендер. Deps эффекта: [enabled, pauseWhenHidden, ...deps]. fetcher тоже в ref.
 * Обработку ошибок оставляем подписчику — catch внутри тика глухой.
 */

export interface PollingOptions {
  intervalMs: number | (() => number);
  enabled?: boolean;
  pauseWhenHidden?: boolean;
  repeat?: boolean;
}

type PollReason = 'initial' | 'poll' | 'manual';

export function useRunPolling(
  fetcher: (signal: AbortSignal, reason: PollReason) => Promise<void>,
  deps: ReadonlyArray<unknown>,
  options: PollingOptions,
): () => Promise<void> {
  const { intervalMs, enabled = true, pauseWhenHidden = true, repeat = true } = options;

  // Актуальный intervalMs — в ref, чтобы не тащить в dep-массив эффекта
  // (function-valued intervalMs иначе пересоздавало бы эффект на каждом рендере).
  const intervalMsRef = useRef(intervalMs);
  intervalMsRef.current = intervalMs;

  // Актуальный fetcher — в ref: стабильная ссылка для эффекта, свежая логика — каждый рендер.
  const fetcherRef = useRef(fetcher);
  fetcherRef.current = fetcher;
  const repeatRef = useRef(repeat);
  repeatRef.current = repeat;
  const controlRef = useRef<{ refresh: () => Promise<void>; syncRepeat: () => void } | null>(null);

  useEffect(() => {
    if (!enabled) return;

    let controller: AbortController | null = null;
    let timer: ReturnType<typeof setTimeout> | null = null;
    let stopped = false;
    let started = false;
    let inFlight = false;

    const computeDelay = (): number => {
      const value = intervalMsRef.current;
      return typeof value === 'function' ? value() : value;
    };

    const clearTimer = (): void => {
      if (timer !== null) clearTimeout(timer);
      timer = null;
    };

    const schedule = (reason: PollReason, delay: number): void => {
      if (stopped || timer !== null || inFlight) return;
      timer = setTimeout(() => {
        timer = null;
        void tick(reason);
      }, delay);
    };

    const tick = async (reason: PollReason): Promise<void> => {
      if (stopped) return;
      clearTimer();
      if (reason === 'poll' && !repeatRef.current) return;
      if (reason !== 'manual' && pauseWhenHidden && typeof document !== 'undefined' && document.hidden) {
        schedule(reason, computeDelay());
        return;
      }
      started = true;
      controller?.abort();
      const request = new AbortController();
      controller = request;
      inFlight = true;
      try {
        await fetcherRef.current(request.signal, reason);
      } catch {
        // обработку ошибок оставляем подписчику
      } finally {
        if (!stopped && controller === request) {
          inFlight = false;
          if (repeatRef.current) schedule('poll', computeDelay());
        }
      }
    };

    controlRef.current = {
      refresh: () => tick('manual'),
      syncRepeat: () => {
        if (!started) return;
        if (repeatRef.current) schedule('poll', computeDelay());
        else clearTimer();
      },
    };
    schedule('initial', 0);

    return () => {
      stopped = true;
      clearTimer();
      controller?.abort();
      controlRef.current = null;
    };
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [enabled, pauseWhenHidden, ...deps]);

  useEffect(() => controlRef.current?.syncRepeat(), [repeat]);

  return useCallback(() => controlRef.current?.refresh() ?? Promise.resolve(), []);
}
