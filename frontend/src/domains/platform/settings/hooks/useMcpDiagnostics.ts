import { useCallback, useEffect, useRef, useState } from 'react';
import { diagnoseMcpServer } from '../api';
import type { McpDiagnosticPayload, McpDiagnosticResult } from '../model';

export function useMcpDiagnostics(projectId?: string) {
  const [result, setResult] = useState<McpDiagnosticResult | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [loading, setLoading] = useState(false);
  const generation = useRef(0);
  const controller = useRef<AbortController | null>(null);

  const invalidate = useCallback(() => {
    generation.current += 1;
    controller.current?.abort();
    setResult(null);
    setError(null);
    setLoading(false);
  }, []);

  useEffect(() => {
    invalidate();
    return () => { generation.current += 1; controller.current?.abort(); };
  }, [invalidate, projectId]);

  const diagnose = useCallback(async (payload: McpDiagnosticPayload) => {
    invalidate();
    const current = generation.current;
    const abort = new AbortController();
    controller.current = abort;
    setLoading(true);
    try {
      const data = await diagnoseMcpServer(payload, projectId, abort.signal);
      if (current === generation.current) setResult(data);
    } catch (err) {
      if (current === generation.current) setError(err instanceof Error ? err.message : String(err));
    } finally {
      if (current === generation.current) setLoading(false);
    }
  }, [invalidate, projectId]);

  return { result, error, loading, diagnose, invalidate };
}
