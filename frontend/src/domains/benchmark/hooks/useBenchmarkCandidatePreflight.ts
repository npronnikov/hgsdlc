import { useEffect, useState } from 'react';
import { preflightRunModels, useMcpPreflight, type RunModelPreflightResponse } from '@domains/runtime/run-launch';

export function useBenchmarkCandidatePreflight(projectId: string | null, flowCanonicalName: string | null,
  debugMode: boolean) {
  const mcp = useMcpPreflight({ projectId, flowCanonicalName, debugMode });
  const key = JSON.stringify([projectId, flowCanonicalName, debugMode]);
  const [result, setResult] = useState<{
    key: string; data: RunModelPreflightResponse | null; error: string | null;
  } | null>(null);

  useEffect(() => {
    const controller = new AbortController();
    setResult(null);
    if (projectId && flowCanonicalName) {
      void preflightRunModels(projectId, flowCanonicalName, undefined, controller.signal, debugMode)
        .then((data) => { if (!controller.signal.aborted) setResult({ key, data, error: null }); })
        .catch((cause: unknown) => {
          if (!controller.signal.aborted) setResult({ key, data: null,
            error: cause instanceof Error ? cause.message : String(cause) });
        });
    }
    return () => controller.abort();
  }, [projectId, flowCanonicalName, debugMode, key]);

  const current = result?.key === key ? result : null;
  const models = {
    data: current?.data ?? null,
    error: current?.error ?? null,
    loading: Boolean(projectId && flowCanonicalName && !current),
    ready: Boolean(current?.data && !current.error),
  };
  return { mcp, models, ready: mcp.ready && models.ready };
}
