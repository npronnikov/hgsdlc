import { useEffect, useState } from 'react';
import { loadRunGates } from '../api/gateApi';
import type { Gate } from '../model/types';

export function useGateClarificationHistory(runId: string, executionId: string, revision?: unknown, active = true) {
  const [gates, setGates] = useState<Gate[] | null>(null);
  const [error, setError] = useState<Error | null>(null);
  useEffect(() => {
    if (!active) return;
    const controller = new AbortController();
    void loadRunGates(runId, controller.signal).then((items) => {
      if (controller.signal.aborted) return;
      setGates(items.filter((gate) => gate.can_open !== false && gate.gate_kind === 'ai_clarification' && gate.node_execution_id === executionId));
      setError(null);
    }).catch((cause) => {
      if (!controller.signal.aborted) setError(cause as Error);
    });
    return () => controller.abort();
  }, [runId, executionId, revision, active]);

  return { gates, error };
}
