import { useCallback, useEffect, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { message } from '@shared/index';
import { fetchProjects, fetchRuns } from '../api';

/**
 * useRunList — загрузка списка прогонов и проектов для RunListView.
 * Машиная граница ui→api: единственное место, где RunListView касается сети.
 */

/* eslint-disable @typescript-eslint/no-explicit-any */
export interface UseRunListResult {
  runs: any[];
  projects: any[];
  loading: boolean;
  reload: () => Promise<void>;
}

export function useRunList(): UseRunListResult {
  const { t } = useTranslation();
  const [runs, setRuns] = useState<any[]>([]);
  const [projects, setProjects] = useState<any[]>([]);
  const [loading, setLoading] = useState(false);

  const reload = useCallback(async (): Promise<void> => {
    setLoading(true);
    try {
      const [runsData, projectsData] = await Promise.all([
        fetchRuns(200),
        fetchProjects(),
      ]);
      setRuns((runsData as any[]) || []);
      setProjects((projectsData as any[]) || []);
    } catch (err) {
      message.errorFrom(err, t('runConsole.loadRunsFailed'));
    } finally {
      setLoading(false);
    }
  }, [t]);

  useEffect(() => {
    void reload();
  }, [reload]);

  return { runs, projects, loading, reload };
}
