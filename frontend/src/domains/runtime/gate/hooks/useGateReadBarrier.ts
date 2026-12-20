import { useMemo, useRef } from 'react';

/** A direct manual Gate read has a result needed by a mutation or conflict recovery.
 * Automatic section refresh waits for it instead of invalidating that result. */
export function useGateReadBarrier() {
  const current = useRef<{ controller: AbortController; settled: Promise<void>; settle: () => void } | null>(null);
  return useMemo(() => {
    const cancelManual = () => {
      const previous = current.current;
      current.current = null;
      previous?.controller.abort();
      previous?.settle();
    };
    return {
      beginManual: () => {
        cancelManual();
        const controller = new AbortController();
        let settle!: () => void;
        const settled = new Promise<void>(resolve => { settle = resolve; });
        const read = { controller, settled, settle };
        current.current = read;
        return {
          signal: controller.signal,
          finish: () => {
            if (current.current === read) current.current = null;
            settle();
          },
        };
      },
      cancelManual,
      runAutomatic: async (signal: AbortSignal, read: () => Promise<unknown>) => {
        while (current.current && !signal.aborted) {
          const { settled } = current.current;
          await new Promise<void>((resolve) => {
            const finish = () => { signal.removeEventListener('abort', finish); resolve(); };
            signal.addEventListener('abort', finish, { once: true });
            void settled.then(finish);
          });
        }
        if (!signal.aborted) await read();
      },
    };
  }, []);
}
