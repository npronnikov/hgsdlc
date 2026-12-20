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

import { usePermissionModal } from '@shared/rbac/PermissionModal';
import { createElement, useCallback, useContext, useEffect, useMemo, useRef, useState } from 'react';
import { Form, type FormInstance, type UploadFile } from 'antd';
import { parse as parseYaml } from 'yaml';
import { useTranslation } from 'react-i18next';
import { ApiRequestError, isRunActive, message, isFormValidationError } from '@shared/index';
import type { EnvField } from '@shared/lib/envVariables';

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
  getDebugContinuationOptions,
  getCurrentDebugContinuation,
  postDebugContinuation,
  retryDebugContinuation,
  type DebugRunEntry,
  type DebugContinuationOptions,
  type DebugContinuationOperation,
} from '../api/flowDebugApi';
import { cancelRun, recoverRun, retryRun } from '@domains/runtime/run-console';
import { fetchProjects, type ModelCatalogConfirmation, type RunModelPreflightResponse } from '@domains/runtime/run-launch';
import { repositoryAliases, type PipelineProject } from '@domains/project/pipeline';
import {
  buildRepositoryMappingState,
  collectRequiredEnvVarsFromNodes,
  extractFlowRepositoryAliases,
  mergeRepositoryAliasMappingForSelection,
  type RepositoryAliasMapping,
  type RepositoryMappingState,
} from '@domains/runtime/lib';
import { DEFAULT_VERSION } from '@domains/catalog/lib';
import { useRunPolling } from '@domains/runtime/run-detail';
import { useRunEventFeed } from '@shared/lib/useRunEventFeed';
import { RunEventSessionContext } from '@shared/auth/RunEventSessionContext';
import { useRunPolling as useRunScheduler } from '@shared/lib/useRunPolling';
import { mergeRunPage } from '@shared/lib/runEventProjection';
import { toVersionOption, isDraftVersion, type DraftVersion } from './flowDebuggerHelpers';
import { useFlowDebuggerVersioning, type RawVersionEntry } from './useFlowDebuggerVersioning';
import { useFlowDebuggerNodeSelection } from './useFlowDebuggerNodeSelection';
import { summarizeFlowNodes, type FlowNodeSummary } from '../lib/draftCompatibility';

export interface FlowDebuggerRoute {
  flowParam: string | null;
  preferredRunId: string | null;
  baseFlowId: string | undefined;
  flowIdIsCanonical: boolean;
}

/** Жёсткая причина блокировки дебаг-запуска (ключ i18n): не чинится в модалке Run Draft. */
export type FlowDebugLaunchBlockReason =
  | 'flowDebug.hintNoProjectRepositories'
  | 'flowDebug.hintMultirepoDraftNeedsMultirepoProject'
  | 'flowDebug.hintFlowAliasesExceedRepositories';

/** Причина жёсткого блока: ключ i18n + интерполяция ({{needed}} в hintFlowAliasesExceedRepositories). */
export interface FlowDebugLaunchBlock {
  key: FlowDebugLaunchBlockReason;
  values?: { needed?: number };
}

/**
 * Жёсткие блоки дебаг-запуска — ТОЛЬКО по проектным данным и метаданным драфта
 * (выбранные репо — мутабельное состояние модалки, его чинит мягкое тиро).
 * Чистая функция: и рендер, и openRunDraftDialog считают блок по одним правилам —
 * openRunDraftDialog пере-детектит мету драфта и не должен расходиться с рендером.
 */
function computeLaunchBlock(args: {
  hasProject: boolean;
  projectRepositoryAliases: string[];
  draftIsMultirepository: boolean;
  draftFlowAliases: string[];
}): FlowDebugLaunchBlock | null {
  const { hasProject, projectRepositoryAliases, draftIsMultirepository, draftFlowAliases } = args;
  const projectIsMultirepo = projectRepositoryAliases.length > 1;
  const projectHasNoRepositories = hasProject && projectRepositoryAliases.length === 0;
  const draftRequiresMultirepoProject = draftIsMultirepository && hasProject && !projectIsMultirepo;
  const draftHasTooManyAliases = draftIsMultirepository && hasProject && !draftRequiresMultirepoProject
    && draftFlowAliases.length > projectRepositoryAliases.length;
  if (projectHasNoRepositories) return { key: 'flowDebug.hintNoProjectRepositories' };
  if (draftRequiresMultirepoProject) return { key: 'flowDebug.hintMultirepoDraftNeedsMultirepoProject' };
  if (draftHasTooManyAliases) {
    return { key: 'flowDebug.hintFlowAliasesExceedRepositories', values: { needed: draftFlowAliases.length } };
  }
  return null;
}

/** VM репо-секции модалки Run Draft (null — проект одноколоночный, секция не рендерится). */
export interface RunDraftRepoSelection {
  projectRepositoryAliases: string[];
  selectedRepositoryAliases: string[];
  onSelectedRepositoryAliasesChange: (aliases: string[]) => void;
  draftIsMultirepository: boolean;
  draftFlowAliases: string[];
  effectiveMapping: Record<string, string>;
  missingFlowAliases: string[];
  duplicateTargets: string[];
  contextOnlyAliases: string[];
  onMappingChange?: (flowAlias: string, projectAlias: string) => void;
  repositoryBranches?: Array<{ alias: string; defaultBranch: string }>;
}

