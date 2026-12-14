import { useCallback, useLayoutEffect, useRef, useState } from 'react';
import { ApiRequestError } from '@shared/index';
import { getCodingAgentCheck, startCodingAgentCheck, type CodingAgentCheckStatus } from '../api';

const pendingStates = new Set<CodingAgentCheckStatus['state']>([
  'WAITING_FOR_WORKER', 'WAITING_FOR_SETTINGS', 'QUEUED', 'RUNNING',
]);

export interface AgentCheckResult {
  status: CodingAgentCheckStatus | null;
  busy: boolean;
  error: { detail?: string } | null;
}

interface ActiveCheck {
  controller: AbortController;
  timer?: ReturnType<typeof setTimeout>;
}

const idle: AgentCheckResult = { status: null, busy: false, error: null };

export function useCodingAgentCheck(
  configurationKey: string | null,
  reloadModels: () => void,
): AgentCheckResult & { start: () => Promise<void> } {
  const activeCheck = useRef<ActiveCheck | null>(null);
  const [result, setResult] = useState<AgentCheckResult>(idle);

  useLayoutEffect(() => {
    setResult(idle);
    return () => {
      const active = activeCheck.current;
      activeCheck.current = null;
      active?.controller.abort();
      clearTimeout(active?.timer);
    };
  }, [configurationKey]);

  const start = useCallback(async () => {
    if (configurationKey === null || activeCheck.current) return;
    const check: ActiveCheck = { controller: new AbortController() };
    activeCheck.current = check;
    setResult({ ...idle, busy: true });

    const read = async (request: () => Promise<CodingAgentCheckStatus>) => {
      try {
        const status = await request();
        if (activeCheck.current !== check) return;
        const busy = pendingStates.has(status.state);
        setResult({ status, busy, error: null });
        if (busy) {
          check.timer = setTimeout(() => {
            void read(() => getCodingAgentCheck(status.check_id, check.controller.signal));
          }, 1000);
        } else {
          activeCheck.current = null;
          if (status.state === 'SUCCEEDED') reloadModels();
        }
      } catch (error) {
        if (activeCheck.current !== check) return;
        activeCheck.current = null;
        setResult({ ...idle, error: { detail: error instanceof ApiRequestError ? error.message : undefined } });
      }
    };

    await read(() => startCodingAgentCheck(check.controller.signal));
  }, [configurationKey, reloadModels]);

  return { ...result, start };
}
