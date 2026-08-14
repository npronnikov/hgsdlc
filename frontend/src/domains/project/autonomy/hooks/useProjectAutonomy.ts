/**
 * useProjectAutonomy — state hook для AutonomyPage.
 * Загружает снимок `/projects/:projectId/autonomy?period=...`.
 */

import { useCallback, useEffect, useState } from 'react';
import { useTranslation } from 'react-i18next';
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
  const { t } = useTranslation();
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
        const text = err instanceof Error ? err.message : t('autonomy.failedLoadAnalytics');
        setError(text);
        message.errorFrom(err instanceof Error ? err : new Error(String(err)), t('autonomy.failedLoadAnalytics'));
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
  }, [projectId, period, reloadToken, t]);

  return { data, loading, error, reload };
}
