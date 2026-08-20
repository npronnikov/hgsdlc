/**
 * useFlowDebugger — композитор всей state-логики FlowDebugger:
 * loadFlow/runDraft/publishDraft/applyVersionToDraft/retryRun/cancelRun/recoverRun
 * + производные props для UI.
 *
 * Все flow-POST (saveFlow/publishDraft/applyVersionToDraft/startDebugRun) идут через
 * debug/api/flowDebugApi.ts с idempotencyHeader(). Run-management (retryRun/cancelRun/
 * recoverRun) и список проектов — из соседних фич домена runtime (run-console/api,
 * run-launch/api), дублировать их здесь не нужно. В UI/hook — НЕТ apiRequest
 * напрямую. GET-вызовы (loadFlow/fetchVersions/fetchFlowVersion) — из editor/api.
 *
 * Возвращает единый объект, из которого FlowDebuggerPage и таб-компоненты берут
 * всё необходимое. Никаких лишних под-хуков: debug state линейный (5+ под-хуков
 * тут оверкилл, контур куда проще editor'а).
 */

import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { Form, type FormInstance, Modal } from 'antd';
import { parse as parseYaml } from 'yaml';
import { useTranslation } from 'react-i18next';
import { isRunActive, message, isFormValidationError } from '@shared/index';

import {
  fetchFlowVersion,
  fetchVersions,
  loadFlow,
} from '@domains/runtime/flow-editor';
import {
  applyVersionToDraft,
  loadDebugRuns,
  publishDraft,
  startDebugRun,
  type DebugRunEntry,
} from '../api/flowDebugApi';
import { cancelRun, recoverRun, retryRun } from '@domains/runtime/run-console';
import { fetchProjects } from '@domains/runtime/run-launch';
import type { PipelineProject } from '@domains/project/pipeline';
import {
  collectRequiredEnvVarsFromNodes,
} from '@domains/runtime/lib';
import { DEFAULT_VERSION } from '@domains/catalog/lib';
import { useRunPolling } from '@domains/runtime/run-detail';
import { toVersionOption, isDraftVersion, type DraftVersion } from './flowDebuggerHelpers';
import { useFlowDebuggerVersioning, type RawVersionEntry } from './useFlowDebuggerVersioning';
import { useFlowDebuggerNodeSelection } from './useFlowDebuggerNodeSelection';

export interface FlowDebuggerRoute {
  flowParam: string | null;
  preferredRunId: string | null;
  baseFlowId: string | undefined;
  flowIdIsCanonical: boolean;
}

export interface UseFlowDebuggerArgs {
  route: FlowDebuggerRoute;
  /** Центральный tab state — владеет page-компонент, т.к. его мутируют таб-компоненты. */
  centerTab: string;
  setCenterTab: (tab: string) => void;
  /** draft-dirty state — владеет page-компонент, т.к. его выставляет DraftYamlEditor. */
  isDraftDirty: boolean;
  setIsDraftDirty: (dirty: boolean) => void;
  /** URL-синхронизация явного выбора рана (?runId=, replace) — владеет page-компонент. */
  syncRunIdToUrl?: (runId: string) => void;
}

