/**
 * useFlowDebugger — композитор всей state-логики FlowDebugger. Порт state-слоя из
 * FlowDebugger.jsx (строки 283-919 v1): loadFlow/runDraft/publishDraft/
 * applyVersionToDraft/retryRun/stopRun/recoverRun + производные props для UI.
 *
 * Все POST (saveFlow/publishDraft/applyVersionToDraft/startDebugRun) идут через
 * debug/api/flowDebugApi.ts с idempotencyHeader(). В UI/hook — НЕТ apiRequest
 * напрямую. GET-вызовы (loadFlow/fetchVersions/fetchFlowVersion) — из editor/api.
 *
 * Возвращает единый объект, из которого FlowDebuggerPage и таб-компоненты берут
 * всё необходимое. Никаких лишних под-хуков: debug state линейный (5+ под-хуков
 * тут оверкилл, контур куда проще editor'а).
 */

import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { Form, type FormInstance } from 'antd';
import { parse as parseYaml } from 'yaml';
import { message, ACTIVE_RUN_STATUSES, isFormValidationError } from '@shared/index';

import {
  fetchFlowVersion,
  fetchVersions,
  loadFlow,
} from '../../editor/api/flowApi';
import {
  applyVersionToDraft,
  listProjectsForDebug,
  loadDebugRuns,
  publishDraft,
  recoverRun,
  retryRun,
  startDebugRun,
  stopRun,
  type DebugProjectEntry,
  type DebugRunEntry,
} from '../api/flowDebugApi';
import {
  collectRequiredEnvVarsFromNodes,
} from '../../lib/envVariables';
import {
  DEFAULT_VERSION,
  parseMajorMinor,
} from '@domains/catalog/lib';
import {
  getDraftForMajor,
  getLatestVersion,
  getMaxPublishedMajor,
  getMaxPublishedMinorForMajor,
} from '../../editor/model/versionAggregations';
import { Modal } from 'antd';
import { useRunPolling } from './useRunPolling';

const RETRYABLE_NODE_ERROR_CODES = [
  'NODE_VALIDATION_FAILED',
  'AGENT_EXECUTION_FAILED',
  'AGENT_SESSION_RESUME_FAILED',
  'ACP_REQUEST_FAILED',
  'NODE_SUMMARY_VALIDATION_FAILED',
  'MAX_LOOP_COUNT_EXCEEDED',
  'COMMAND_EXECUTION_FAILED',
];

export interface FlowDebuggerRoute {
  flowParam: string | null;
  preferredRunId: string | null;
  baseFlowId: string | undefined;
  flowIdIsCanonical: boolean;
}

export interface DraftVersion {
  version: string;
  canonical_name?: string;
  publication_status?: string;
}

export interface UseFlowDebuggerArgs {
  route: FlowDebuggerRoute;
  /** Центральный tab state — владеет page-компонент, т.к. его мутируют таб-компоненты. */
  centerTab: string;
  setCenterTab: (tab: string) => void;
  /** draft-dirty state — владеет page-компонент, т.к. его выставляет DraftYamlEditor. */
  isDraftDirty: boolean;
  setIsDraftDirty: (dirty: boolean) => void;
}

