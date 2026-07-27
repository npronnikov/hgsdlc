/**
 * Загрузка run / artifacts / nodes для DeltaSummary. Тонкая обёртка над api/
 * artifactsApi.ts — единственный путь из UI к сети (машинная граница ui→api).
 *
 * Контракт сохранён дословно из v1 (frontend/src/pages/DeltaSummary.jsx):
 * Promise.all + try/catch → message.errorFrom.
 */

import { useEffect, useState } from 'react';
import { message } from '@shared/index';
import { loadArtifacts, loadRun, loadRunNodes, type Artifact, type DeltaRun, type RunNode } from '../api';

export interface UseDeltaSummaryResult {
  run: DeltaRun | null;
  artifacts: Artifact[];
  nodes: RunNode[];
  loading: boolean;
}

export function useDeltaSummary(runId: string | null): UseDeltaSummaryResult {
  const [run, setRun] = useState<DeltaRun | null>(null);
  const [artifacts, setArtifacts] = useState<Artifact[]>([]);
  const [nodes, setNodes] = useState<RunNode[]>([]);
  const [loading, setLoading] = useState(false);

  useEffect(() => {
    const load = async (): Promise<void> => {
      if (!runId) {
        return;
      }
      setLoading(true);
      try {
        const [runData, artifactData, nodeData] = await Promise.all([
          loadRun(runId),
          loadArtifacts(runId),
          loadRunNodes(runId),
        ]);
        setRun(runData);
        setArtifacts(artifactData || []);
        setNodes(nodeData || []);
      } catch (err) {
        message.errorFrom(err, 'Failed to load delta summary');
      } finally {
        setLoading(false);
      }
    };
    void load();
  }, [runId]);

  return { run, artifacts, nodes, loading };
}