export interface UseFlowDebuggerResult {
  // Data.
  flow: Record<string, unknown> | null;
  versions: ReturnType<typeof toVersionOption>[];
  rawVersions: RawVersionEntry[];
  debugRuns: DebugRunEntry[];
  projects: PipelineProject[];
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
  runFailedNonRetryable: boolean;
  hasPublicationRequest: boolean;
  launchBlocked: boolean;
  publishLabel: string;
  releaseLabel: string;
  // Run draft modal.
  runDraftModalOpen: boolean;
  setRunDraftModalOpen: (open: boolean) => void;
  runDraftRequiredEnvVars: string[];
  runDraftForm: FormInstance<{ feature_request: string; env: Record<string, string> }>;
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

export function useFlowDebugger(args: UseFlowDebuggerArgs): UseFlowDebuggerResult {
  const { route, setCenterTab, isDraftDirty, setIsDraftDirty, syncRunIdToUrl } = args;
  const { baseFlowId, flowIdIsCanonical, flowParam, preferredRunId } = route;
  const { t } = useTranslation();

  const [flow, setFlow] = useState<Record<string, unknown> | null>(null);
  const [rawVersions, setRawVersions] = useState<RawVersionEntry[]>([]);
  const [debugRuns, setDebugRuns] = useState<DebugRunEntry[]>([]);
  const [selectedRunId, setSelectedRunId] = useState<string | null>(null);
  const [projects, setProjects] = useState<PipelineProject[]>([]);
  const [selectedProjectId, setSelectedProjectId] = useState<string | null>(null);
  const [debugCanonicalName, setDebugCanonicalName] = useState<string | null>(null);
  const [loading, setLoading] = useState(true);
  const loadEpochRef = useRef(0);
  const [loadError, setLoadError] = useState<string | null>(null);
  const [starting, setStarting] = useState(false);
  const [stopping, setStopping] = useState(false);
  const [recovering, setRecovering] = useState(false);
  const [publishing, setPublishing] = useState(false);
  const [applyingVersion, setApplyingVersion] = useState<string | null>(null);
  const [runDraftModalOpen, setRunDraftModalOpen] = useState(false);
  const [runDraftRequiredEnvVars, setRunDraftRequiredEnvVars] = useState<string[]>([]);
  const [draftIsMultirepository, setDraftIsMultirepository] = useState(false);
  const [selectedNodeId, setSelectedNodeId] = useState<string | null>(null);
  const [selectedNodeExecutionId, setSelectedNodeExecutionId] = useState<string | null>(null);
  const [infoScope, setInfoScope] = useState<'flow' | 'node'>('flow');

  const [runDraftForm] = Form.useForm<{ feature_request: string; env: Record<string, string> }>();

  // @version-часть flowId и preferredRunId приходят из URL, но их смена (в т.ч. наша
  // собственной синхронизацией) не перезагружает данные — база (baseFlowId) та же.
  const routeRef = useRef({ flowParam, flowIdIsCanonical });
  routeRef.current = { flowParam, flowIdIsCanonical };
  const preferredRunIdRef = useRef(preferredRunId);
  preferredRunIdRef.current = preferredRunId;

  // Явный выбор рана (панель/запуск) пишется в ?runId=; авто-выбор в loadFlowData URL не трогает.
  const selectRun = useCallback((id: string | null) => {
    setSelectedRunId(id);
    if (id) syncRunIdToUrl?.(id);
  }, [syncRunIdToUrl]);

  const loadFlowData = useCallback(async () => {
    if (!baseFlowId) {
      setLoading(false);
      setLoadError('flowId query parameter is required');
      return;
    }
    setLoadError(null);
    setLoading(true);
    // Эпоха: перекрывающиеся вызовы (save → onSaved, publish, apply) — коммитит только последний
    const epoch = ++loadEpochRef.current;
    try {
      const [flowData, versionsData, projectsData] = await Promise.all([
        loadFlow(baseFlowId),
        fetchVersions(baseFlowId),
        fetchProjects(),
      ]);
      const nextVersions = (versionsData || []) as RawVersionEntry[];
      const draftVersion = nextVersions.find(isDraftVersion);
      const resolvedCanonicalName = draftVersion?.canonical_name
        || (routeRef.current.flowIdIsCanonical
          ? routeRef.current.flowParam
          : ((flowData as Record<string, unknown>)?.canonical_name as string | undefined) || null);
      const runsData = resolvedCanonicalName
        ? await loadDebugRuns(resolvedCanonicalName)
        : [];

      let nextDraftIsMultirepository = false;
      if (draftVersion?.version) {
        try {
          const draftFlow = await fetchFlowVersion(baseFlowId, draftVersion.version);
          const parsed = parseYaml(draftFlow?.flow_yaml || '') as { multirepository?: boolean } | null;
          nextDraftIsMultirepository = Boolean(parsed?.multirepository);
        } catch {
          // ignore
        }
      }

      if (epoch !== loadEpochRef.current) return;

      // archived-проект бэкенд отклоняет на POST /runs — не предлагаем его в Select
      const activeProjects = (projectsData || []).filter((project) => project.status === 'active');
      setFlow(flowData as Record<string, unknown>);
      setRawVersions(nextVersions);
      setDebugRuns(runsData || []);
      setProjects(activeProjects);
      setDraftIsMultirepository(nextDraftIsMultirepository);
      setDebugCanonicalName(resolvedCanonicalName ?? null);
      setSelectedProjectId((prev) => {
        if (!prev) return null;
        return activeProjects.some((project) => project.id === prev) ? prev : null;
      });
      setSelectedRunId((prev) => {
        const runsArray = runsData as DebugRunEntry[] | undefined;
        if (!runsArray || runsArray.length === 0) {
          return null;
        }
        const preferred = preferredRunIdRef.current;
        if (preferred && runsArray.some((item) => item.run_id === preferred)) {
          return preferred;
        }
        if (prev && runsArray.some((item) => item.run_id === prev)) {
          return prev;
        }
        return runsArray[0]!.run_id;
      });
    } catch (err) {
      if (epoch === loadEpochRef.current) setLoadError((err as Error).message);
    } finally {
      if (epoch === loadEpochRef.current) setLoading(false);
    }
  }, [baseFlowId]);

  useEffect(() => {
    loadFlowData();
  }, [loadFlowData]);

  // ?runId= при маунте/внешней навигации: выбрать ран, как только он появляется в списке
  useEffect(() => {
    if (preferredRunId && debugRuns.some((item) => item.run_id === preferredRunId)) {
      setSelectedRunId(preferredRunId);
    }
  }, [preferredRunId, debugRuns]);

  useEffect(() => {
    setSelectedNodeId(null);
    setSelectedNodeExecutionId(null);
    setInfoScope('flow');
  }, [selectedRunId]);

  const { run, nodeExecutions, isActive, refresh } = useRunPolling(selectedRunId);

  // Auto-switch center tab on gate open/close. При несохранённом драфте не дёргаем табы —
  // пользователь правит YAML (в т.ч. по подсказке после неудачного прогона).
  const prevGateIdRef = useRef<string | null>(null);
  useEffect(() => {
    const gateId = (run?.current_gate as { gate_id?: string } | null | undefined)?.gate_id;
    if (isDraftDirty) return; // переход не потребляем — догоним, когда драфт станет чистым
    if (gateId && gateId !== prevGateIdRef.current) {
      setCenterTab('gate');
    } else if (!gateId && prevGateIdRef.current) {
      setCenterTab('graph');
    }
    prevGateIdRef.current = gateId ?? null;
  }, [run?.current_gate, setCenterTab, isDraftDirty]);

  // Терминальный тост — ровно один на переход активный → терминальный; выбор уже завершённого рана не тостит
  const runStatusRef = useRef<{ runId: string | null; status: string | null }>({ runId: null, status: null });
  useEffect(() => {
    const runId = run?.run_id ?? null;
    const status = run?.status ?? null;
    const prev = runStatusRef.current;
    runStatusRef.current = { runId, status };
    if (prev.runId !== runId || prev.status === status || !prev.status) return;
    if (!isRunActive(prev.status)) return;
    if (status === 'completed') {
      message.success(t('flowDebug.toastRunCompleted'));
    } else if (status === 'failed' || status === 'crashed') {
      message.warning(t('flowDebug.toastRunFailed'));
    }
  }, [run?.run_id, run?.status, t]);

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

  const {
    draftVersion,
    hasDraft,
    versions,
    hasPublicationRequest,
    publishLabel,
    releaseLabel,
    runIsActive,
    runCompleted,
    runFailed,
    runFailedNonRetryable,
  } = useFlowDebuggerVersioning({ rawVersions, run });

  const selectedProjectRepositoryAliases = useMemo(() => {
    const project = projects.find((item) => item.id === selectedProjectId);
    return (project?.repositories || [])
      .map((repository) => String(repository.alias || '').trim())
      .filter(Boolean);
  }, [projects, selectedProjectId]);
  // D5: debug-запуск определён только для проекта с одним репозиторием и не-multirepo драфта
  const launchBlocked = selectedProjectRepositoryAliases.length !== 1 || draftIsMultirepository;

  const projectNameById = useMemo(
    () => new Map(projects.map((project) => [project.id, project.name ?? ''])),
    [projects],
  );
  const breadcrumbProjectText = useMemo(() => {
    const projectId = (run as { project_id?: string } | null)?.project_id || selectedProjectId;
    if (!projectId) return null;
    const name = projectNameById.get(projectId);
    return name ? t('flowDebug.onProject', { name }) : null;
  }, [projectNameById, run, selectedProjectId, t]);

  const runDraft = useCallback(async (
    featureRequest: string,
    envValues: Record<string, string>,
  ): Promise<boolean> => {
    if (!flow || !selectedProjectId) {
      message.error(t('flowDebug.toastSelectProjectBeforeRun'));
      return false;
    }
    if (!debugCanonicalName) {
      message.error(t('flowDebug.toastDraftCanonicalUnavailable'));
      return false;
    }
    setStarting(true);
    try {
      const selectedProject = projects.find((project) => project.id === selectedProjectId);
      if (!selectedProject) {
        message.error(t('flowDebug.toastSelectedProjectUnavailable'));
        return false;
      }
      const created = await startDebugRun({
        projectId: selectedProject.id,
        flowCanonicalName: debugCanonicalName,
        featureRequest,
        envValues,
        repositoryAliases: selectedProjectRepositoryAliases,
      });
      const newRunId = created.run_id;
      const runsData = await loadDebugRuns(debugCanonicalName);
      setDebugRuns(runsData || []);
      selectRun(newRunId);
      setCenterTab('graph');
      message.success(t('flowDebug.toastDebugRunStarted'));
      return true;
    } catch (err) {
      message.errorFrom(err, t('flowDebug.toastFailedStartDebugRun'));
      return false;
    } finally {
      setStarting(false);
    }
  }, [debugCanonicalName, flow, projects, selectRun, selectedProjectId, selectedProjectRepositoryAliases, setCenterTab, t]);

  const openRunDraftDialog = useCallback(async () => {
    if (!flow || !selectedProjectId) {
      message.error(t('flowDebug.toastSelectProjectBeforeRun'));
      return;
    }
    if (!debugCanonicalName) {
      message.error(t('flowDebug.toastDraftCanonicalUnavailable'));
      return;
    }
    if (launchBlocked) {
      message.warning(t('flowDebug.hintRunDraftBlocked'));
      return;
    }
    if (isDraftDirty) {
      setCenterTab('edit');
      message.warning(t('flowDebug.toastSaveDraftBeforeRun'));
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
        message.errorFrom(err, t('flowDebug.toastFailedLoadDraftDetails'));
        return;
      }
    }
    setRunDraftRequiredEnvVars(envKeys);
    runDraftForm.setFieldsValue({
      feature_request: '',
      env: {},
    });
    setRunDraftModalOpen(true);
  }, [baseFlowId, debugCanonicalName, draftVersion?.version, flow, isDraftDirty, launchBlocked, runDraftForm, selectedProjectId, setCenterTab, t]);

