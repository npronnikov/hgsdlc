/**
 * useExternalGatePreflight — preflight late binding-а внешних гейтов выбранного
 * флоу: ok / choice_required / missing по каждому external_gate-узлу. Селекты
 * выбора пользователь пишет в поле формы external_gate_bindings.
 */

import { useCallback, useEffect, useRef, useState } from 'react';
import { fetchExternalGatePreflight, type ExternalGatePreflightNode } from '../api';

export interface UseExternalGatePreflightResult {
  nodes: ExternalGatePreflightNode[];
  loading: boolean;
  error: unknown;
  /** false, пока есть узлы в статусе missing (ран стартовать нельзя) */
  launchable: boolean;
  retry: () => void;
}

export function useExternalGatePreflight(
  projectId: string | null,
  flowCanonicalName: string | null,
): UseExternalGatePreflightResult {
  const [nodes, setNodes] = useState<ExternalGatePreflightNode[]>([]);
  const [loading, setLoading] = useState(false);
  const [error, setError] = useState<unknown>(null);
  const [reloadKey, setReloadKey] = useState(0);
  const requestSequence = useRef(0);

  const retry = useCallback(() => setReloadKey((value) => value + 1), []);

  useEffect(() => {
    const sequence = ++requestSequence.current;
    const abortController = new AbortController();
    if (!flowCanonicalName || !projectId) {
      setNodes([]);
      setError(null);
      setLoading(false);
      return () => abortController.abort();
    }
    setLoading(true);
    setError(null);
    void fetchExternalGatePreflight(projectId, flowCanonicalName, abortController.signal)
      .then((response) => {
        if (abortController.signal.aborted || sequence !== requestSequence.current) return;
        setNodes(Array.isArray(response) ? response : []);
      })
      .catch((reason: unknown) => {
        if (abortController.signal.aborted || sequence !== requestSequence.current) return;
        setNodes([]);
        setError(reason);
      })
      .finally(() => {
        if (!abortController.signal.aborted && sequence === requestSequence.current) {
          setLoading(false);
        }
      });
    return () => abortController.abort();
  }, [projectId, flowCanonicalName, reloadKey]);

  return {
    nodes,
    loading,
    error,
    launchable: nodes.every((node) => node.status !== 'missing'),
    retry,
  };
}
