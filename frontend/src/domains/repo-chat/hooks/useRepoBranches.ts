import { useEffect, useState } from 'react';
import { fetchRepoChatBranches } from '../api';

export interface UseRepoBranchesResult {
  branches: string[];
  defaultBranch: string | null;
  loading: boolean;
}

const EMPTY: UseRepoBranchesResult = { branches: [], defaultBranch: null, loading: false };

/** Ветки репозитория выбранного проекта; при ошибке — пусто (ветку можно ввести вручную). */
export function useRepoBranches(projectId: string | undefined, alias: string | undefined): UseRepoBranchesResult {
  const [state, setState] = useState<UseRepoBranchesResult>(EMPTY);

  useEffect(() => {
    if (!projectId || !alias) {
      setState(EMPTY);
      return undefined;
    }
    let cancelled = false;
    setState({ ...EMPTY, loading: true });
    fetchRepoChatBranches(projectId, alias)
      .then((data) => {
        if (!cancelled) {
          setState({
            branches: Array.isArray(data?.branches) ? data.branches : [],
            defaultBranch: data?.default_branch ?? null,
            loading: false,
          });
        }
      })
      .catch(() => {
        if (!cancelled) setState(EMPTY);
      });
    return () => {
      cancelled = true;
    };
  }, [projectId, alias]);

  return state;
}
