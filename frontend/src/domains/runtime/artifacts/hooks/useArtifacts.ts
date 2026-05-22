/**
 * Тонкие обёрточные хуки для UI: единственный слой, через который страницы
 * Artifacts/DeltaSummary общаются с api/artifactsApi. Машинная граница ui→api
 * (05-decision.md §5.6): UI не импортирует api-модуль напрямую.
 *
 * Контракт сохранён дословно из v1 (frontend/src/pages/Artifacts.jsx и
 * DeltaSummary.jsx): внутри useEffect, try/catch → message.errorFrom.
 */

import { useEffect, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { message } from '@shared/index';
import { loadArtifacts, type Artifact } from '../api';

export interface UseArtifactsResult {
  artifacts: Artifact[];
  loading: boolean;
}

export function useArtifacts(runId: string | null): UseArtifactsResult {
  const { t } = useTranslation();
  const [artifacts, setArtifacts] = useState<Artifact[]>([]);
  const [loading, setLoading] = useState(false);

  useEffect(() => {
    const load = async (): Promise<void> => {
      if (!runId) {
        return;
      }
      setLoading(true);
      try {
        const data = await loadArtifacts(runId);
        setArtifacts(data || []);
      } catch (err) {
        message.errorFrom(err, t('inbox.loadArtifactsFailed'));
      } finally {
        setLoading(false);
      }
    };
    void load();
  }, [runId, t]);

  return { artifacts, loading };
}
