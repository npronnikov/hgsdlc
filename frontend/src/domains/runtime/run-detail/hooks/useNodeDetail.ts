/**
 * useNodeDetail — хук-композитор состояния NodeDetailPanel. Сюда вынесены все
 * useState/useEffect/apiRequest из v1 (frontend/src/components/run/NodeDetailPanel.jsx):
 *   - загрузка rendered prompt + skill refs (AI nodes)
 *   - ленивая загрузка skill contents по refs
 *   - загрузка списка node-artifacts и матчинг с producedArtifacts
 *   - загрузка содержимого выбранного produced-artifact
 *
 * Машиная граница: хук ВЫЗЫВАЕТ только api/runDetailApi, НЕ делает apiRequest напрямую.
 */

import { useEffect, useMemo, useState } from 'react';
import { useTranslation } from 'react-i18next';
import {
  fetchAiExecutionDetails,
  fetchArtifactContent,
  fetchNodeArtifacts,
  loadSkillContent,
} from '../api';
import {
  buildProducedArtifactRows,
  makeErroredSkill,
  parseCanonicalSkillRef,
  type ExecutionContextRow,
  type LoadedSkill,
  type NodeArtifact,
  type NodeExecutionLike,
  type NodeModelLike,
  type ProducedArtifactRow,
} from '../model';

export interface UseNodeDetailArgs {
  nodeModel: NodeModelLike | null | undefined;
  nodeExecution: NodeExecutionLike | null | undefined;
  runId: string | null | undefined;
  isAiNode: boolean;
  isArtifactsTabEligibleNode: boolean;
}

export interface UseNodeDetailResult {
  // AI execution details:
  renderedPrompt: string;
  promptLoading: boolean;
  promptError: string;
  executionSkillRefs: string[];
  executionSubagentRefs: string[];
  skillContents: LoadedSkill[];
  skillsLoading: boolean;
  skillsError: string;
  // Artifacts:
  nodeArtifacts: NodeArtifact[];
  artifactsLoading: boolean;
  artifactsError: string;
  producedArtifactRows: ProducedArtifactRow[];
  selectedProducedArtifactKey: string;
  setSelectedProducedArtifactKey: (key: string) => void;
  selectedProducedArtifactRow: ProducedArtifactRow | null;
  selectedArtifactContent: string;
  artifactContentLoading: boolean;
  artifactContentError: string;
  // Execution context rows:
  executionContextRows: ExecutionContextRow[];
}

