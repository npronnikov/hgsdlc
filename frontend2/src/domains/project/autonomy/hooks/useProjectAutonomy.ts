/**
 * useProjectAutonomy — state hook для AutonomyPage.
 * Загружает снимок `/projects/:projectId/autonomy?period=...`.
 */

import { useCallback, useEffect, useState } from 'react';
import { message } from '@shared/index';
import { getProjectAutonomy } from '../api';
import type { AutonomySnapshot } from '../model';

export interface UseProjectAutonomyResult {
  data: AutonomySnapshot | null;
  loading: boolean;
  error: string;
  reload: () => void;
}

export function useProjectAutonomy(
  projectId: string | undefined,
  period: string,
): UseProjectAutonomyResult {
  const [data, setData] = useState<AutonomySnapshot | null>(null);
  const [loading, setLoading] = useState(false);
  const [error, setError] = useState('');
  const [reloadToken, setReloadToken] = useState(0);

  const reload = useCallback(() => setReloadToken((n) => n + 1), []);

  useEffect(() => {
    if (!projectId) {
      return undefined;
    }
    let active = true;
    const load = async () => {
      setLoading(true);
      setError('');
      try {
        const response = await getProjectAutonomy(projectId, period);
        if (!active) {
          return;
        }
        setData(response);
      } catch (err) {
        if (!active) {
          return;
        }
        const text = err instanceof Error ? err.message : 'Failed to load autonomy analytics';
        setError(text);
        message.errorFrom(err instanceof Error ? err : new Error(String(err)), 'Failed to load autonomy analytics');
      } finally {
        if (active) {
          setLoading(false);
        }
      }
    };
    void load();
    return () => {
      active = false;
    };
  }, [projectId, period, reloadToken]);

  return { data, loading, error, reload };
}