  const confirmRunDraft = useCallback(async () => {
    try {
      const values = await runDraftForm.validateFields();
      const started = await runDraft(
        values.feature_request,
        values.env || {},
      );
      if (started) {
        setRunDraftModalOpen(false);
        runDraftForm.resetFields();
        setRunDraftRequiredEnvVars([]);
      }
    } catch (err) {
      if (!isFormValidationError(err)) {
        message.errorFrom(err, t('flowDebug.toastFailedStartDebugRun'));
      }
    }
  }, [runDraft, runDraftForm, t]);

  const publishDraftAction = useCallback(async (opts: { release?: boolean } = {}): Promise<void> => {
    const release = opts.release === true;
    if (!flow || !draftVersion) {
      message.error(t('flowDebug.toastNoDraftToPublish'));
      return;
    }
    if (!baseFlowId) return;
    setPublishing(true);
    try {
      const response = await publishDraft(baseFlowId, draftVersion.version, release);
      // team-scope публикуется сразу (PUBLISHED), org-scope уходит в PENDING_APPROVAL
      message.success(response?.scope === 'team'
        ? t('flowDebug.toastDraftPublished')
        : t('flowDebug.toastPublicationRequested'));
      await loadFlowData();
    } catch (err) {
      message.errorFrom(err, t('flowDebug.toastFailedRequestPublication'));
    } finally {
      setPublishing(false);
    }
  }, [baseFlowId, draftVersion, flow, loadFlowData, t]);

