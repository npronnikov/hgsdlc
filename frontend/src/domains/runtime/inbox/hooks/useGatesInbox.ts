import { useCallback, useEffect, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { message } from '@shared/index';
import { fetchGatesInbox, fetchGatesInboxProjects, fetchGatesInboxRuns } from '../api';

/**
 * useGatesInbox — загрузка списка гейтов и обогащение project_name/run_status/
 * flow_canonical_name/instruction через параллельный фетч /runs и /projects.
 *
 * Машиная граница ui→api: единственное место, где GatesInboxPage касается сети.
 * Контракт 1:1 с frontend/src/pages/GatesInbox.jsx#load.
 */

/* eslint-disable @typescript-eslint/no-explicit-any */

function pickInstruction(gate: any): string {
  if (!gate?.payload || typeof gate.payload !== 'object') {
    return '—';
  }
  return gate.payload.user_instructions
    || gate.payload.instruction
    || gate.payload.comment
    || '—';
}

export interface UseGatesInboxResult {
  gates: any[];
  loading: boolean;
  reload: () => Promise<void>;
}

export function useGatesInbox(): UseGatesInboxResult {
  const { t } = useTranslation();
  const [gates, setGates] = useState<any[]>([]);
  const [loading, setLoading] = useState(false);

  const reload = useCallback(async (): Promise<void> => {
    setLoading(true);
    try {
      const [gatesResult, runsResult, projectsResult] = await Promise.allSettled([
        fetchGatesInbox(),
        fetchGatesInboxRuns(),
        fetchGatesInboxProjects(),
      ]);

      if (gatesResult.status !== 'fulfilled') {
        throw gatesResult.reason;
      }

      const runs = runsResult.status === 'fulfilled' ? (runsResult.value as any[] || []) : [];
      const projects = projectsResult.status === 'fulfilled' ? (projectsResult.value as any[] || []) : [];

      const projectNameById = new Map<string, string>(projects.map((item) => [item.id, item.name]));
      const runProjectByRunId = new Map<string, string>(runs.map((item) => [item.run_id, item.project_id]));
      const runByRunId = new Map<string, any>(runs.map((item) => [item.run_id, item]));

      const enriched = (gatesResult.value as any[] || []).map((gate) => {
        const projectId = runProjectByRunId.get(gate.run_id) || gate.project_id;
        const projectName = projectId ? projectNameById.get(projectId) : null;
        const run = runByRunId.get(gate.run_id);
        return {
          ...gate,
          project_name: projectName || '—',
          instruction: pickInstruction(gate),
          run_status: run?.status || null,
          flow_canonical_name: run?.flow_canonical_name || null,
        };
      });

      setGates(enriched);
    } catch (err) {
      message.errorFrom(err, t('inbox.loadInboxFailed'));
    } finally {
      setLoading(false);
    }
  }, [t]);

  useEffect(() => {
    void reload();
  }, [reload]);

  return { gates, loading, reload };
}