export interface DebugLaunchFormValues {
  feature_request: string;
  env: Record<string, string>;
  gate_mode?: string;
  run_model?: string;
  external_gate_bindings?: Record<string, string>;
  repository_branch_overrides?: Record<string, string>;
  flow_repository_alias?: string;
  user_files?: UploadFile[];
}

export interface UseFlowDebuggerArgs {
  route: FlowDebuggerRoute;
  /** Центральный tab state — владеет page-компонент, т.к. его мутируют таб-компоненты. */
  centerTab: string;
  setCenterTab: (tab: string) => void;
  /** draft-dirty state — владеет page-компонент, т.к. его выставляет DraftYamlEditor. */
  isDraftDirty: boolean;
  setIsDraftDirty: (dirty: boolean) => void;
  /** URL-синхронизация выбранного рана, включая авто-выбор (?runId=, replace). */
  syncRunIdToUrl?: (runId: string | null) => void;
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
  draftNodes: FlowNodeSummary[] | null;
  draftCompatibility: DebugContinuationOptions | null;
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
  launchBlockReason: FlowDebugLaunchBlock | null;
  // Мягкая готовность репо-выбора (чинится в модалке Run Draft).
  runDraftReposReady: boolean;
  runDraftRepoSelection: RunDraftRepoSelection | null;
  publishLabel: string;
  releaseLabel: string;
  // Run draft modal.
  runDraftModalOpen: boolean;
  setRunDraftModalOpen: (open: boolean) => void;
  runDraftRequiredEnvVars: string[];
  runDraftEnvFields?: EnvField[];
  runDraftForm: FormInstance<DebugLaunchFormValues>;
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
  confirmRunDraft: (modelPreflight?: RunModelPreflightResponse | null, refreshModels?: () => void) => Promise<void>;
  publishDraftAction: (opts?: { release?: boolean }) => Promise<void>;
  retryRunAction: () => Promise<void>;
  stopRunAction: () => Promise<boolean>;
  recoverRunAction: () => Promise<void>;
  refreshDebugRuns: () => Promise<void>;
  handleVersionClick: (versionItem: { version: string; status: string } | null) => void;
  handleNodeClick: (node: { id?: string | null } | null) => void;
  handleTimelineSelectExec: (exec: { node_id?: string | null; node_execution_id?: string | null } | null) => void;
  // Перезагрузить flow/versions/projects после save-draft (порт DraftYamlEditor.onSaved → loadFlow).
  loadFlowData: () => Promise<void>;
  continuationNodeId: string | null;
  continuationOptions: DebugContinuationOptions | null;
  continuationOperation: DebugContinuationOperation | null;
  continuationLoading: boolean;
  continuationSubmitting: boolean;
  openContinuation: (nodeId: string) => Promise<void>;
  closeContinuation: () => void;
  confirmContinuation: (nodeExecutionId: string) => Promise<void>;
  retryContinuation: () => Promise<void>;
  refreshContinuationOptions: () => Promise<void>;
  draftSaveConfirmed: (resourceVersion: number) => Promise<void>;
}

