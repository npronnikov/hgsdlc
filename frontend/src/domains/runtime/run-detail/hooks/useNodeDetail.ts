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

import { useCallback, useEffect, useLayoutEffect, useMemo, useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { useRunSectionRefresh } from '@shared/lib/useRunSectionRefresh';
import {
  fetchAiExecutionDetails,
  downloadGateArtifact,
  type GateArtifactRequest,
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
  type RunLike,
} from '../model';

export interface UseNodeDetailArgs {
  nodeModel: NodeModelLike | null | undefined;
  nodeExecution: NodeExecutionLike | null | undefined;
  runId: string | null | undefined;
  isAiNode: boolean;
  isArtifactsTabEligibleNode: boolean;
  promptVisible?: boolean;
  currentGate?: RunLike['current_gate'] & {
    status?: string;
    resource_version?: string | number;
    closed_at?: string | null;
  } | null;
  onRunUpdated?: () => void | Promise<void>;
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
  canDownloadArtifact: boolean;
  artifactDownloadBusy: boolean;
  artifactDownloadError: string;
  downloadSelectedArtifact: () => Promise<void>;
  cancelArtifactDownload: () => void;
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

const OPEN_GATE_STATES = new Set([
  'awaiting_input', 'awaiting_assignee_decision', 'review_in_progress', 'awaiting_final_assignee_decision',
  'takeover_in_progress', 'failed_validation',
]);

function downloadableFile(
  gate: UseNodeDetailArgs['currentGate'],
  producerId: string | undefined,
  versionId: unknown,
): GateArtifactRequest | null {
  if (!gate?.gate_id || !producerId || !versionId || gate.closed_at || !gate.status
      || !OPEN_GATE_STATES.has(gate.status.toLowerCase())) return null;
  const version = Number(gate.resource_version);
  if (!Number.isSafeInteger(version) || version < 0 || gate.resource_version == null) return null;
  const entries: unknown = gate.payload?.downloadable_artifacts;
  if (!Array.isArray(entries)) return null;
  const file = entries.find((item) => item?.artifact_version_id === versionId && item.node_execution_id === producerId);
  if (!file || !Number.isSafeInteger(file.size_bytes) || file.size_bytes < 0 || typeof file.filename !== 'string') return null;
  return {
    gateId: gate.gate_id,
    gateVersion: version,
    artifactVersionId: file.artifact_version_id,
    filename: file.filename,
    sizeBytes: file.size_bytes,
  };
}

function useArtifactDownload(
  file: GateArtifactRequest | null,
  context: string | null,
  onRunUpdated: UseNodeDetailArgs['onRunUpdated'],
) {
  const { t } = useTranslation();
  const active = useRef<AbortController | null>(null);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState('');
  const [reselect, setReselect] = useState(false);
  const { gateId, gateVersion, artifactVersionId } = file ?? {};

  useLayoutEffect(() => {
    setBusy(false);
    setError('');
    return () => {
      active.current?.abort();
      active.current = null;
    };
  }, [context, gateId, gateVersion, artifactVersionId]);

  const downloadSelectedArtifact = async (): Promise<void> => {
    if (!file || active.current || reselect) return;
    const controller = new AbortController();
    active.current = controller;
    setBusy(true);
    setError('');
    try {
      await downloadGateArtifact(file, controller.signal);
    } catch (failure) {
      if (controller.signal.aborted || (failure instanceof DOMException && failure.name === 'AbortError')) return;
      const status = (failure as { status?: number } | null)?.status;
      if (status === 409) {
        setReselect(true);
        setError(t('runDetail.downloadStale'));
        try {
          await onRunUpdated?.();
        } catch {
          // A failed refresh must not re-enable a stale selection.
        }
      } else if (status === 403) {
        setError(t('runDetail.downloadDenied'));
      } else if (status === 404) {
        setError(t('runDetail.downloadUnavailable'));
      } else {
        setError(t(failure instanceof RangeError ? 'runDetail.downloadLimit' : 'runDetail.downloadFailed'));
      }
    } finally {
      if (active.current === controller) {
        active.current = null;
        setBusy(false);
      }
    }
  };

  return {
    canDownloadArtifact: Boolean(file) && !reselect,
    artifactDownloadBusy: busy,
    artifactDownloadError: error || (reselect ? t('runDetail.downloadStale') : ''),
    confirmArtifactSelection: useCallback(() => setReselect(false), []),
    downloadSelectedArtifact,
    cancelArtifactDownload: () => active.current?.abort(),
  };
}

export function useNodeDetail({
  nodeModel,
  nodeExecution,
  runId,
  isAiNode,
  isArtifactsTabEligibleNode,
  promptVisible = true,
  currentGate,
  onRunUpdated,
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
  const file = downloadableFile(currentGate, nodeExecution?.node_execution_id, artifactVersionId);
  const { confirmArtifactSelection, ...download } = useArtifactDownload(file, artifactContext, onRunUpdated);
  const chooseArtifact = useCallback((key: string) => {
    confirmArtifactSelection();
    setSelectedProducedArtifactKey(key);
  }, [confirmArtifactSelection, setSelectedProducedArtifactKey]);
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
    setSelectedProducedArtifactKey: chooseArtifact,
    ...download,
    selectedProducedArtifactRow,
    selectedArtifactContent,
    artifactContentLoading,
    artifactContentError,
    executionContextRows,
  };
}