export interface UseFlowDebuggerResult {
  // Data.
  flow: Record<string, unknown> | null;
  versions: ReturnType<typeof toVersionOption>[];
  rawVersions: Array<{ version: string; status: string; canonical_name?: string; publication_status?: string; saved_at?: string; created_at?: string }>;
  debugRuns: DebugRunEntry[];
  projects: DebugProjectEntry[];
  debugCanonicalName: string | null;
  draftVersion: DraftVersion | undefined;
  hasDraft: boolean;
  selectedProjectId: string | null;
  selectedRunId: string | null;
  setSelectedRunId: (id: string | null) => void;
  // Polling run.
  run: ReturnType<typeof useRunPolling>['run'];
  nodeExecutions: ReturnType<typeof useRunPolling>['nodeExecutions'];
  isActive: boolean;
  refresh: () => Promise<void>;
  // Flags.
  loading: boolean;
  loadError: string | null;
  starting: boolean;
  stopping: boolean;
  recovering: boolean;
  publishing: boolean;
  applyingVersion: string | null;
  runIsActive: boolean;
  runCompleted: boolean;
  runFailed: boolean;
  hasPublicationRequest: boolean;
  publishLabel: string;
  releaseLabel: string;
  // Run draft modal.
  runDraftModalOpen: boolean;
  setRunDraftModalOpen: (open: boolean) => void;
  runDraftRequiredEnvVars: string[];
  runDraftForm: FormInstance<{ feature_request: string; publish_mode: string; work_branch: string; env: Record<string, string> }>;
  runDraftPublishMode: string | undefined;
  // Selected node info.
  selectedNodeId: string | null;
  setSelectedNodeId: (id: string | null) => void;
  selectedNodeExecutionId: string | null;
  setSelectedNodeExecutionId: (id: string | null) => void;
  infoScope: 'flow' | 'node';
  setInfoScope: (scope: 'flow' | 'node') => void;
  selectedNode: Record<string, unknown> | null;
  selectedNodeExec: Record<string, unknown> | null;
  latestNodeExecByNodeId: Record<string, Record<string, unknown>>;
  // Project selection.
  setSelectedProjectId: (id: string | null) => void;
  projectNameById: Map<string, string>;
  breadcrumbProjectText: string | null;
  // Actions.
  openRunDraftDialog: () => Promise<void>;
  confirmRunDraft: () => Promise<void>;
  publishDraftAction: (opts?: { release?: boolean }) => Promise<void>;
  retryRunAction: () => Promise<void>;
  stopRunAction: () => Promise<void>;
  recoverRunAction: () => Promise<void>;
  refreshDebugRuns: () => Promise<void>;
  handleVersionClick: (versionItem: { version: string; status: string } | null) => void;
  handleNodeClick: (node: { id?: string | null } | null) => void;
  handleTimelineSelectExec: (exec: { node_id?: string | null; node_execution_id?: string | null } | null) => void;
  // Перезагрузить flow/versions/projects после save-draft (порт DraftYamlEditor.onSaved → loadFlow).
  loadFlowData: () => Promise<void>;
}

function toVersionOption(item: { version: string; status?: string; resource_version?: number }) {
  return {
    value: item.version,
    status: String(item.status || '').toLowerCase(),
    resourceVersion: item.resource_version,
  };
}

function isDraftVersion(version: { status?: string } | undefined): boolean {
  return version?.status === 'DRAFT' || version?.status === 'draft';
}