export function useNodeDetail({
  nodeModel,
  nodeExecution,
  runId,
  isAiNode,
  isArtifactsTabEligibleNode,
}: UseNodeDetailArgs): UseNodeDetailResult {
  const { t } = useTranslation();
  // AI execution details state.
  const [renderedPrompt, setRenderedPrompt] = useState('');
  const [promptLoading, setPromptLoading] = useState(false);
  const [promptError, setPromptError] = useState('');
  const [executionSkillRefs, setExecutionSkillRefs] = useState<string[]>([]);
  const [executionSubagentRefs, setExecutionSubagentRefs] = useState<string[]>([]);
  const [skillContents, setSkillContents] = useState<LoadedSkill[]>([]);
  const [skillsLoading, setSkillsLoading] = useState(false);
  const [skillsError, setSkillsError] = useState('');

  // Artifacts state.
  const [nodeArtifacts, setNodeArtifacts] = useState<NodeArtifact[]>([]);
  const [artifactsLoading, setArtifactsLoading] = useState(false);
  const [artifactsError, setArtifactsError] = useState('');
  const [selectedProducedArtifactKey, setSelectedProducedArtifactKey] = useState('');
  const [selectedArtifactContent, setSelectedArtifactContent] = useState('');
  const [artifactContentLoading, setArtifactContentLoading] = useState(false);
  const [artifactContentError, setArtifactContentError] = useState('');

  // Derived nodeModel fields.
  const producedArtifacts = useMemo(
    () => nodeModel?.data?.producedArtifacts || nodeModel?.producedArtifacts || [],
    [nodeModel?.data?.producedArtifacts, nodeModel?.producedArtifacts],
  );
  const selectedNodeId = String(nodeModel?.id || '').trim();

  const executionContextRows = useMemo<ExecutionContextRow[]>(() => {
    const executionContext = nodeModel?.data?.executionContext || nodeModel?.executionContext || [];
    if (!Array.isArray(executionContext)) {
      return [];
    }
    return executionContext.map((entry, index) => {
      const normalized = (entry && typeof entry === 'object' && !Array.isArray(entry))
        ? entry
        : { value: entry };
      return {
        key: `execution-context-${index}`,
        index: index + 1,
        type: String(normalized.type ?? (entry === null ? 'null' : typeof entry)),
        path: normalized.path,
        scope: normalized.scope,
        sourceNodeId: normalized.node_id ?? normalized.nodeId ?? normalized.source_node_id ?? normalized.sourceNodeId,
        required: normalized.required,
        transferMode: normalized.transfer_mode ?? normalized.transferMode,
        raw: normalized,
      };
    });
  }, [nodeModel?.data?.executionContext, nodeModel?.executionContext]);

  // Load AI execution details (rendered prompt + skill refs) + skill contents.
  useEffect(() => {
    let cancelled = false;

    const loadAiExecutionDetails = async (): Promise<void> => {
      setRenderedPrompt('');
      setPromptError('');
      setExecutionSkillRefs([]);
      setExecutionSubagentRefs([]);
      setSkillContents([]);
      setSkillsError('');
      setSkillsLoading(false);
      if (!isAiNode || !runId || !nodeExecution?.node_execution_id) {
        return;
      }
      setPromptLoading(true);
      try {
        const data = await fetchAiExecutionDetails(runId, String(nodeExecution.node_execution_id));
        if (cancelled) {
          return;
        }
        setRenderedPrompt(data.renderedPrompt);
        setExecutionSkillRefs(data.skillRefs);
        setExecutionSubagentRefs(data.subagentRefs);

        if (data.skillRefs.length === 0) {
          return;
        }

        setSkillsLoading(true);
        const loadedSkills = await Promise.all(
          data.skillRefs.map(async (skillRef): Promise<LoadedSkill> => {
            const parsed = parseCanonicalSkillRef(skillRef);
            if (!parsed) {
              return makeErroredSkill(skillRef, t('runInfo.invalidSkillRef', { ref: skillRef }));
            }
            return loadSkillContent(parsed);
          }),
        );
        if (!cancelled) {
          setSkillContents(loadedSkills);
        }
      } catch (err) {
        if (!cancelled) {
          setPromptError((err as Error)?.message || t('runInfo.failedToLoadPrompt'));
          setSkillsError((err as Error)?.message || t('runInfo.failedToLoadSkills'));
        }
      } finally {
        if (!cancelled) {
          setPromptLoading(false);
          setSkillsLoading(false);
        }
      }
    };

    loadAiExecutionDetails();
    return () => {
      cancelled = true;
    };
  }, [isAiNode, nodeExecution?.node_execution_id, runId, t]);

  // Load node artifacts (only for artifacts-eligible nodes with producedArtifacts).
  useEffect(() => {
    let cancelled = false;
    const loadNodeArtifacts = async (): Promise<void> => {
      setNodeArtifacts([]);
      setArtifactsError('');
      setSelectedProducedArtifactKey('');
      setSelectedArtifactContent('');
      setArtifactContentError('');
      setArtifactContentLoading(false);
      if (!isArtifactsTabEligibleNode || !runId || !selectedNodeId || producedArtifacts.length === 0) {
        setArtifactsLoading(false);
        return;
      }
      setArtifactsLoading(true);
      try {
        const list = await fetchNodeArtifacts(runId);
        if (cancelled) {
          return;
        }
        const filtered = (Array.isArray(list) ? list : []).filter(
          (artifact) => artifact?.node_id === selectedNodeId,
        );
        setNodeArtifacts(filtered);
      } catch (err) {
        if (!cancelled) {
          setArtifactsError((err as Error)?.message || t('runInfo.failedToLoadArtifacts'));
        }
      } finally {
        if (!cancelled) {
          setArtifactsLoading(false);
        }
      }
    };
    loadNodeArtifacts();
    return () => {
      cancelled = true;
    };
  }, [isArtifactsTabEligibleNode, producedArtifacts.length, runId, selectedNodeId, t]);

  const producedArtifactRows = useMemo(
    () => buildProducedArtifactRows(producedArtifacts, nodeArtifacts),
    [nodeArtifacts, producedArtifacts],
  );

  // Auto-select first produced artifact row.
  useEffect(() => {
    if (producedArtifactRows.length === 0) {
      setSelectedProducedArtifactKey('');
      return;
    }
    const hasCurrent = producedArtifactRows.some((row) => row.key === selectedProducedArtifactKey);
    if (hasCurrent) {
      return;
    }
    const firstWithArtifact = producedArtifactRows.find((row) => row.artifact);
    const fallback = firstWithArtifact || producedArtifactRows[0];
    if (!fallback) {
      return;
    }
    setSelectedProducedArtifactKey(fallback.key);
  }, [producedArtifactRows, selectedProducedArtifactKey]);

  const selectedProducedArtifactRow = useMemo<ProducedArtifactRow | null>(
    () => producedArtifactRows.find((row) => row.key === selectedProducedArtifactKey) || null,
    [producedArtifactRows, selectedProducedArtifactKey],
  );

  // Load content for the selected produced artifact.
  useEffect(() => {
    let cancelled = false;
    const loadArtifactContent = async (): Promise<void> => {
      setSelectedArtifactContent('');
      setArtifactContentError('');
      const artifactVersionId = selectedProducedArtifactRow?.artifact?.artifact_version_id;
      if (!runId || !artifactVersionId) {
        setArtifactContentLoading(false);
        return;
      }
      setArtifactContentLoading(true);
      try {
        const content = await fetchArtifactContent(runId, String(artifactVersionId));
        if (cancelled) {
          return;
        }
        setSelectedArtifactContent(content);
      } catch (err) {
        if (!cancelled) {
          setArtifactContentError((err as Error)?.message || t('runInfo.failedToLoadArtifactContent'));
        }
      } finally {
        if (!cancelled) {
          setArtifactContentLoading(false);
        }
      }
    };
    loadArtifactContent();
    return () => {
      cancelled = true;
    };
  }, [runId, selectedProducedArtifactRow?.artifact?.artifact_version_id, t]);

  return {
    renderedPrompt,
    promptLoading,
    promptError,
    executionSkillRefs,
    executionSubagentRefs,
    skillContents,
    skillsLoading,
    skillsError,
    nodeArtifacts,
    artifactsLoading,
    artifactsError,
    producedArtifactRows,
    selectedProducedArtifactKey,
    setSelectedProducedArtifactKey,
    selectedProducedArtifactRow,
    selectedArtifactContent,
    artifactContentLoading,
    artifactContentError,
    executionContextRows,
  };
}
