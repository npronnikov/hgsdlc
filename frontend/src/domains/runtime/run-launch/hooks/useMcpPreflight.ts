import { useEffect, useRef, useState } from 'react';
import { preflightMcpRefs } from '../api';
import type { McpRefIssue } from '../model';

export interface UseMcpPreflightResult {
  issues: McpRefIssue[];
  loading: boolean;
  error: unknown;
  ready: boolean;
}

export function useMcpPreflight(args: {
  projectId: string | null;
  flowCanonicalName: string | null;
  debugMode?: boolean;
  flowRevision?: number;
}): UseMcpPreflightResult {
  const { projectId, flowCanonicalName, debugMode = false, flowRevision } = args;
  const [result, setResult] = useState<{
    key: string;
    issues: McpRefIssue[];
    error: unknown;
  } | null>(null);
  const [loading, setLoading] = useState(false);
  const requestSequence = useRef(0);
  const key = JSON.stringify([projectId, flowCanonicalName, debugMode, flowRevision]);

  useEffect(() => {
    const sequence = ++requestSequence.current;
    const abortController = new AbortController();
    if (!projectId || !flowCanonicalName) {
      setResult(null);
      setLoading(false);
      return () => abortController.abort();
    }
    setResult(null);
    setLoading(true);
    void preflightMcpRefs(projectId, flowCanonicalName, abortController.signal, debugMode)
      .then((issues) => {
        if (abortController.signal.aborted || sequence !== requestSequence.current) return;
        setResult({ key, issues, error: null });
      })
      .catch((error: unknown) => {
        if (abortController.signal.aborted || sequence !== requestSequence.current) return;
        setResult({ key, issues: [], error });
      })
      .finally(() => {
        if (!abortController.signal.aborted && sequence === requestSequence.current) setLoading(false);
      });
    return () => abortController.abort();
  }, [projectId, flowCanonicalName, debugMode, flowRevision, key]);

  const current = result?.key === key ? result : null;
  return {
    issues: current?.issues ?? [],
    loading,
    error: current?.error ?? null,
    ready: current !== null && !loading && !current.error && current.issues.length === 0,
  };
}