export function useFlowDebugger(args: UseFlowDebuggerArgs): UseFlowDebuggerResult {
  const { route, setCenterTab, isDraftDirty, setIsDraftDirty } = args;
  const { baseFlowId, flowIdIsCanonical, flowParam, preferredRunId } = route;

  const [flow, setFlow] = useState<Record<string, unknown> | null>(null);
  const [rawVersions, setRawVersions] = useState<Array<{ version: string; status: string; canonical_name?: string; publication_status?: string; saved_at?: string; created_at?: string }>>([]);
  const [debugRuns, setDebugRuns] = useState<DebugRunEntry[]>([]);
  const [selectedRunId, setSelectedRunId] = useState<string | null>(null);
  const [projects, setProjects] = useState<DebugProjectEntry[]>([]);
  const [selectedProjectId, setSelectedProjectId] = useState<string | null>(null);
  const [debugCanonicalName, setDebugCanonicalName] = useState<string | null>(null);
  const [loading, setLoading] = useState(true);
  const [loadError, setLoadError] = useState<string | null>(null);
  const [starting, setStarting] = useState(false);
  const [stopping, setStopping] = useState(false);
  const [recovering, setRecovering] = useState(false);
  const [publishing, setPublishing] = useState(false);
  const [applyingVersion, setApplyingVersion] = useState<string | null>(null);
  const [runDraftModalOpen, setRunDraftModalOpen] = useState(false);
  const [runDraftRequiredEnvVars, setRunDraftRequiredEnvVars] = useState<string[]>([]);
  const [selectedNodeId, setSelectedNodeId] = useState<string | null>(null);
  const [selectedNodeExecutionId, setSelectedNodeExecutionId] = useState<string | null>(null);
  const [infoScope, setInfoScope] = useState<'flow' | 'node'>('flow');

  const [runDraftForm] = Form.useForm<{ feature_request: string; publish_mode: string; work_branch: string; env: Record<string, string> }>();
  const runDraftPublishMode = Form.useWatch('publish_mode', runDraftForm);

  const loadFlowData = useCallback(async () => {
    if (!baseFlowId) {
      setLoading(false);
      setLoadError('flowId query parameter is required');
      return;
    }
    setLoadError(null);
    setLoading(true);
    try {
      const [flowData, versionsData, projectsData] = await Promise.all([
        loadFlow(baseFlowId),
        fetchVersions(baseFlowId),
        listProjectsForDebug(),
      ]);
      const nextVersions = (versionsData || []) as Array<{ version: string; status: string; canonical_name?: string; publication_status?: string; saved_at?: string; created_at?: string }>;
      const draftVersion = nextVersions.find(isDraftVersion);
      const resolvedCanonicalName = draftVersion?.canonical_name
        || (flowIdIsCanonical ? flowParam : ((flowData as Record<string, unknown>)?.canonical_name as string | undefined) || null);
      const runsData = resolvedCanonicalName
        ? await loadDebugRuns(resolvedCanonicalName)
        : [];

      setFlow(flowData as Record<string, unknown>);
      setRawVersions(nextVersions);
      setDebugRuns(runsData || []);
      setProjects(projectsData || []);
      setDebugCanonicalName(resolvedCanonicalName ?? null);
      setSelectedProjectId((prev) => {
        if (!prev) return null;
        return (projectsData || []).some((project) => project.id === prev) ? prev : null;
      });
      setSelectedRunId((prev) => {
        const runsArray = runsData as DebugRunEntry[] | undefined;
        if (!runsArray || runsArray.length === 0) {
          return null;
        }
        if (preferredRunId && runsArray.some((item) => item.run_id === preferredRunId)) {
          return preferredRunId;
        }
        if (prev && runsArray.some((item) => item.run_id === prev)) {
          return prev;
        }
        return runsArray[0]!.run_id;
      });
    } catch (err) {
      setLoadError((err as Error).message);
    } finally {
      setLoading(false);
    }
  }, [baseFlowId, flowIdIsCanonical, flowParam, preferredRunId]);

  useEffect(() => {
    loadFlowData();
  }, [loadFlowData]);

  useEffect(() => {
    setSelectedNodeId(null);
    setSelectedNodeExecutionId(null);
    setInfoScope('flow');
  }, [selectedRunId]);

  const { run, nodeExecutions, isActive, refresh } = useRunPolling(selectedRunId);

  // Auto-switch center tab on gate open/close.
  const prevGateIdRef = useRef<string | null>(null);
  useEffect(() => {
    const gateId = (run?.current_gate as { gate_id?: string } | null | undefined)?.gate_id;
    if (gateId && gateId !== prevGateIdRef.current) {
      setCenterTab('gate');
    } else if (!gateId && prevGateIdRef.current) {
      setCenterTab('graph');
    }
    prevGateIdRef.current = gateId ?? null;
  }, [run?.current_gate, setCenterTab]);

  const refreshDebugRuns = useCallback(async () => {
    if (!debugCanonicalName) {
      setDebugRuns([]);
      return;
    }
    try {
      const runsData = await loadDebugRuns(debugCanonicalName);
      setDebugRuns(runsData || []);
    } catch {
      // ignore
    }
  }, [debugCanonicalName]);

  const draftVersion = useMemo<DraftVersion | undefined>(() => {
    const found = rawVersions.find(isDraftVersion);
    if (!found) return undefined;
    return {
      version: found.version,
      canonical_name: found.canonical_name,
      publication_status: found.publication_status,
    };
  }, [rawVersions]);
  const hasDraft = !!draftVersion;

  const versions = useMemo(() => rawVersions.map(toVersionOption), [rawVersions]);
  const latestPublishedVersion = getLatestVersion(versions, 'published');
  const currentParsed = parseMajorMinor(draftVersion?.version || latestPublishedVersion || DEFAULT_VERSION);
  const currentMajor = currentParsed.valid ? currentParsed.major : parseMajorMinor(DEFAULT_VERSION).major;
  const maxMinorForMajor = getMaxPublishedMinorForMajor(versions, currentMajor);
  const nextDraftVersion = maxMinorForMajor !== null
    ? `${currentMajor}.${maxMinorForMajor + 1}`
    : (currentMajor === parseMajorMinor(DEFAULT_VERSION).major && !latestPublishedVersion
      ? DEFAULT_VERSION
      : `${currentMajor}.0`);
  const draftForMajor = getDraftForMajor(versions, currentMajor);
  const publishVersion = draftForMajor ? draftForMajor.value : nextDraftVersion;
  const publishLabel = `Publish version -> ${publishVersion}`;
  const maxPublishedMajor = getMaxPublishedMajor(versions);
  const releaseMajor = maxPublishedMajor === null ? 1 : maxPublishedMajor + 1;
  const releaseVersion = `${releaseMajor}.0`;
  const releaseLabel = `Breaking update (major) -> ${releaseVersion}`;

  const draftPublicationStatus = String(draftVersion?.publication_status || '').toLowerCase();
  const hasPublicationRequest = ['pending_approval', 'approved', 'publishing', 'published'].includes(draftPublicationStatus);
  const runIsActive = !!run && (ACTIVE_RUN_STATUSES as readonly string[]).includes(String(run.status || ''));
  const runCompleted = run?.status === 'completed';
  const runFailed = !!run && run.status === 'failed' && RETRYABLE_NODE_ERROR_CODES.includes(String(run.error_code || ''));

  const projectNameById = useMemo(
    () => new Map(projects.map((project) => [project.id, project.name])),
    [projects],
  );
  const breadcrumbProjectText = useMemo(() => {
    const projectId = (run as { project_id?: string } | null)?.project_id || selectedProjectId;
    if (!projectId) return null;
    const name = projectNameById.get(projectId);
    return name ? `on project "${name}"` : null;
  }, [projectNameById, run, selectedProjectId]);

  const runDraft = useCallback(async (
    featureRequest: string,
    publishMode: string | undefined,
    workBranch: string | undefined,
    envValues: Record<string, string>,
  ): Promise<boolean> => {
    if (!flow || !selectedProjectId) {
      message.error('Select project before starting debug run');
      return false;
    }
    if (!debugCanonicalName) {
      message.error('Draft canonical flow name is unavailable');
      return false;
    }
    setStarting(true);
    try {
      const selectedProject = projects.find((project) => project.id === selectedProjectId);
      if (!selectedProject) {
        message.error('Selected project is not available');
        return false;
      }
      const created = await startDebugRun({
        projectId: selectedProject.id,
        flowCanonicalName: debugCanonicalName,
        featureRequest,
        publishMode: publishMode || 'local',
        workBranch,
        envValues,
      });
      const newRunId = created.run_id;
      const runsData = await loadDebugRuns(debugCanonicalName);
      setDebugRuns(runsData || []);
      setSelectedRunId(newRunId);
      setCenterTab('graph');
      message.success('Debug run started');
      return true;
    } catch (err) {
      message.errorFrom(err, 'Failed to start debug run');
      return false;
    } finally {
      setStarting(false);
    }
  }, [debugCanonicalName, flow, projects, selectedProjectId, setCenterTab]);

  const openRunDraftDialog = useCallback(async () => {
    if (!flow || !selectedProjectId) {
      message.error('Select project before starting debug run');
      return;
    }
    if (!debugCanonicalName) {
      message.error('Draft canonical flow name is unavailable');
      return;
    }
    if (isDraftDirty) {
      setCenterTab('edit');
      message.warning('Save draft before run');
      return;
    }
    let envKeys: string[] = [];
    if (baseFlowId && draftVersion?.version) {
      try {
        const draftFlow = await fetchFlowVersion(baseFlowId, draftVersion.version);
        const parsed = parseYaml(draftFlow?.flow_yaml || '') as { nodes?: unknown };
        const rawNodes = Array.isArray(parsed?.nodes) ? parsed.nodes : [];
        envKeys = collectRequiredEnvVarsFromNodes(rawNodes);
      } catch (err) {
        message.errorFrom(err, 'Failed to load draft flow details');
        return;
      }
    }
    setRunDraftRequiredEnvVars(envKeys);
    runDraftForm.setFieldsValue({
      feature_request: '',
      work_branch: '',
      env: {},
    });
    setRunDraftModalOpen(true);
  }, [baseFlowId, debugCanonicalName, draftVersion?.version, flow, isDraftDirty, runDraftForm, selectedProjectId, setCenterTab]);

  const confirmRunDraft = useCallback(async () => {
    try {
      const values = await runDraftForm.validateFields();
      const started = await runDraft(
        values.feature_request,
        values.publish_mode,
        values.work_branch,
        values.env || {},
      );
      if (started) {
        setRunDraftModalOpen(false);
        runDraftForm.resetFields();
        setRunDraftRequiredEnvVars([]);
      }
    } catch (err) {
      if (!isFormValidationError(err)) {
        message.errorFrom(err, 'Failed to start debug run');
      }
    }
  }, [runDraft, runDraftForm]);

  const publishDraftAction = useCallback(async (opts: { release?: boolean } = {}): Promise<void> => {
    const release = opts.release === true;
    if (!flow || !draftVersion) {
      message.error('No draft version to publish');
      return;
    }
    if (!baseFlowId) return;
    setPublishing(true);
    try {
      await publishDraft(baseFlowId, draftVersion.version, release);
      message.success('Publication requested');
      await loadFlowData();
    } catch (err) {
      message.errorFrom(err, 'Failed to request publication');
    } finally {
      setPublishing(false);
    }
  }, [baseFlowId, draftVersion, flow, loadFlowData]);

  const retryRunAction = useCallback(async () => {
    if (!selectedRunId) return;
    try {
      await retryRun(selectedRunId);
      await refresh();
    } catch (err) {
      message.errorFrom(err, 'Failed to retry run');
    }
  }, [refresh, selectedRunId]);

  const stopRunAction = useCallback(async () => {
    if (!selectedRunId) return;
    setStopping(true);
    try {
      await stopRun(selectedRunId);
      message.success('Run stopped');
      await refresh();
      await refreshDebugRuns();
    } catch (err) {
      message.errorFrom(err, 'Failed to stop run');
    } finally {
      setStopping(false);
    }
  }, [refresh, refreshDebugRuns, selectedRunId]);

  const recoverRunAction = useCallback(async () => {
    if (!selectedRunId) return;
    setRecovering(true);
    try {
      await recoverRun(selectedRunId);
      message.success('Run recovery requested');
      await refresh();
      await refreshDebugRuns();
    } catch (err) {
      message.errorFrom(err, 'Failed to recover run');
    } finally {
      setRecovering(false);
    }
  }, [refresh, refreshDebugRuns, selectedRunId]);

  const applyVersionToDraftAction = useCallback(async (versionValue: string): Promise<void> => {
    if (!baseFlowId) return;
    if (!draftVersion?.version) {
      message.error('No draft version — create a draft first');
      return;
    }
    if (!versionValue || versionValue === draftVersion.version) {
      setCenterTab('edit');
      return;
    }
    setApplyingVersion(versionValue);
    try {
      await applyVersionToDraft(baseFlowId, versionValue, draftVersion.version);
      setIsDraftDirty(false);
      setCenterTab('edit');
      await loadFlowData();
      message.success(`Draft updated from v${versionValue}`);
    } catch (err) {
      message.errorFrom(err, 'Failed to apply version to draft');
    } finally {
      setApplyingVersion(null);
    }
  }, [baseFlowId, draftVersion?.version, loadFlowData, setCenterTab, setIsDraftDirty]);

  const handleVersionClick = useCallback((versionItem: { version: string; status: string } | null) => {
    if (!versionItem) return;
    if (isDraftVersion(versionItem)) {
      setCenterTab('edit');
      return;
    }
    if (!draftVersion?.version) {
      message.error('No draft version — create a draft first');
      return;
    }
    Modal.confirm({
      title: `Apply v${versionItem.version} to draft?`,
      content: isDraftDirty
        ? 'Current unsaved draft changes will be lost.'
        : 'Selected version content will replace current draft content.',
      okText: 'Apply',
      okButtonProps: { danger: isDraftDirty },
      cancelText: 'Cancel',
      onOk: () => applyVersionToDraftAction(versionItem.version),
    });
  }, [applyVersionToDraftAction, draftVersion?.version, isDraftDirty, setCenterTab]);

  const handleNodeClick = useCallback((node: { id?: string | null } | null) => {
    setSelectedNodeId(node?.id || null);
    setSelectedNodeExecutionId(null);
    if (node?.id) {
      setInfoScope('node');
    }
  }, []);

  const handleTimelineSelectExec = useCallback((exec: { node_id?: string | null; node_execution_id?: string | null } | null) => {
    setSelectedNodeId(exec?.node_id || null);
    setSelectedNodeExecutionId(exec?.node_execution_id || null);
    if (exec?.node_id) {
      setInfoScope('node');
    }
  }, []);

  // Latest node-exec per node_id, plus selected node/exec resolution.
  const latestNodeExecByNodeId = useMemo(() => {
    const map: Record<string, Record<string, unknown>> = {};
    for (const exec of nodeExecutions) {
      const execRec = exec as Record<string, unknown>;
      const prev = map[String(execRec.node_id)];
      if (!prev || new Date(String(execRec.started_at)) > new Date(String(prev.started_at))) {
        map[String(execRec.node_id)] = execRec;
      }
    }
    return map;
  }, [nodeExecutions]);

  const selectedNodeExec = useMemo<Record<string, unknown> | null>(() => {
    if (selectedNodeExecutionId) {
      const byId = (nodeExecutions as Array<Record<string, unknown>>).find(
        (exec) => exec.node_execution_id === selectedNodeExecutionId,
      );
      if (byId) return byId;
    }
    if (selectedNodeId) return latestNodeExecByNodeId[selectedNodeId] || null;
    return null;
  }, [latestNodeExecByNodeId, nodeExecutions, selectedNodeExecutionId, selectedNodeId]);

  const selectedNode = useMemo<Record<string, unknown> | null>(() => {
    if (!selectedNodeId) {
      return null;
    }
    const snapshot = (run as { flow_snapshot?: { nodes?: Array<Record<string, unknown>> } } | null)?.flow_snapshot?.nodes || [];
    const snapshotNode = snapshot.find((node) => node.id === selectedNodeId);
    if (!snapshotNode) {
      return {
        id: selectedNodeId,
        data: { nodeKind: (selectedNodeExec as { node_kind?: string } | null)?.node_kind || '' },
      };
    }
    return {
      id: snapshotNode.id,
      data: {
        title: snapshotNode.title || snapshotNode.id,
        instruction: snapshotNode.instruction || '',
        executionContext: snapshotNode.execution_context || snapshotNode.executionContext || [],
        producedArtifacts: snapshotNode.produced_artifacts || snapshotNode.producedArtifacts || [],
        skillRefs: snapshotNode.skill_refs || snapshotNode.skillRefs || [],
        subagentRefs: snapshotNode.subagent_refs || snapshotNode.subagentRefs || [],
        model: snapshotNode.model || '',
        nodeKind: snapshotNode.node_kind || snapshotNode.nodeKind || snapshotNode.type || (selectedNodeExec as { node_kind?: string } | null)?.node_kind || '',
      },
    };
  }, [run, selectedNodeExec, selectedNodeId]);

  // Auto-fallback infoScope to flow when selectedNode disappears.
  useEffect(() => {
    if (infoScope === 'node' && !selectedNode) {
      setInfoScope('flow');
    }
  }, [infoScope, selectedNode]);

  return {
    flow,
    versions,
    rawVersions,
    debugRuns,
    projects,
    debugCanonicalName,
    draftVersion,
    hasDraft,
    selectedProjectId,
    selectedRunId,
    setSelectedRunId,
    run,
    nodeExecutions,
    isActive,
    refresh,
    loading,
    loadError,
    starting,
    stopping,
    recovering,
    publishing,
    applyingVersion,
    runIsActive,
    runCompleted,
    runFailed,
    hasPublicationRequest,
    publishLabel,
    releaseLabel,
    runDraftModalOpen,
    setRunDraftModalOpen,
    runDraftRequiredEnvVars,
    runDraftForm,
    runDraftPublishMode,
    selectedNodeId,
    setSelectedNodeId,
    selectedNodeExecutionId,
    setSelectedNodeExecutionId,
    infoScope,
    setInfoScope,
    selectedNode,
    selectedNodeExec,
    latestNodeExecByNodeId,
    setSelectedProjectId,
    projectNameById,
    breadcrumbProjectText,
    openRunDraftDialog,
    confirmRunDraft,
    publishDraftAction,
    retryRunAction,
    stopRunAction,
    recoverRunAction,
    refreshDebugRuns,
    handleVersionClick,
    handleNodeClick,
    handleTimelineSelectExec,
    // Экспонируем, чтобы FlowDebuggerPage мог перезагрузить flow/versions после save-draft
    // (порт DraftYamlEditor.onSaved → loadFlow из FlowDebugger.jsx:1308,193).
    loadFlowData,
  };
}

// Re-export for callers wanting easy access.
export { DEFAULT_VERSION };
