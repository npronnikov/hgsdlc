import { useCallback, useEffect, useState } from 'react';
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
      message.errorFrom(err, 'Failed to load latest runs');
    } finally {
      setLoading(false);
    }
  }, []);

  useEffect(() => {
    void reload();
  }, [reload]);

  return { runs, projects, loading, reload };
}
