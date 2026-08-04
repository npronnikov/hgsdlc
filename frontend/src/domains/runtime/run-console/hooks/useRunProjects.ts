import { useEffect, useState } from 'react';
import { fetchProjects } from '../api';

/**
 * useRunProjects — фоновая подгрузка проектов для projectNames-мапы в RunDetailView.
 * Машиная граница ui→api.
 */

/* eslint-disable @typescript-eslint/no-explicit-any */
export interface UseRunProjectsResult {
  projects: any[];
}

export function useRunProjects(): UseRunProjectsResult {
  const [projects, setProjects] = useState<any[]>([]);

  useEffect(() => {
    let cancelled = false;
    const loadProjects = async (): Promise<void> => {
      try {
        const projectsData = await fetchProjects();
        if (!cancelled) {
          setProjects((projectsData as any[]) || []);
        }
      } catch (_) {
        if (!cancelled) {
          setProjects([]);
        }
      }
    };
    void loadProjects();
    return () => {
      cancelled = true;
    };
  }, []);

  return { projects };
}