  const retryRunAction = useCallback(async () => {
    if (!selectedRunId) return;
    try {
      await retryRun(selectedRunId);
      await refresh();
    } catch (err) {
      message.errorFrom(err, t('flowDebug.toastFailedRetryRun'));
    }
  }, [refresh, selectedRunId, t]);

  const stopRunAction = useCallback(async () => {
    if (!selectedRunId) return;
    setStopping(true);
    try {
      await cancelRun(selectedRunId);
      message.success(t('flowDebug.toastRunStopped'));
      await refresh();
      await refreshDebugRuns();
    } catch (err) {
      message.errorFrom(err, t('flowDebug.toastFailedStopRun'));
    } finally {
      setStopping(false);
    }
  }, [refresh, refreshDebugRuns, selectedRunId, t]);

  const recoverRunAction = useCallback(async () => {
    if (!selectedRunId) return;
    setRecovering(true);
    try {
      await recoverRun(selectedRunId);
      message.success(t('flowDebug.toastRunRecoveryRequested'));
      await refresh();
      await refreshDebugRuns();
    } catch (err) {
      message.errorFrom(err, t('flowDebug.toastFailedRecoverRun'));
    } finally {
      setRecovering(false);
    }
  }, [refresh, refreshDebugRuns, selectedRunId, t]);

