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

import { RunEventSessionContext } from '@shared/auth/RunEventSessionContext';
import { useCallback, useContext, useEffect, useLayoutEffect, useMemo, useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { useRunSectionRefresh } from '@shared/lib/useRunSectionRefresh';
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
  panelVisible?: boolean;
  promptVisible?: boolean;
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
  panelVisible = true,
  promptVisible = true,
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
  const promptRead = useRef(false);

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
  const session = useContext(RunEventSessionContext);
  const artifactContext = isArtifactsTabEligibleNode && runId && selectedNodeId && producedArtifacts.length > 0
    ? JSON.stringify([session, runId, selectedNodeId])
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

  const targetExecutionId = nodeExecution?.node_execution_id;
  const promptKey = JSON.stringify([runId, targetExecutionId, isAiNode]);
  const promptEnabled = promptVisible && isAiNode && Boolean(runId && targetExecutionId);
  const waitingForPrompt = ['created', 'running'].includes(nodeExecution?.status || '');
  const clearPrompt = useCallback(() => {
    promptRead.current = false;
    setRenderedPrompt('');
    setPromptError('');
    setExecutionSkillRefs([]);
    setExecutionSubagentRefs([]);
    setSkillContents([]);
    setSkillsError('');
    setSkillsLoading(false);
    setPromptLoading(false);
  }, []);

  useLayoutEffect(() => {
    clearPrompt();
  }, [promptKey, promptVisible, clearPrompt]);

  // The execution row may precede the committed prompt. Wait on the audit section,
  // polling only while the attempt is active and the prompt has not appeared.
  useRunSectionRefresh(async (signal) => {
    if (!runId || !targetExecutionId || promptRead.current) return;
    setPromptLoading(true);
    let waiting = false;
    try {
      const data = await fetchAiExecutionDetails(runId, String(targetExecutionId), signal);
      if (signal.aborted) return;
      waiting = !data.renderedPrompt && ['created', 'running'].includes(executionStatusRef.current || '');
      if (waiting) return;
      setRenderedPrompt(data.renderedPrompt);
      setExecutionSkillRefs(data.skillRefs);
      setExecutionSubagentRefs(data.subagentRefs);
      setPromptError('');
      setSkillsError('');

      if (data.skillRefs.length) {
        setSkillsLoading(true);
        const loadedSkills = await Promise.all(data.skillRefs.map(async (skillRef): Promise<LoadedSkill> => {
          const parsed = parseCanonicalSkillRef(skillRef);
          if (!parsed) return makeErroredSkill(skillRef, t('runInfo.invalidSkillRef', { ref: skillRef }));
          return loadSkillContent(parsed, signal);
        }));
        if (signal.aborted) return;
        setSkillContents(loadedSkills);
      }
      promptRead.current = Boolean(data.renderedPrompt);
    } catch (err) {
      if (!signal.aborted) {
        setPromptError((err as Error)?.message || t('runInfo.failedToLoadPrompt'));
        setSkillsError((err as Error)?.message || t('runInfo.failedToLoadSkills'));
        throw err;
      }
    } finally {
      if (!signal.aborted && !waiting) {
        setPromptLoading(false);
        setSkillsLoading(false);
      }
    }
  }, {
    runId, section: 'audit', resourceKey: JSON.stringify([promptKey, waitingForPrompt]),
    enabled: promptEnabled, repeat: waitingForPrompt && !renderedPrompt, intervalMs: 5000,
    onInvalidate: clearPrompt,
  });

  // Load node artifacts (only for artifacts-eligible nodes with producedArtifacts).
  useEffect(() => {
    if (!panelVisible) return;
    const controller = new AbortController();
    const loadNodeArtifacts = async (): Promise<void> => {
      if (!artifactContext || !runId) {
        setArtifactList({ key: null, value: EMPTY_ARTIFACTS, loading: false, error: '' });
        return;
      }
      // An execution update refreshes the same node without clearing its selection or known data.
      setArtifactList((previous) => ({
        key: artifactContext,
        value: previous.key === artifactContext ? previous.value : EMPTY_ARTIFACTS,
        loading: previous.key !== artifactContext || previous.value.length === 0,
        error: '',
      }));
      try {
        const list = await fetchNodeArtifacts(runId, controller.signal);
        if (controller.signal.aborted) {
          return;
        }
        const filtered = (Array.isArray(list) ? list : []).filter(
          (artifact) => artifact?.node_id === selectedNodeId,
        );
        setArtifactList({ key: artifactContext, value: filtered, loading: false, error: '' });
      } catch (err) {
        if (!controller.signal.aborted) {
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
      controller.abort();
    };
  }, [panelVisible, artifactContext, producedArtifacts.length, runId, selectedNodeId, nodeExecution?.node_execution_id, nodeExecution?.status, t]);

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
    if (!panelVisible) return;
    const controller = new AbortController();
    const loadArtifactContent = async (): Promise<void> => {
      if (!runId || !contentKey || !artifactVersionId) {
        setArtifactContent({ key: null, value: '', loading: false, error: '' });
        return;
      }
      setArtifactContent(previous => previous.key === contentKey && !previous.error ? previous :
        { key: contentKey, value: '', loading: true, error: '' });
      try {
        const content = await fetchArtifactContent(runId, String(artifactVersionId), controller.signal);
        if (controller.signal.aborted) {
          return;
        }
        setArtifactContent({ key: contentKey, value: content, loading: false, error: '' });
      } catch (err) {
        if (!controller.signal.aborted) {
          setArtifactContent({
            key: contentKey, value: '', loading: false,
            error: (err as Error)?.message || t('runInfo.failedToLoadArtifactContent'),
          });
        }
      }
    };
    loadArtifactContent();
    return () => {
      controller.abort();
    };
  }, [panelVisible, runId, contentKey, artifactVersionId, t]);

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
