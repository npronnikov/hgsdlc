import { useEffect, useRef } from 'react';

/**
 * Единый планировщик фонового опроса для frontend2.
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
}

export function useRunPolling(
  fetcher: (signal: AbortSignal) => Promise<void>,
  deps: ReadonlyArray<unknown>,
  options: PollingOptions,
): void {
  const { intervalMs, enabled = true, pauseWhenHidden = true } = options;

  // Актуальный intervalMs — в ref, чтобы не тащить в dep-массив эффекта
  // (function-valued intervalMs иначе пересоздавало бы эффект на каждом рендере).
  const intervalMsRef = useRef(intervalMs);
  intervalMsRef.current = intervalMs;

  // Актуальный fetcher — в ref: стабильная ссылка для эффекта, свежая логика — каждый рендер.
  const fetcherRef = useRef(fetcher);
  fetcherRef.current = fetcher;

  useEffect(() => {
    if (!enabled) return;

    let controller: AbortController | null = null;
    let timer: ReturnType<typeof setTimeout> | null = null;
    let stopped = false;

    const computeDelay = (): number => {
      const value = intervalMsRef.current;
      return typeof value === 'function' ? value() : value;
    };

    const tick = async (): Promise<void> => {
      if (stopped) return;
      // На скрытой вкладке не fetch'им — перепланируем тик на обычный интервал.
      if (pauseWhenHidden && typeof document !== 'undefined' && document.hidden) {
        timer = setTimeout(tick, computeDelay());
        return;
      }
      // Отмена висящего запроса: его поздний ответ не перезапишет свежие данные.
      controller?.abort();
      controller = new AbortController();
      try {
        await fetcherRef.current(controller.signal);
      } catch {
        // обработку ошибок оставляем подписчику
      }
      if (stopped) return;
      // Адаптивный интервал: задержка пересчитывается перед каждым тиком.
      timer = setTimeout(tick, computeDelay());
    };

    // Стартовый немедленный вызов.
    timer = setTimeout(tick, 0);

    return () => {
      stopped = true;
      if (timer) clearTimeout(timer);
      controller?.abort();
    };
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [enabled, pauseWhenHidden, ...deps]);
}
