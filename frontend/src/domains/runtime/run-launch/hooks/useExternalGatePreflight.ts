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
  resolvedFor: string | null;
  resolvedRevision?: number;
  /** false, пока есть узлы в статусе missing (ран стартовать нельзя) */
  launchable: boolean;
  retry: () => void;
}

export function useExternalGatePreflight(
  projectId: string | null,
  flowCanonicalName: string | null,
  debugMode = false,
  flowRevision?: number,
): UseExternalGatePreflightResult {
  const [nodes, setNodes] = useState<ExternalGatePreflightNode[]>([]);
  const [loading, setLoading] = useState(false);
  const [error, setError] = useState<unknown>(null);
  const [resolvedFor, setResolvedFor] = useState<string | null>(null);
  const [resolvedRevision, setResolvedRevision] = useState<number | undefined>();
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
      setResolvedFor(null);
      setResolvedRevision(undefined);
      return () => abortController.abort();
    }
    setLoading(true);
    setError(null);
    setResolvedFor(null);
    setResolvedRevision(undefined);
    void fetchExternalGatePreflight(projectId, flowCanonicalName, abortController.signal, debugMode)
      .then((response) => {
        if (abortController.signal.aborted || sequence !== requestSequence.current) return;
        setNodes(Array.isArray(response) ? response : []);
        setResolvedFor(`${projectId}\u0000${flowCanonicalName}`);
        setResolvedRevision(flowRevision);
      })
      .catch((reason: unknown) => {
        if (abortController.signal.aborted || sequence !== requestSequence.current) return;
        setNodes([]);
        setError(reason);
        setResolvedFor(null);
        setResolvedRevision(undefined);
      })
      .finally(() => {
        if (!abortController.signal.aborted && sequence === requestSequence.current) {
          setLoading(false);
        }
      });
    return () => abortController.abort();
  }, [projectId, flowCanonicalName, reloadKey, debugMode, flowRevision]);

  return {
    nodes,
    loading,
    error,
    resolvedFor,
    resolvedRevision,
    launchable: nodes.every((node) => node.status !== 'missing'),
    retry,
  };
}
