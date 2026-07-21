import { useEffect, useRef } from 'react';

/**
 * Единый механизм опроса (в frontend/ — три разные реализации).
 * Заготовка: наполнится при переносе домена runtime. Контракт:
 *   - один планировщик (setInterval) на подписчика;
 *   - остановка на скрытой вкладке (visibilitychange);
 *   - передача AbortSignal фабрике запроса для отмены гонок.
 */

export interface PollingOptions {
  intervalMs: number;
  enabled?: boolean;
  pauseWhenHidden?: boolean;
}

export function useRunPolling(
  fetcher: (signal: AbortSignal) => Promise<void>,
  deps: ReadonlyArray<unknown>,
  options: PollingOptions,
): void {
  const { intervalMs, enabled = true, pauseWhenHidden = true } = options;
  const fetcherRef = useRef(fetcher);
  fetcherRef.current = fetcher;

  useEffect(() => {
    if (!enabled) return;
    let controller: AbortController | null = null;
    let timer: ReturnType<typeof setInterval> | null = null;

    const tick = async () => {
      if (pauseWhenHidden && typeof document !== 'undefined' && document.hidden) return;
      controller?.abort();
      controller = new AbortController();
      try {
        await fetcherRef.current(controller.signal);
      } catch {
        // обработку ошибок оставляем подписчику
      }
    };

    timer = setInterval(tick, intervalMs);
    void tick();

    return () => {
      if (timer) clearInterval(timer);
      controller?.abort();
    };
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [enabled, intervalMs, pauseWhenHidden, ...deps]);
}
