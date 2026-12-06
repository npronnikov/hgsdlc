import { useEffect, useState } from 'react';
import { fetchChatProjects, fetchRepoChatModels } from '../api';
import type { RepoChatModel, RepoChatProject } from '../model';

export interface UseChatStartDataResult {
  projects: RepoChatProject[];
  models: RepoChatModel[];
  defaultModelId: string | null;
  loading: boolean;
}

/** Активные проекты с репозиториями и каталог моделей агента для стартового окна и композера. */
export function useChatStartData(): UseChatStartDataResult {
  const [projects, setProjects] = useState<RepoChatProject[]>([]);
  const [models, setModels] = useState<RepoChatModel[]>([]);
  const [defaultModelId, setDefaultModelId] = useState<string | null>(null);
  const [loading, setLoading] = useState(true);

  useEffect(() => {
    let active = true;
    Promise.all([
      fetchChatProjects().catch(() => [] as RepoChatProject[]),
      fetchRepoChatModels().catch(() => null),
    ]).then(([projectData, modelData]) => {
      if (!active) return;
      setProjects((projectData ?? []).filter((project) =>
        String(project.status ?? 'active').toLowerCase() === 'active'
        && (project.repositories ?? []).length > 0));
      setModels(modelData?.models ?? []);
      setDefaultModelId(modelData?.current_model_id ?? null);
      setLoading(false);
    });
    return () => {
      active = false;
    };
  }, []);

  return { projects, models, defaultModelId, loading };
}