  const applyVersionToDraftAction = useCallback(async (versionValue: string): Promise<void> => {
    if (!baseFlowId) return;
    if (!draftVersion?.version) {
      message.error(t('flowDebug.toastNoDraftCreateFirst'));
      return;
    }
    if (hasPublicationRequest) {
      message.warning(t('flowDebug.toastDraftLocked'));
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
      message.success(t('flowDebug.toastDraftUpdatedFromV', { version: versionValue }));
    } catch (err) {
      message.errorFrom(err, t('flowDebug.toastFailedApplyVersion'));
    } finally {
      setApplyingVersion(null);
    }
  }, [baseFlowId, draftVersion?.version, hasPublicationRequest, loadFlowData, setCenterTab, setIsDraftDirty, t]);

  const handleVersionClick = useCallback((versionItem: { version: string; status: string } | null) => {
    if (!versionItem) return;
    if (isDraftVersion(versionItem)) {
      setCenterTab('edit');
      return;
    }
    if (!draftVersion?.version) {
      message.error(t('flowDebug.toastNoDraftCreateFirst'));
      return;
    }
    Modal.confirm({
      title: t('flowDebug.modalApplyVersionTitle', { version: versionItem.version }),
      content: isDraftDirty
        ? t('flowDebug.modalApplyVersionContentDirty')
        : t('flowDebug.modalApplyVersionContentClean'),
      okText: t('flowDebug.modalApplyVersionOk'),
      okButtonProps: { danger: isDraftDirty },
      cancelText: t('common.cancel'),
      onOk: () => applyVersionToDraftAction(versionItem.version),
    });
  }, [applyVersionToDraftAction, draftVersion?.version, isDraftDirty, setCenterTab, t]);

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

  const { latestNodeExecByNodeId, selectedNodeExec, selectedNode } = useFlowDebuggerNodeSelection({
    nodeExecutions,
    run,
    selectedNodeId,
    selectedNodeExecutionId,
  });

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
    setSelectedRunId: selectRun,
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
    runFailedNonRetryable,
    hasPublicationRequest,
    launchBlocked,
    publishLabel,
    releaseLabel,
    runDraftModalOpen,
    setRunDraftModalOpen,
    runDraftRequiredEnvVars,
    runDraftForm,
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
    // Экспонируем, чтобы FlowDebuggerPage мог перезагрузить flow/versions после save-draft.
    loadFlowData,
  };
}

// Re-export for callers wanting easy access.
export { DEFAULT_VERSION };
export type { DraftVersion } from './flowDebuggerHelpers';