export function useFlowDebugger(args: UseFlowDebuggerArgs): UseFlowDebuggerResult {
  const modal = usePermissionModal();
  const { route, setCenterTab, isDraftDirty, setIsDraftDirty, syncRunIdToUrl } = args;
  const { baseFlowId, flowIdIsCanonical, flowParam, preferredRunId } = route;
  const { t } = useTranslation();

  const [flow, setFlow] = useState<Record<string, unknown> | null>(null);
  const [rawVersions, setRawVersions] = useState<RawVersionEntry[]>([]);
  const [debugRunsState, setDebugRuns] = useState<DebugRunEntry[]>([]);
  const [selectedRunId, setSelectedRunId] = useState<string | null>(null);
  const [projects, setProjects] = useState<PipelineProject[]>([]);
  const [selectedProjectId, setSelectedProjectId] = useState<string | null>(null);
  const [debugCanonicalName, setDebugCanonicalName] = useState<string | null>(null);
  const debugFeed = useRunEventFeed(debugCanonicalName ? { debugMode: true, flowCanonicalName: debugCanonicalName, page: 0, size: 50 } : null);
  const session = useContext(RunEventSessionContext);
  const listOwner = useRef({ session, invalidated: false, epoch: 0 });
  const needsDebugListReload = useRef(false);
  if (listOwner.current.session !== session || (debugFeed.invalidated && !listOwner.current.invalidated)) {
    listOwner.current.epoch++;
    needsDebugListReload.current = true;
  }
  listOwner.current.session = session;
  listOwner.current.invalidated = debugFeed.invalidated === true;
  const debugOwnerKey = JSON.stringify([session, listOwner.current.epoch]);
  const [debugDataOwner, setDebugDataOwner] = useState(debugOwnerKey);
  const debugRuns = useMemo(() => debugDataOwner === debugOwnerKey ? debugRunsState : [],
    [debugDataOwner, debugOwnerKey, debugRunsState]);
  const debugFeedRef = useRef({ name: debugCanonicalName, feed: debugFeed });
  debugFeedRef.current = { name: debugCanonicalName, feed: debugFeed };
  const debugListRequest = useRef<AbortController | null>(null);
  const debugListSequence = useRef(0);
  const debugListAuthority = useRef({ scope: debugFeed.scopeKey, invalidated: false, epoch: 0 });
  if (debugListAuthority.current.scope !== debugFeed.scopeKey
      || (debugFeed.invalidated && !debugListAuthority.current.invalidated)) {
    debugListAuthority.current.epoch++;
  }
  debugListAuthority.current.scope = debugFeed.scopeKey;
  debugListAuthority.current.invalidated = debugFeed.invalidated === true;
  const selectedRunFeed = useRunEventFeed(selectedRunId ? { runIds: [selectedRunId] } : null);
  useEffect(() => {
    setDebugRuns([]);
    setDebugDataOwner(debugOwnerKey);
  }, [debugOwnerKey]);
  useEffect(() => {
    if (debugFeed.invalidated) {
      ++debugListSequence.current;
      debugListRequest.current?.abort();
      setDebugRuns([]);
    } else if (debugFeed.ready) {
      setDebugRuns((previous) => mergeRunPage(previous, debugFeed.runs));
    }
  }, [debugFeed.invalidated, debugFeed.ready, debugFeed.runs, debugCanonicalName]);
  useEffect(() => () => {
    ++debugListSequence.current;
    debugListRequest.current?.abort();
  }, [debugCanonicalName, debugFeed.scopeKey]);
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
  const [runDraftEnvFields, setRunDraftEnvFields] = useState<EnvField[]>();
  const [draftIsMultirepository, setDraftIsMultirepository] = useState(false);
  // Репо-выбор для мультирепо-проектов: алиасы драфта, выбранные репо и override'ы
  // маппинга (effective считает buildRepositoryMappingState). flow_repository_alias
  // НЕ вводится юзером — это скрытый автодефолт «первый выбранный» (паритет с run-launch).
  const [draftFlowAliases, setDraftFlowAliases] = useState<string[]>([]);
  const [draftNodes, setDraftNodes] = useState<FlowNodeSummary[] | null>(null);
  const [draftCompatibility, setDraftCompatibility] = useState<DebugContinuationOptions | null>(null);
  const [selectedRepositoryAliases, setSelectedRepositoryAliases] = useState<string[]>([]);
  const [repositoryAliasMapping, setRepositoryAliasMapping] = useState<RepositoryAliasMapping>({});
  const [selectedNodeId, setSelectedNodeId] = useState<string | null>(null);
  const [selectedNodeExecutionId, setSelectedNodeExecutionId] = useState<string | null>(null);
  const [infoScope, setInfoScope] = useState<'flow' | 'node'>('flow');
  const [continuationNodeId, setContinuationNodeId] = useState<string | null>(null);
  const [continuationOptions, setContinuationOptions] = useState<DebugContinuationOptions | null>(null);
  const [continuationOperation, setContinuationOperation] = useState<DebugContinuationOperation | null>(null);
  const [continuationLoading, setContinuationLoading] = useState(false);
  const [continuationSubmitting, setContinuationSubmitting] = useState(false);
  const continuationRequestEpoch = useRef(0);
  const operationGenerationRef = useRef(0);
  const operationRequestSequenceRef = useRef(0);
  const operationRunIdRef = useRef(selectedRunId);
  operationRunIdRef.current = selectedRunId;

  const [runDraftForm] = Form.useForm<DebugLaunchFormValues>();

  // @version-часть flowId и preferredRunId приходят из URL, но их смена (в т.ч. наша
  // собственной синхронизацией) не перезагружает данные — база (baseFlowId) та же.
  const routeRef = useRef({ flowParam, flowIdIsCanonical });
  routeRef.current = { flowParam, flowIdIsCanonical };
  const preferredRunIdRef = useRef(preferredRunId);
  preferredRunIdRef.current = preferredRunId;
  const selectedRunIdRef = useRef(selectedRunId);
  selectedRunIdRef.current = selectedRunId;
  const syncRunIdToUrlRef = useRef(syncRunIdToUrl);
  syncRunIdToUrlRef.current = syncRunIdToUrl;

  // URL always identifies the displayed run, including automatic selection.
  const selectRun = useCallback((id: string | null) => {
    setSelectedRunId(id);
    selectedRunIdRef.current = id;
    syncRunIdToUrl?.(id);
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
    const authority = debugListAuthority.current.epoch;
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

      // Раны и метаданные драфта независимы — грузим параллельно (одна волна вместо двух).
      // Сбой меты драфта не валид страницу, но и не должен маскировать мультирепо-драфт:
      // openRunDraftDialog пере-детектит мультирепо прямо перед гейтами запуска.
      const [runsData, draftMeta] = await Promise.all([
        resolvedCanonicalName ? loadDebugRuns(resolvedCanonicalName) : Promise.resolve([]),
        (async () => {
          if (!draftVersion?.version) {
            return { isMultirepository: false, flowAliases: [] as string[], nodes: null as FlowNodeSummary[] | null };
          }
          try {
            const draftFlow = await fetchFlowVersion(baseFlowId, draftVersion.version);
            const parsed = parseYaml(draftFlow?.flow_yaml || '') as { multirepository?: boolean; nodes?: unknown } | null;
            const isMultirepository = Boolean(parsed?.multirepository);
            return {
              isMultirepository,
              // Алиасы драфта (alias: префиксы в scope:project путях нод) — те же, что
              // читает бэкенд MultirepoFlowPathService.extractProjectPathAliases.
              flowAliases: isMultirepository ? extractFlowRepositoryAliases(parsed) : [],
              nodes: summarizeFlowNodes(parsed?.nodes),
            };
          } catch {
            return { isMultirepository: false, flowAliases: [] as string[], nodes: null as FlowNodeSummary[] | null };
          }
        })(),
      ]);

      if (epoch !== loadEpochRef.current) return;

      // archived-проект бэкенд отклоняет на POST /runs — не предлагаем его в Select
      const activeProjects = (projectsData || []).filter((project) => project.status === 'active');
      setFlow(flowData as Record<string, unknown>);
      setRawVersions(nextVersions);
      const latest = debugFeedRef.current;
      const authorizedRuns = authority === debugListAuthority.current.epoch ? runsData || [] : [];
      const runsArray = latest.name === resolvedCanonicalName && latest.feed.ready
        ? mergeRunPage(authorizedRuns, latest.feed.runs) : authorizedRuns;
      setDebugRuns(runsArray);
      setProjects(activeProjects);
      setDraftIsMultirepository(draftMeta.isMultirepository);
      setDraftFlowAliases(draftMeta.flowAliases);
      setDraftNodes(draftMeta.nodes);
      setDebugCanonicalName(resolvedCanonicalName ?? null);
      setSelectedProjectId((prev) => {
        if (!prev) return null;
        return activeProjects.some((project) => project.id === prev) ? prev : null;
      });
      const nextRunId = [preferredRunIdRef.current, selectedRunIdRef.current]
        .find((id) => id && runsArray.some((item) => item.run_id === id))
        || runsArray[0]?.run_id || null;
      selectedRunIdRef.current = nextRunId;
      setSelectedRunId(nextRunId);
      syncRunIdToUrlRef.current?.(nextRunId);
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

  const loadCurrentOperation = useCallback(async (runId: string, showError = false): Promise<void> => {
    const generation = operationGenerationRef.current;
    const sequence = ++operationRequestSequenceRef.current;
    const isCurrent = () => operationRunIdRef.current === runId
      && operationGenerationRef.current === generation
      && operationRequestSequenceRef.current === sequence;
    try {
      const operation = await getCurrentDebugContinuation(runId);
      if (isCurrent()) setContinuationOperation(operation);
    } catch (err: unknown) {
      if (showError && isCurrent()) message.errorFrom(err, t('flowDebug.continuationLoadOperationFailed'));
    }
  }, [t]);

  useEffect(() => {
    const runId = selectedRunId;
    ++continuationRequestEpoch.current;
    ++operationGenerationRef.current;
    ++operationRequestSequenceRef.current;
    setContinuationNodeId(null);
    setContinuationOptions(null);
    setContinuationOperation(null);
    if (!runId) return;
    void loadCurrentOperation(runId, true);
    return () => {
      ++operationGenerationRef.current;
      ++operationRequestSequenceRef.current;
    };
  }, [selectedRunId, loadCurrentOperation]);

  const refreshContinuationOptions = useCallback(async () => {
    if (!selectedRunId) return;
    const epoch = ++continuationRequestEpoch.current;
    setContinuationLoading(true);
    try {
      const options = await getDebugContinuationOptions(selectedRunId, continuationNodeId || undefined);
      if (epoch === continuationRequestEpoch.current) setContinuationOptions(options);
    } catch (err: unknown) {
      if (epoch === continuationRequestEpoch.current) message.errorFrom(err, t('flowDebug.continuationLoadOptionsFailed'));
    } finally {
      if (epoch === continuationRequestEpoch.current) setContinuationLoading(false);
    }
  }, [selectedRunId, continuationNodeId, t]);

  const openContinuation = useCallback(async (nodeId: string) => {
    if (!selectedRunId || isRunActive(run?.status)) return;
    setContinuationNodeId(nodeId);
    setContinuationOptions(null);
    const epoch = ++continuationRequestEpoch.current;
    setContinuationLoading(true);
    try {
      const options = await getDebugContinuationOptions(selectedRunId, nodeId);
      if (epoch === continuationRequestEpoch.current) setContinuationOptions(options);
    } catch (err: unknown) {
      if (epoch === continuationRequestEpoch.current) message.errorFrom(err, t('flowDebug.continuationLoadAttemptsFailed'));
    } finally {
      if (epoch === continuationRequestEpoch.current) setContinuationLoading(false);
    }
  }, [selectedRunId, run?.status, t]);

  const closeContinuation = useCallback(() => {
    ++continuationRequestEpoch.current;
    setContinuationNodeId(null);
  }, []);

  const draftSaveConfirmed = useCallback(async (resourceVersion: number) => {
    if (!selectedRunId) return;
    const epoch = ++continuationRequestEpoch.current;
    try {
      const options = await getDebugContinuationOptions(selectedRunId, continuationNodeId || undefined);
      if (options.draft_resource_version != null && options.draft_resource_version < resourceVersion) return;
      if (epoch === continuationRequestEpoch.current) setContinuationOptions(options);
    } catch (err: unknown) {
      message.errorFrom(err, t('flowDebug.continuationCheckDraftFailed'));
    }
  }, [selectedRunId, continuationNodeId, t]);

  const confirmContinuation = useCallback(async (nodeExecutionId: string) => {
    if (!selectedRunId || !continuationOptions?.compatible || isDraftDirty) return;
    const draftVersion = continuationOptions.draft_resource_version;
    if (draftVersion == null) return;
    const runId = selectedRunId;
    const generation = ++operationGenerationRef.current;
    ++operationRequestSequenceRef.current;
    setContinuationSubmitting(true);
    try {
      const operation = await postDebugContinuation(runId, nodeExecutionId,
        draftVersion, continuationOptions.run_resource_version);
      if (operationRunIdRef.current !== runId || operationGenerationRef.current !== generation) return;
      ++operationGenerationRef.current;
      ++operationRequestSequenceRef.current;
      setContinuationOperation(operation);
      if (operation.status === 'COMMITTED') {
        setContinuationNodeId(null);
        await refresh();
      }
    } catch (err: unknown) {
      if (operationRunIdRef.current !== runId || operationGenerationRef.current !== generation) return;
      message.errorFrom(err, t('flowDebug.continuationPostFailed'));
      await loadCurrentOperation(runId);
      await refreshContinuationOptions();
    } finally {
      setContinuationSubmitting(false);
    }
  }, [selectedRunId, continuationOptions, isDraftDirty, loadCurrentOperation, refresh, refreshContinuationOptions, t]);

  const retryContinuation = useCallback(async () => {
    if (!selectedRunId || !continuationOperation?.operation_id) return;
    const runId = selectedRunId;
    const generation = ++operationGenerationRef.current;
    ++operationRequestSequenceRef.current;
    setContinuationSubmitting(true);
    try {
      const operation = await retryDebugContinuation(runId, continuationOperation.operation_id);
      if (operationRunIdRef.current !== runId || operationGenerationRef.current !== generation) return;
      ++operationGenerationRef.current;
      ++operationRequestSequenceRef.current;
      setContinuationOperation(operation);
      if (operation.status === 'COMMITTED') {
        setContinuationNodeId(null);
        await refresh();
      }
    } catch (err: unknown) {
      if (operationRunIdRef.current === runId && operationGenerationRef.current === generation) {
        message.errorFrom(err, t('flowDebug.continuationRetryFailed'));
        await loadCurrentOperation(runId);
      }
    } finally {
      setContinuationSubmitting(false);
    }
  }, [selectedRunId, continuationOperation, loadCurrentOperation, refresh, t]);

  useEffect(() => {
    if (!selectedRunId || (!continuationNodeId && !continuationOperation)) return;
    const waitingForQuiescence = continuationNodeId && (isRunActive(run?.status)
      || continuationOptions?.attempts?.some((attempt) => attempt.reason === 'WORKER_ACTIVE' || attempt.reason === 'RUN_ACTIVE'));
    if (!waitingForQuiescence && continuationOperation?.status !== 'RESTORING' && continuationOperation?.status !== 'PREPARED') return;
    const timer = window.setInterval(() => {
      if (!selectedRunFeed.ready) void refresh();
      if (continuationNodeId) void refreshContinuationOptions();
      if (continuationOperation && continuationOperation.status !== 'COMMITTED') {
        void loadCurrentOperation(selectedRunId);
      }
    }, 2000);
    return () => window.clearInterval(timer);
  }, [selectedRunId, continuationNodeId, continuationOptions, continuationOperation, run?.status, loadCurrentOperation, refresh, refreshContinuationOptions, selectedRunFeed.ready]);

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

  const refreshDebugRuns = useCallback(async (signal?: AbortSignal) => {
    if (!debugCanonicalName) {
      setDebugRuns([]);
      return;
    }
    debugListRequest.current?.abort();
    const request = new AbortController();
    debugListRequest.current = request;
    const abort = () => request.abort();
    signal?.addEventListener('abort', abort, { once: true });
    if (signal?.aborted) abort();
    const sequence = ++debugListSequence.current;
    const scope = debugFeedRef.current.feed.scopeKey;
    const authority = debugListAuthority.current.epoch;
    try {
      const runsData = await loadDebugRuns(debugCanonicalName, request.signal);
      const latest = debugFeedRef.current;
      if (!request.signal.aborted && sequence === debugListSequence.current
          && authority === debugListAuthority.current.epoch
          && latest.name === debugCanonicalName && latest.feed.scopeKey === scope) {
        setDebugRuns(latest.feed.ready ? mergeRunPage(runsData || [], latest.feed.runs) : runsData || []);
      }
    } catch {
      // ignore
    } finally {
      signal?.removeEventListener('abort', abort);
      if (debugListRequest.current === request) debugListRequest.current = null;
    }
  }, [debugCanonicalName]);

  useRunScheduler(async (signal, reason) => {
    if (reason === 'initial' && !debugFeed.invalidated && !needsDebugListReload.current) return;
    needsDebugListReload.current = false;
    if (!debugListRequest.current) await refreshDebugRuns(signal);
  }, [debugCanonicalName, debugFeed.scopeKey, debugFeed.invalidated], {
    enabled: Boolean(debugCanonicalName) && !debugFeed.ready,
    intervalMs: 10000,
  });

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

  // The tab marker must be available even before the user opens continuation.
  useEffect(() => {
    let cancelled = false;
    setDraftCompatibility(null);
    if (!selectedRunId || !draftVersion?.version) return;
    void getDebugContinuationOptions(selectedRunId).then((options) => {
      if (!cancelled) setDraftCompatibility(options || null);
    }).catch(() => {
      // A failed check should not claim incompatibility.
    });
    return () => { cancelled = true; };
  }, [selectedRunId, draftVersion?.version, draftVersion?.resource_version]);

  // Зеркало версии драфта для пост-await проверок: пока openRunDraftDialog ждёт свой
  // фетч, save → loadFlowData может закоммитить новую версию — мету протухшего YAML
  // нельзя перезаписывать поверх свежей (мисклассификация multirepo → запуск на 400).
  const draftVersionRef = useRef(draftVersion?.version);
  draftVersionRef.current = draftVersion?.version;

  // ───────── репозитории проекта и маппинг алиасов драфта (зеркалит useRunLaunchForm) ─────────
  const selectedProject = useMemo(
    () => projects.find((item) => item.id === selectedProjectId) || null,
    [projects, selectedProjectId],
  );
  const projectRepositoryAliasList = useMemo(
    () => repositoryAliases(selectedProject),
    [selectedProject],
  );
  const projectIsMultirepo = projectRepositoryAliasList.length > 1;

  const repositoryMappingState = useMemo<RepositoryMappingState | null>(() => (
    draftIsMultirepository
      ? buildRepositoryMappingState({
        flowAliases: draftFlowAliases,
        selectedAliases: selectedRepositoryAliases,
        mapping: repositoryAliasMapping,
      })
      : null
  ), [draftIsMultirepository, draftFlowAliases, selectedRepositoryAliases, repositoryAliasMapping]);

  // Single-repo драфт: первый выбранный репозиторий служит дефолтом артефактов.
  const flowRepositoryAlias = selectedRepositoryAliases[0] ?? null;

  // Жёсткие блоки (не чинятся в модалке Run Draft) — гейтят кнопку в header и openRunDraftDialog.
  // Считаются ТОЛЬКО по проектным данным и драфту: выбранные репо — мутабельное состояние
  // модалки, пустой выбор/сужение чинятся в ней самой (мягкое тиро ниже).
  const launchBlockReason = computeLaunchBlock({
    hasProject: !!selectedProject,
    projectRepositoryAliases: projectRepositoryAliasList,
    draftIsMultirepository,
    draftFlowAliases,
  });
  const launchBlocked = launchBlockReason !== null;

  // Мягкие блоки (чинятся в модалке Run Draft) — гейтят OK модалки и сам запуск:
  // пустой выбор и незавершённое/дублирующее маппинг multirepo-драфта (включая сужение
  // ниже числа алиасов драфта — buildRepositoryMappingState даёт missingFlowAliases).
  const runDraftReposReady = selectedRepositoryAliases.length > 0 && (
    draftIsMultirepository
      ? (repositoryMappingState?.launchable ?? false)
      : true
  );

  // Сброс выбора репозиториев при РЕАЛЬНОЙ смене проекта или состава его репо
  // (сигнатура «projectId:aliases», а не identity массива projects): перегрузки
  // loadFlowData после save/publish/apply драфта пользовательское сужение не трогают.
  const projectAliasSignature = selectedProjectId
    ? `${selectedProjectId}:${projectRepositoryAliasList.join(',')}`
    : '';
  useEffect(() => {
    if (!projectAliasSignature) {
      setSelectedRepositoryAliases([]);
      return;
    }
    const aliases = projectRepositoryAliasList;
    setSelectedRepositoryAliases((prev) => (
      prev.length === aliases.length && prev.every((alias) => aliases.includes(alias)) ? prev : aliases
    ));
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [projectAliasSignature]);

  // При смене состава репозиториев сохраняем допустимые ручные соответствия и
  // заполняем только отсутствующие значения.
  useEffect(() => {
    setRepositoryAliasMapping((current) => mergeRepositoryAliasMappingForSelection({
      flowAliases: draftFlowAliases,
      selectedAliases: selectedRepositoryAliases,
      mapping: current,
    }));
  }, [draftFlowAliases, selectedRepositoryAliases]);

  const handleRepositoryAliasesChange = useCallback((aliases: string[]) => {
    setSelectedRepositoryAliases(aliases);
  }, []);

  /** VM репо-секции модалки Run Draft (null — проект одноколоночный, секция не рендерится). */
  const runDraftRepoSelection = useMemo<RunDraftRepoSelection | null>(() => {
    if (!projectIsMultirepo) return null;
    return {
      projectRepositoryAliases: projectRepositoryAliasList,
      selectedRepositoryAliases,
      onSelectedRepositoryAliasesChange: handleRepositoryAliasesChange,
      draftIsMultirepository,
      draftFlowAliases,
      effectiveMapping: repositoryMappingState?.effectiveMapping ?? {},
      missingFlowAliases: repositoryMappingState?.missingFlowAliases ?? [],
      duplicateTargets: repositoryMappingState?.duplicateTargets ?? [],
      contextOnlyAliases: repositoryMappingState?.contextOnlyAliases ?? [],
      onMappingChange: (flowAlias, projectAlias) => {
        setRepositoryAliasMapping((current) => ({ ...current, [flowAlias]: projectAlias }));
      },
      repositoryBranches: (selectedProject?.repositories || []).map((repo) => ({
        alias: String(repo.alias || ''),
        defaultBranch: String(repo.default_branch || ''),
      })),
    };
  }, [draftFlowAliases, draftIsMultirepository, handleRepositoryAliasesChange, projectIsMultirepo,
    projectRepositoryAliasList, repositoryMappingState, selectedRepositoryAliases, selectedProject]);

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
    values: DebugLaunchFormValues,
    confirmedModelReplacements: Array<{ node_id: string; configured_model: string; effective_model: string }>,
    modelCatalogConfirmation?: ModelCatalogConfirmation,
    refreshModels?: () => void,
  ): Promise<boolean> => {
    if (!flow || !selectedProjectId) {
      message.error(t('flowDebug.toastSelectProjectBeforeRun'));
      return false;
    }
    if (!debugCanonicalName) {
      message.error(t('flowDebug.toastDraftCanonicalUnavailable'));
      return false;
    }
    if (!runDraftReposReady) {
      message.error(t('flowDebug.toastFixRepoSelection'));
      return false;
    }
    setStarting(true);
    const authority = debugListAuthority.current.epoch;
    try {
      const selectedProject = projects.find((project) => project.id === selectedProjectId);
      if (!selectedProject) {
        message.error(t('flowDebug.toastSelectedProjectUnavailable'));
        return false;
      }
      const created = await startDebugRun({
        projectId: selectedProject.id,
        flowCanonicalName: debugCanonicalName,
        featureRequest: values.feature_request,
        envValues: values.env,
        repositoryAliases: selectedRepositoryAliases,
        // effectiveMapping уже полный (ключи = flow aliases, таргеты уникальны) —
        // ровно то, что ждёт бэкенд validateAliasMapping; шлём только для multirepo-драфта
        // (launchable гарантирован ранним return на !runDraftReposReady).
        repositoryAliasMapping: draftIsMultirepository
          ? repositoryMappingState?.effectiveMapping
          : undefined,
        // Для single-repo Flow пользователь может выбрать репозиторий артефактов.
        flowRepositoryAlias: draftIsMultirepository ? undefined
          : (values.flow_repository_alias || flowRepositoryAlias || undefined),
        repositoryBranchOverrides: values.repository_branch_overrides,
        gateMode: values.gate_mode,
        runModel: values.run_model,
        externalGateBindings: values.external_gate_bindings,
        confirmedModelReplacements,
        ...(modelCatalogConfirmation && { modelCatalogConfirmation }),
        userFiles: values.user_files,
        expectedDraftResourceVersion: draftVersion?.resource_version,
      });
      const newRunId = created.run_id;
      if (authority !== debugListAuthority.current.epoch) return true;
      debugListRequest.current?.abort();
      const request = new AbortController();
      debugListRequest.current = request;
      let runsData: DebugRunEntry[];
      try {
        runsData = await loadDebugRuns(debugCanonicalName, request.signal);
      } catch (error) {
        if (request.signal.aborted) return true;
        throw error;
      } finally {
        if (debugListRequest.current === request) debugListRequest.current = null;
      }
      if (authority !== debugListAuthority.current.epoch || request.signal.aborted) return true;
      const latest = debugFeedRef.current;
      if (latest.name === debugCanonicalName) {
        setDebugRuns(latest.feed.ready && latest.feed.runs.some((run) => run.runId === newRunId)
          ? mergeRunPage(runsData || [], latest.feed.runs) : runsData || []);
      }
      selectRun(newRunId);
      setCenterTab('graph');
      message.success(t('flowDebug.toastDebugRunStarted'));
      return true;
    } catch (err) {
      if (err instanceof ApiRequestError && err.code === 'RUN_MODEL_CONFIRMATION_STALE') {
        refreshModels?.();
      }
      message.errorFrom(err, t('flowDebug.toastFailedStartDebugRun'));
      return false;
    } finally {
      setStarting(false);
    }
  }, [debugCanonicalName, draftIsMultirepository, draftVersion?.resource_version, flow, flowRepositoryAlias,
    projects, repositoryMappingState, runDraftReposReady, selectRun, selectedProjectId,
    selectedRepositoryAliases, setCenterTab, t]);

  const openRunDraftDialog = useCallback(async () => {
    if (!flow) {
      message.error(t('flowDebug.toastSelectProjectBeforeRun'));
      return;
    }
    if (!debugCanonicalName) {
      message.error(t('flowDebug.toastDraftCanonicalUnavailable'));
      return;
    }
    // Пере-детект метаданных драфта: сбой загрузки в loadFlowData не должен
    // маскировать мультирепо-драфт под single-repo (модалка без маппинга → запуск
    // на гарантированный 400 бэкенда). Один фетч даёт и env-ключи, и мультирепо.
    // Проект выбирается В МОДАЛКЕ (паритет со страницей запуска) — жёстые блоки
    // не гейтят открытие, а показываются алертом внутри и гейтят OK.
    let envKeys: string[] = [];
    let envFields: EnvField[] | undefined;
    let nextIsMultirepository = draftIsMultirepository;
    let nextDraftFlowAliases = draftFlowAliases;
    if (baseFlowId && draftVersion?.version) {
      const requestedVersion = draftVersion.version;
      try {
        const draftFlow = await fetchFlowVersion(baseFlowId, requestedVersion);
        // Рейс с save → loadFlowData: драфт сменил версию, пока шёл фетч, — YAML протух,
        // коммит его меты перетёр бы свежую (модалка без маппинга → 400 на запуске).
        if (requestedVersion !== draftVersionRef.current) {
          message.warning(t('flowDebug.toastDraftUpdatedDuringOpen'));
          return;
        }
        const parsed = parseYaml(draftFlow?.flow_yaml || '') as
          | { nodes?: unknown; multirepository?: boolean; env_fields?: EnvField[] }
          | null;
        const rawNodes = Array.isArray(parsed?.nodes) ? parsed.nodes : [];
        envKeys = collectRequiredEnvVarsFromNodes(rawNodes);
        envFields = parsed?.env_fields;
        nextIsMultirepository = Boolean(parsed?.multirepository);
        nextDraftFlowAliases = nextIsMultirepository ? extractFlowRepositoryAliases(parsed) : [];
      } catch (err) {
        message.errorFrom(err, t('flowDebug.toastFailedLoadDraftDetails'));
        return;
      }
    }
    // Коммитим свежие метаданные ДО открытия: и рендер-гейты, и модалка видят одну правду.
    if (nextIsMultirepository !== draftIsMultirepository) setDraftIsMultirepository(nextIsMultirepository);
    if (nextDraftFlowAliases !== draftFlowAliases) setDraftFlowAliases(nextDraftFlowAliases);
    if (isDraftDirty) {
      setCenterTab('edit');
      message.warning(t('flowDebug.toastSaveDraftBeforeRun'));
      return;
    }
    // Самолечение пустого выбора (мягкий блок после отмены модалки): открыли модалку —
    // multi-select встречает дефолт «все репо проекта», а не пустоту с ошибкой.
    if (selectedRepositoryAliases.length === 0 && projectRepositoryAliasList.length > 0) {
      handleRepositoryAliasesChange(projectRepositoryAliasList);
    }
    setRunDraftRequiredEnvVars(envKeys);
    setRunDraftEnvFields(envFields);
    if (runDraftForm.getFieldValue('feature_request') === undefined) {
      runDraftForm.setFieldsValue({ feature_request: '', env: {}, gate_mode: 'require_all_gates' });
    }
    setRunDraftModalOpen(true);
  }, [baseFlowId, debugCanonicalName, draftFlowAliases, draftIsMultirepository, draftVersion?.version,
    flow, handleRepositoryAliasesChange, isDraftDirty, projectRepositoryAliasList, runDraftForm,
    selectedRepositoryAliases.length, setCenterTab, t]);

  const confirmRunDraft = useCallback(async (
    modelPreflight?: RunModelPreflightResponse | null,
    refreshModels?: () => void,
  ) => {
    try {
      const values = await runDraftForm.validateFields();
      values.env = runDraftForm.getFieldValue('env') || {};
      const selectedModel = values.run_model || modelPreflight?.selected_model;
      const replacements = (modelPreflight?.unavailable_model_nodes || []).map((item) => ({
        node_id: item.node_id,
        configured_model: item.configured_model,
        effective_model: selectedModel || item.effective_model,
      }));
      if (replacements.length > 0) {
        const confirmed = await new Promise<boolean>((resolve) => {
          modal.confirm({
            title: t('runLaunch.replaceModelsTitle'),
            content: createElement('div', null, replacements.map((item) => createElement(
              'div', { key: item.node_id },
              `${item.node_id}: ${item.configured_model} → ${item.effective_model}`,
            ))),
            onOk: () => resolve(true),
            onCancel: () => resolve(false),
          });
        });
        if (!confirmed) return;
      }
      const started = await runDraft(values, replacements, modelPreflight?.catalog, refreshModels);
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
  }, [modal, runDraft, runDraftForm, t]);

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
    if (!selectedRunId) return false;
    setStopping(true);
    try {
      const response = await cancelRun(selectedRunId);
      const stopPending = response?.status === 'stopping';
      message.success(t(stopPending ? 'flowDebug.toastRunStopRequested' : 'flowDebug.toastRunStopped'));
      await refresh();
      await refreshDebugRuns();
      if (continuationNodeId) await refreshContinuationOptions();
      return !stopPending;
    } catch (err) {
      message.errorFrom(err, t('flowDebug.toastFailedStopRun'));
      return false;
    } finally {
      setStopping(false);
    }
  }, [continuationNodeId, refresh, refreshContinuationOptions, refreshDebugRuns, selectedRunId, t]);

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
    modal.confirm({
      title: t('flowDebug.modalApplyVersionTitle', { version: versionItem.version }),
      content: isDraftDirty
        ? t('flowDebug.modalApplyVersionContentDirty')
        : t('flowDebug.modalApplyVersionContentClean'),
      okText: t('flowDebug.modalApplyVersionOk'),
      okButtonProps: { danger: isDraftDirty },
      cancelText: t('common.cancel'),
      onOk: () => applyVersionToDraftAction(versionItem.version),
    });
  }, [applyVersionToDraftAction, draftVersion?.version, isDraftDirty, modal, setCenterTab, t]);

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
    draftNodes,
    draftCompatibility,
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
    launchBlockReason,
    runDraftReposReady,
    runDraftRepoSelection,
    publishLabel,
    releaseLabel,
    runDraftModalOpen,
    setRunDraftModalOpen,
    runDraftRequiredEnvVars,
    runDraftEnvFields,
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
    continuationNodeId,
    continuationOptions,
    continuationOperation,
    continuationLoading,
    continuationSubmitting,
    openContinuation,
    closeContinuation,
    confirmContinuation,
    retryContinuation,
    refreshContinuationOptions,
    draftSaveConfirmed,
  };
}

// Re-export for callers wanting easy access.
export { DEFAULT_VERSION };
export type { DraftVersion } from './flowDebuggerHelpers';
