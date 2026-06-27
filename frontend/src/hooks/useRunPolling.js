import { useCallback, useEffect, useRef, useState } from 'react';
import { apiRequest } from '../api/request.js';

const ACTIVE_STATUSES = ['created', 'running', 'waiting_gate', 'human_takeover', 'waiting_publish', 'publish_failed'];

export function useRunPolling(runId) {
  const [run, setRun] = useState(null);
  const [nodeExecutions, setNodeExecutions] = useState([]);
  const [gates, setGates] = useState([]);
  const [loading, setLoading] = useState(false);
  const [error, setError] = useState(null);
  const intervalRef = useRef(null);

  const load = useCallback(async () => {
    if (!runId) return;
    try {
      const [runData, nodesData, gatesData] = await Promise.all([
        apiRequest(`/runs/${runId}`),
        apiRequest(`/runs/${runId}/nodes`),
        apiRequest(`/runs/${runId}/gates`),
      ]);
      setRun(runData);
      setNodeExecutions(nodesData || []);
      setGates(gatesData || []);
      setError(null);
      return runData;
    } catch (err) {
      setError(err.message);
      return null;
    }
  }, [runId]);

  const refresh = useCallback(async () => {
    setLoading(true);
    try {
      await load();
    } finally {
      setLoading(false);
    }
  }, [load]);

  useEffect(() => {
    if (!runId) return;

    let cancelled = false;

    const tick = async () => {
      const runData = await load();
      if (cancelled) return;
      const isActive = runData && ACTIVE_STATUSES.includes(runData.status);
      const delay = isActive ? 2000 : 10000;
      if (intervalRef.current) clearTimeout(intervalRef.current);
      intervalRef.current = setTimeout(tick, delay);
    };

    setLoading(true);
    tick().finally(() => {
      if (!cancelled) setLoading(false);
    });

    return () => {
      cancelled = true;
      if (intervalRef.current) clearTimeout(intervalRef.current);
    };
  }, [runId, load]);

  const isActive = run ? ACTIVE_STATUSES.includes(run.status) : false;

  return { run, nodeExecutions, gates, isActive, loading, error, refresh };
}
