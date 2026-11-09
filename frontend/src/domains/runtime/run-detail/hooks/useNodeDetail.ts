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

import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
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

interface ArtifactLoad<T> {
  key: string | null;
  value: T;
  loading: boolean;
  error: string;
}

const EMPTY_ARTIFACTS: NodeArtifact[] = [];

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
  const executionStatusRef = useRef(nodeExecution?.status);
  executionStatusRef.current = nodeExecution?.status;

  // Artifacts state.
  const [artifactList, setArtifactList] = useState<ArtifactLoad<NodeArtifact[]>>({
    key: null, value: EMPTY_ARTIFACTS, loading: false, error: '',
  });
  const [artifactSelection, setArtifactSelection] = useState({ context: null as string | null, key: '' });
  const [artifactContent, setArtifactContent] = useState<ArtifactLoad<string>>({
    key: null, value: '', loading: false, error: '',
  });

  // Derived nodeModel fields.
  const producedArtifacts = useMemo(
    () => nodeModel?.data?.producedArtifacts || nodeModel?.producedArtifacts || [],
    [nodeModel?.data?.producedArtifacts, nodeModel?.producedArtifacts],
  );
  const selectedNodeId = String(nodeModel?.id || '').trim();
  const artifactContext = isArtifactsTabEligibleNode && runId && selectedNodeId && producedArtifacts.length > 0
    ? JSON.stringify([runId, selectedNodeId])
    : null;
  // Hide the previous context immediately, before effects start its replacement request.
  const nodeArtifacts = artifactList.key === artifactContext ? artifactList.value : EMPTY_ARTIFACTS;
  const artifactsLoading = artifactContext !== null && (artifactList.key !== artifactContext || artifactList.loading);
  const artifactsError = artifactList.key === artifactContext ? artifactList.error : '';
  const selectedProducedArtifactKey = artifactSelection.context === artifactContext ? artifactSelection.key : '';
  const setSelectedProducedArtifactKey = useCallback((key: string) => {
    setArtifactSelection({ context: artifactContext, key });
  }, [artifactContext]);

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
    let retryTimer: ReturnType<typeof setTimeout> | null = null;
    const targetRunId = runId;
    const targetExecutionId = nodeExecution?.node_execution_id;
    const loadAiExecutionDetails = async (): Promise<void> => {
      if (!targetRunId || !targetExecutionId) return;
      let retryScheduled = false;
      try {
        const data = await fetchAiExecutionDetails(targetRunId, String(targetExecutionId));
        if (cancelled) {
          return;
        }
        // The execution row can become visible before prompt_package_built is committed.
        if (!data.renderedPrompt && ['created', 'running'].includes(executionStatusRef.current || '')) {
          retryScheduled = true;
          retryTimer = setTimeout(() => {
            retryTimer = null;
            void loadAiExecutionDetails();
          }, 2000);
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
        if (!cancelled && !retryScheduled) {
          setPromptLoading(false);
          setSkillsLoading(false);
        }
      }
    };

    setRenderedPrompt('');
    setPromptError('');
    setExecutionSkillRefs([]);
    setExecutionSubagentRefs([]);
    setSkillContents([]);
    setSkillsError('');
    setSkillsLoading(false);
    if (isAiNode && targetRunId && targetExecutionId) {
      setPromptLoading(true);
      void loadAiExecutionDetails();
    } else {
      setPromptLoading(false);
    }
    return () => {
      cancelled = true;
      if (retryTimer !== null) clearTimeout(retryTimer);
    };
  }, [isAiNode, nodeExecution?.node_execution_id, runId, t]);

  // Load node artifacts (only for artifacts-eligible nodes with producedArtifacts).
  useEffect(() => {
    let cancelled = false;
    const loadNodeArtifacts = async (): Promise<void> => {
      if (!artifactContext || !runId) {
        setArtifactList({ key: null, value: EMPTY_ARTIFACTS, loading: false, error: '' });
        return;
      }
      // An execution update refreshes the same node without clearing its selection or known data.
      setArtifactList((previous) => ({
        key: artifactContext,
        value: previous.key === artifactContext ? previous.value : EMPTY_ARTIFACTS,
        loading: true,
        error: '',
      }));
      try {
        const list = await fetchNodeArtifacts(runId);
        if (cancelled) {
          return;
        }
        const filtered = (Array.isArray(list) ? list : []).filter(
          (artifact) => artifact?.node_id === selectedNodeId,
        );
        setArtifactList({ key: artifactContext, value: filtered, loading: false, error: '' });
      } catch (err) {
        if (!cancelled) {
          setArtifactList((previous) => ({
            ...previous,
            loading: false,
            error: (err as Error)?.message || t('runInfo.failedToLoadArtifacts'),
          }));
        }
      }
    };
    loadNodeArtifacts();
    return () => {
      cancelled = true;
    };
  }, [artifactContext, producedArtifacts.length, runId, selectedNodeId, nodeExecution?.node_execution_id, nodeExecution?.status, t]);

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
  }, [producedArtifactRows, selectedProducedArtifactKey, setSelectedProducedArtifactKey]);

  const selectedProducedArtifactRow = useMemo<ProducedArtifactRow | null>(
    () => producedArtifactRows.find((row) => row.key === selectedProducedArtifactKey) || null,
    [producedArtifactRows, selectedProducedArtifactKey],
  );
  const artifactVersionId = selectedProducedArtifactRow?.artifact?.artifact_version_id;
  const artifactVersionNo = selectedProducedArtifactRow?.artifact?.version_no;
  // Backend updates a version in place: its ID can stay the same while version_no changes.
  const contentKey = artifactContext && artifactVersionId
    ? JSON.stringify([artifactContext, artifactVersionId, artifactVersionNo])
    : null;
  const selectedArtifactContent = artifactContent.key === contentKey ? artifactContent.value : '';
  const artifactContentLoading = contentKey !== null && (artifactContent.key !== contentKey || artifactContent.loading);
  const artifactContentError = artifactContent.key === contentKey ? artifactContent.error : '';

  // Load content for the selected produced artifact.
  useEffect(() => {
    let cancelled = false;
    const loadArtifactContent = async (): Promise<void> => {
      if (!runId || !contentKey || !artifactVersionId) {
        setArtifactContent({ key: null, value: '', loading: false, error: '' });
        return;
      }
      setArtifactContent({ key: contentKey, value: '', loading: true, error: '' });
      try {
        const content = await fetchArtifactContent(runId, String(artifactVersionId));
        if (cancelled) {
          return;
        }
        setArtifactContent({ key: contentKey, value: content, loading: false, error: '' });
      } catch (err) {
        if (!cancelled) {
          setArtifactContent({
            key: contentKey, value: '', loading: false,
            error: (err as Error)?.message || t('runInfo.failedToLoadArtifactContent'),
          });
        }
      }
    };
    loadArtifactContent();
    return () => {
      cancelled = true;
    };
  }, [runId, contentKey, artifactVersionId, t]);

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
