/**
 * useProductPipeline — state-хук для ProductPipelinePage.
 * Порт дословный state-блока pages/ProductPipelineMvp.jsx:
 *   - загрузка projects/flows/runtime settings;
 *   - lifecycle запуска/останова/опциона run (launching/stopping/state);
 *   - polling run+nodes каждые 2 секунды пока run активен;
 *   - gate actions (input/approval);
 *   - elapsed timer для live-режима.
 */

import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { Modal } from 'antd';
import { useSearchParams } from 'react-router-dom';
import {
  HumanFormViewer,
  isHumanForm,
  message,
  useAuth,
  isPlatformOperator,
  validateHumanForm,
  writeLastRunId,
} from '@shared/index';
import {
  type PipelineProject,
  type PipelineFlow,
  type RunNode,
  type RunRecord,
  type GateSubmitInputArtifact,
  loadProjectPipeline,
  startRun,
  cancelRun,
  getRun,
  getRunNodes,
  submitGateInput,
  approveGate,
  projectRepositories,
} from '../api';
import { parse as parseYaml } from 'yaml';

const RUN_ACTIVE_STATUSES = [
  'created',
  'running',
  'waiting_gate',
  'human_takeover',
  'waiting_publish',
  'publish_failed',
];
const HUMAN_GATE_KINDS = ['human_input', 'human_approval'];
const COMPOSER_MOVE_MS = 360;

export const APP_STATES = {
  IDLE: 'IDLE',
  RUN_STARTED: 'RUN_STARTED',
} as const;

export const STAGE_ROTATING_MESSAGES = [
  'Creating great work...',
  'Understanding your system context...',
  'Mapping architecture boundaries...',
  'Reviewing existing code paths...',
  'Designing safe implementation steps...',
  'Preparing maintainable changes...',
  'Checking edge cases and failure modes...',
  'Aligning with project conventions...',
  'Keeping the quality bar high...',
  'Packaging a dev-ready result...',
];

type AppState = (typeof APP_STATES)[keyof typeof APP_STATES];

interface FlowNodeMeta {
  titleById: Record<string, string>;
  nodeOrder: string[];
}

function encodeBase64Utf8(value: string): string {
  const bytes = new TextEncoder().encode(value);
  let binary = '';
  bytes.forEach((byte) => {
    binary += String.fromCharCode(byte);
  });
  return btoa(binary);
}

function buildFlowNodeMetaFromNodes(rawNodes: unknown): FlowNodeMeta {
  const nodes = Array.isArray(rawNodes) ? rawNodes : [];
  const titleById: Record<string, string> = {};
  const nodeOrder: string[] = [];
  for (const node of nodes) {
    const n = node as { id?: string; title?: string; name?: string };
    const nodeId = n?.id;
    if (!nodeId) {
      continue;
    }
    titleById[nodeId] = n?.title || n?.name || nodeId;
    nodeOrder.push(nodeId);
  }
  return { titleById, nodeOrder };
}

function buildFlowNodeMeta(flowYaml: string | null | undefined): FlowNodeMeta {
  if (!flowYaml) {
    return { titleById: {}, nodeOrder: [] };
  }
  try {
    const parsed = parseYaml(flowYaml) as { nodes?: unknown } | null;
    return buildFlowNodeMetaFromNodes(parsed?.nodes);
  } catch {
    return { titleById: {}, nodeOrder: [] };
  }
}

function resolveGateActionLabel(gateKind: string): string {
  return gateKind === 'human_input' ? 'input' : 'approval';
}

function formatGateAssigneeRoleCopy(role: string): string {
  return String(role || '').trim() === 'TEAM_MEMBER' ? 'team member' : String(role || '').trim();
}

export interface ProductPipelineState {
  state: AppState;
  task: string;
  setTask: (value: string) => void;
  projects: PipelineProject[];
  flows: PipelineFlow[];
  selectedProject: string | null;
  setSelectedProject: (value: string | null) => void;
  selectedFlow: string | null;
  setSelectedFlow: (value: string | null) => void;
  activeRunId: string | null;
  activeRun: RunRecord | null;
  launching: boolean;
  stopping: boolean;
  composerDocked: boolean;
  revealHeadlineOnStop: boolean;
  stageReady: boolean;
  stageGapHeight: number | null;
  isRunningFlow: boolean;
  isRunLayoutActive: boolean;
  isStageVisible: boolean;
  isHeadlineHidden: boolean;
  keepHeadlineSpaceOnStop: boolean;
  shouldRenderHeadline: boolean;
  shellRef: React.RefObject<HTMLDivElement>;
  centerZoneRef: React.RefObject<HTMLDivElement>;
  composerRef: React.RefObject<HTMLDivElement>;
  startRun: () => Promise<void>;
  requestStopRun: () => void;
  recalcStageGapHeight: () => void;
  // Live-run derived state (для RunStage):
  currentNodeTitle: string | null;
  currentProjectName: string | null;
  statusText: string;
  elapsedRunTimeLabel: string | null;
  hasHumanGate: boolean;
  showsInlineHumanInputPanel: boolean;
  showsInlineGatePanel: boolean;
  currentGate: RunRecord['current_gate'];
  loadRunRuntime: (runId: string | null, opts?: { silent?: boolean }) => Promise<void>;
  encodeBase64Utf8: typeof encodeBase64Utf8;
  resolveGateActionLabel: typeof resolveGateActionLabel;
  formatGateAssigneeRoleCopy: typeof formatGateAssigneeRoleCopy;
  isFlowFinished: boolean;
  progressMessageIndex: number;
  // Launch confirmation (порт openLaunchConfirmation/confirmLaunch + Modal из v1).
  selectedProjectRecord: PipelineProject | undefined;
  selectedFlowRecord: PipelineFlow | undefined;
  launchRepository: { alias: string; repo_url: string; default_branch: string } | null;
  launchConfirmOpen: boolean;
  setLaunchConfirmOpen: (open: boolean) => void;
  openLaunchConfirmation: () => void;
  confirmLaunch: () => Promise<void>;
}

export function useProductPipeline(): ProductPipelineState {
  const [searchParams, setSearchParams] = useSearchParams();
  const { user } = useAuth();

  const shellRef = useRef<HTMLDivElement>(null);
  const centerZoneRef = useRef<HTMLDivElement>(null);
  const composerRef = useRef<HTMLDivElement>(null);
  const launchAttemptRef = useRef(0);
  const stopResetTimerRef = useRef<number | null>(null);

  const [state, setState] = useState<AppState>(APP_STATES.IDLE);
  const [task, setTask] = useState('');
  const [projects, setProjects] = useState<PipelineProject[]>([]);
  const [flows, setFlows] = useState<PipelineFlow[]>([]);
  const [selectedProject, setSelectedProject] = useState<string | null>(null);
  const [selectedFlow, setSelectedFlow] = useState<string | null>(null);

  const [activeRunId, setActiveRunId] = useState<string | null>(null);
  const [activeRun, setActiveRun] = useState<RunRecord | null>(null);
  const [runNodes, setRunNodes] = useState<RunNode[]>([]);
  const [flowNodeTitlesById, setFlowNodeTitlesById] = useState<Record<string, string>>({});
  const [flowNodeOrder, setFlowNodeOrder] = useState<string[]>([]);
  const [elapsedNowMs, setElapsedNowMs] = useState<number>(() => Date.now());

  const [launching, setLaunching] = useState(false);
  const [stopping, setStopping] = useState(false);
  const [composerDocked, setComposerDocked] = useState(false);
  const [revealHeadlineOnStop, setRevealHeadlineOnStop] = useState(false);
  const [stageReady, setStageReady] = useState(false);
  const [stageGapHeight, setStageGapHeight] = useState<number | null>(null);
  const [progressMessageIndex, setProgressMessageIndex] = useState(0);

  const runIdFromQuery = searchParams.get('runId');

  const clearTimers = useCallback(() => {
    if (stopResetTimerRef.current) {
      window.clearTimeout(stopResetTimerRef.current);
      stopResetTimerRef.current = null;
    }
  }, []);

  const clearRunRuntime = useCallback(() => {
    setActiveRunId(null);
    setActiveRun(null);
    setRunNodes([]);
    setFlowNodeTitlesById({});
    setFlowNodeOrder([]);
    setElapsedNowMs(Date.now());
  }, []);

  // Load projects + flows on mount.
  useEffect(() => {
    let active = true;
    loadProjectPipeline()
      .then((result) => {
        if (!active) return;
        setProjects(result.projects);
        setFlows(result.flows);
        setSelectedProject((current) =>
          current && result.projects.some((item) => item.id === current)
            ? current
            : (result.projects[0]?.id || null),
        );
        setSelectedFlow((current) =>
          current && result.flows.some((item) => item.flow_id === current)
            ? current
            : (result.flows[0]?.flow_id || null),
        );
        if (result.loadError) {
          message.errorFrom(result.loadError as Error, 'Failed to load projects and flows');
        }
      })
      .catch((err) => {
        if (!active) return;
        setProjects([]);
        setFlows([]);
        setSelectedProject(null);
        setSelectedFlow(null);
        message.errorFrom(err as Error, 'Failed to load projects and flows');
      });
    return () => {
      active = false;
    };
  }, []);

  const isRunningFlow = launching || stopping || composerDocked || state !== APP_STATES.IDLE;
  const isRunLayoutActive =
    composerDocked || state !== APP_STATES.IDLE || (stopping && !revealHeadlineOnStop);
  const isStageVisible = stageReady && state !== APP_STATES.IDLE;
  const isHeadlineHidden = launching || state !== APP_STATES.IDLE || (stopping && !revealHeadlineOnStop);
  const keepHeadlineSpaceOnStop = stopping && !revealHeadlineOnStop;
  const shouldRenderHeadline = !isRunLayoutActive || keepHeadlineSpaceOnStop;

  const recalcStageGapHeight = useCallback(() => {
    if (!centerZoneRef.current || !composerRef.current) {
      return;
    }
    const centerZoneRect = centerZoneRef.current.getBoundingClientRect();
    const composerRect = composerRef.current.getBoundingClientRect();
    const available = Math.floor(composerRect.top - centerZoneRect.top - 28);
    setStageGapHeight(Math.max(0, available));
  }, []);

  useEffect(() => {
    if (!isRunningFlow) {
      setStageGapHeight(null);
      return undefined;
    }
    recalcStageGapHeight();
    const rafId = window.requestAnimationFrame(recalcStageGapHeight);
    const resizeHandler = () => recalcStageGapHeight();
    window.addEventListener('resize', resizeHandler);
    const composerElement = composerRef.current;
    const transitionEndHandler = () => recalcStageGapHeight();
    composerElement?.addEventListener('transitionend', transitionEndHandler);
    return () => {
      window.cancelAnimationFrame(rafId);
      window.removeEventListener('resize', resizeHandler);
      composerElement?.removeEventListener('transitionend', transitionEndHandler);
    };
  }, [isRunningFlow, launching, stopping, state, recalcStageGapHeight]);

  useEffect(
    () => () => {
      clearTimers();
    },
    [clearTimers],
  );

  useEffect(() => {
    if (stopping || !runIdFromQuery || runIdFromQuery === activeRunId) {
      return;
    }
    launchAttemptRef.current += 1;
    clearTimers();
    setStopping(false);
    setRevealHeadlineOnStop(false);
    setLaunching(false);
    setComposerDocked(true);
    setStageReady(true);
    setState(APP_STATES.RUN_STARTED);
    setActiveRunId(runIdFromQuery);
    setActiveRun(null);
    setRunNodes([]);
    setFlowNodeTitlesById({});
    setFlowNodeOrder([]);
    writeLastRunId(runIdFromQuery);
  }, [activeRunId, clearTimers, runIdFromQuery, stopping]);

  const loadRunRuntime = useCallback(
    async (runId: string | null, opts: { silent?: boolean } = {}): Promise<void> => {
      if (!runId) {
        return;
      }
      try {
        const [runResult, nodeResult] = await Promise.allSettled([
          getRun(runId),
          getRunNodes(runId),
        ]);
        const errors: unknown[] = [];
        if (runResult.status === 'fulfilled') {
          setActiveRun(runResult.value || null);
        } else {
          errors.push(runResult.reason);
        }
        if (nodeResult.status === 'fulfilled') {
          setRunNodes(Array.isArray(nodeResult.value) ? nodeResult.value : []);
        } else {
          errors.push(nodeResult.reason);
        }
        if (!opts.silent && errors.length === 2) {
          message.errorFrom(errors[0] as Error, 'Failed to load run data');
        }
      } catch (err) {
        if (!opts.silent) {
          message.errorFrom(err as Error, 'Failed to load run data');
        }
      }
    },
    [],
  );

  useEffect(() => {
    if (!activeRunId || !isRunningFlow) {
      return undefined;
    }
    let cancelled = false;
    const poll = async () => {
      if (cancelled) return;
      await loadRunRuntime(activeRunId, { silent: true });
    };
    poll();
    const shouldPoll = !activeRun || RUN_ACTIVE_STATUSES.includes(String(activeRun.status || ''));
    if (!shouldPoll) {
      return () => {
        cancelled = true;
      };
    }
    const timerId = window.setInterval(poll, 2000);
    return () => {
      cancelled = true;
      window.clearInterval(timerId);
    };
  }, [activeRunId, activeRun?.status, isRunningFlow, loadRunRuntime]);

  useEffect(() => {
    if (!activeRunId || !isStageVisible) {
      return undefined;
    }
    setElapsedNowMs(Date.now());
    const timerId = window.setInterval(() => {
      setElapsedNowMs(Date.now());
    }, 1000);
    return () => window.clearInterval(timerId);
  }, [activeRunId, isStageVisible]);

  const startRunFn = useCallback(async () => {
    if (!task.trim()) {
      return;
    }
    const flowRecord = flows.find((item) => item.flow_id === selectedFlow);
    if (!selectedProject || !selectedFlow || !flowRecord?.canonical_name) {
      message.warning('Select project and flow before launching run');
      return;
    }
    const project = projects.find((item) => item.id === selectedProject);
    // Порт repository-handling из ProductPipelineMvp.jsx:365-368,589-597:
    // всегда отправляем alias первого репозитория проекта и блокируем запуск без репозитория.
    const launchRepo = projectRepositories(project)[0];
    if (!launchRepo?.alias) {
      message.warning('Selected project has no repository configured');
      return;
    }
    const launchAttempt = launchAttemptRef.current + 1;
    launchAttemptRef.current = launchAttempt;
    clearTimers();
    setStopping(false);
    setComposerDocked(true);
    setRevealHeadlineOnStop(false);
    setStageReady(true);
    setState(APP_STATES.RUN_STARTED);
    clearRunRuntime();
    setLaunching(true);
    try {
      const { runResponse, flowDetails } = await startRun({
        projectId: selectedProject,
        flow: flowRecord,
        project,
        task,
        repositoryAliases: [launchRepo.alias],
      });
      const runId = runResponse?.run_id;
      if (!runId) {
        throw new Error('Run id is missing in launch response');
      }
      if (launchAttempt !== launchAttemptRef.current) {
        try {
          await cancelRun(runId);
        } catch {
          // ignore late cancel errors for stale launch attempts
        }
        setLaunching(false);
        return;
      }
      const flowNodeMeta = buildFlowNodeMeta(flowDetails?.flow_yaml);
      setFlowNodeTitlesById(flowNodeMeta.titleById);
      setFlowNodeOrder(flowNodeMeta.nodeOrder);
      setActiveRunId(runId);
      setSearchParams(
        (prev) => {
          const next = new URLSearchParams(prev);
          next.set('runId', runId);
          return next;
        },
        { replace: true },
      );
      writeLastRunId(runId);
      setLaunching(false);
      await loadRunRuntime(runId);
    } catch (err) {
      clearTimers();
      clearRunRuntime();
      setLaunching(false);
      setStageReady(false);
      setComposerDocked(false);
      setStopping(false);
      setRevealHeadlineOnStop(true);
      setState(APP_STATES.IDLE);
      message.errorFrom(err as Error, 'Failed to start run');
    }
  }, [
    clearRunRuntime,
    clearTimers,
    flows,
    loadRunRuntime,
    projects,
    searchParams,
    selectedFlow,
    selectedProject,
    task,
  ]);

  const isFlowFinished = useMemo(
    () =>
      ['completed', 'failed', 'publish_failed', 'crashed'].includes(
        String(activeRun?.status || '').toLowerCase(),
      ),
    [activeRun?.status],
  );

  // === Launch confirmation (порт openLaunchConfirmation/confirmLaunch из
  //     ProductPipelineMvp.jsx:675-693, 957-997) ===========================
  const selectedProjectRecord = useMemo(
    () => projects.find((item) => item.id === selectedProject),
    [projects, selectedProject],
  );
  const selectedFlowRecord = useMemo(
    () => flows.find((item) => item.flow_id === selectedFlow),
    [flows, selectedFlow],
  );
  const launchRepository = useMemo(
    () => projectRepositories(selectedProjectRecord)[0] ?? null,
    [selectedProjectRecord],
  );
  const [launchConfirmOpen, setLaunchConfirmOpen] = useState(false);

  const openLaunchConfirmation = useCallback(() => {
    if (!task.trim()) {
      return;
    }
    const flowRecord = flows.find((item) => item.flow_id === selectedFlow);
    if (!selectedProject || !selectedFlow || !flowRecord?.canonical_name) {
      message.warning('Select project and flow before launching run');
      return;
    }
    if (!launchRepository?.alias) {
      message.warning('Selected project has no repository configured');
      return;
    }
    setLaunchConfirmOpen(true);
  }, [flows, launchRepository, selectedFlow, selectedProject, task]);

  const confirmLaunch = useCallback(async (): Promise<void> => {
    setLaunchConfirmOpen(false);
    await startRunFn();
  }, [startRunFn]);

  const stopRun = useCallback(() => {
    if (stopping) {
      return;
    }
    launchAttemptRef.current += 1;
    clearTimers();
    message.success({
      key: 'product-pipeline-run-cancelled',
      message: 'Run cancelled',
      duration: 2,
    });
    if (activeRunId && activeRun && RUN_ACTIVE_STATUSES.includes(String(activeRun.status || ''))) {
      cancelRun(activeRunId).catch(() => {
        // keep UI responsive: cancel request is best-effort and runs in background
      });
    }
    clearRunRuntime();
    setStageReady(false);
    setRevealHeadlineOnStop(false);
    setLaunching(false);
    setComposerDocked(false);
    setSearchParams(
      (prev) => {
        const next = new URLSearchParams(prev);
        next.delete('runId');
        return next;
      },
      { replace: true },
    );
    setState(APP_STATES.IDLE);
    setStopping(true);
    stopResetTimerRef.current = window.setTimeout(() => {
      setRevealHeadlineOnStop(true);
      setStopping(false);
      stopResetTimerRef.current = null;
    }, COMPOSER_MOVE_MS);
  }, [activeRun, activeRunId, clearRunRuntime, clearTimers, searchParams, setSearchParams, stopping]);

  const requestStopRun = useCallback(() => {
    if (stopping || isFlowFinished) {
      return;
    }
    Modal.confirm({
      title: 'Cancel flow?',
      content: 'Current run will be stopped. Do you want to continue?',
      okText: 'Cancel flow',
      okButtonProps: { danger: true },
      cancelText: 'Keep running',
      onOk: stopRun,
    });
  }, [isFlowFinished, stopRun, stopping]);

  // Derived state for live run panel.
  const currentNodeId = useMemo(() => {
    if (activeRun?.current_node_id) {
      return activeRun.current_node_id;
    }
    const runningNode = runNodes.find((item) => item.status === 'running');
    if (runningNode?.node_id) {
      return runningNode.node_id;
    }
    return runNodes[runNodes.length - 1]?.node_id || null;
  }, [activeRun?.current_node_id, runNodes]);

  const snapshotFlowNodeMeta = useMemo(
    () => buildFlowNodeMetaFromNodes(activeRun?.flow_snapshot?.nodes),
    [activeRun?.flow_snapshot?.nodes],
  );

  const effectiveFlowNodeTitlesById = useMemo(
    () =>
      Object.keys(flowNodeTitlesById).length > 0
        ? flowNodeTitlesById
        : snapshotFlowNodeMeta.titleById,
    [flowNodeTitlesById, snapshotFlowNodeMeta.titleById],
  );

  const effectiveFlowNodeOrder = useMemo(
    () => (flowNodeOrder.length > 0 ? flowNodeOrder : snapshotFlowNodeMeta.nodeOrder),
    [flowNodeOrder, snapshotFlowNodeMeta.nodeOrder],
  );

  const currentNodeTitle = useMemo(() => {
    if (!currentNodeId) {
      return null;
    }
    const direct = effectiveFlowNodeTitlesById[currentNodeId];
    if (direct) {
      return direct;
    }
    const currentExecution = runNodes.find((item) => item.node_id === currentNodeId);
    return currentExecution?.node_title || currentExecution?.title || currentNodeId;
  }, [currentNodeId, effectiveFlowNodeTitlesById, runNodes]);

  const currentProjectName = useMemo(() => {
    if (!activeRun?.project_id) {
      return null;
    }
    const project = projects.find((item) => item.id === activeRun.project_id);
    return project?.name || activeRun.project_id;
  }, [activeRun?.project_id, projects]);

  const runStartTimestamp = activeRun?.started_at || activeRun?.created_at || null;
  const elapsedRunTimeLabel = useMemo(() => {
    if (!runStartTimestamp) {
      return null;
    }
    const startMs = new Date(runStartTimestamp).getTime();
    if (Number.isNaN(startMs)) {
      return null;
    }
    return formatElapsedDuration((elapsedNowMs - startMs) / 1000);
  }, [elapsedNowMs, runStartTimestamp]);

  const runningStepInfo = useMemo(() => {
    const uniqueExecutedNodes = Array.from(
      new Set(runNodes.map((node) => node?.node_id).filter(Boolean) as string[]),
    );
    const totalSteps = Math.max(effectiveFlowNodeOrder.length, uniqueExecutedNodes.length, 1);
    if (!currentNodeId) {
      return { step: 1, total: totalSteps };
    }
    const flowIndex = effectiveFlowNodeOrder.indexOf(currentNodeId);
    if (flowIndex >= 0) {
      return { step: flowIndex + 1, total: totalSteps };
    }
    const executedIndex = uniqueExecutedNodes.indexOf(currentNodeId);
    if (executedIndex >= 0) {
      return { step: executedIndex + 1, total: totalSteps };
    }
    return { step: 1, total: totalSteps };
  }, [currentNodeId, effectiveFlowNodeOrder, runNodes]);

  const currentGate = activeRun?.current_gate || null;
  const hasHumanGate = Boolean(currentGate && HUMAN_GATE_KINDS.includes(currentGate.gate_kind || ''));

  useEffect(() => {
    if (!activeRunId || !isStageVisible) {
      setProgressMessageIndex(0);
      return undefined;
    }
    if (hasHumanGate || isFlowFinished) {
      return undefined;
    }
    const timerId = window.setInterval(() => {
      setProgressMessageIndex((value) => (value + 1) % STAGE_ROTATING_MESSAGES.length);
    }, 3200);
    return () => window.clearInterval(timerId);
  }, [activeRunId, hasHumanGate, isFlowFinished, isStageVisible]);

  const hasHumanInputGate = hasHumanGate && currentGate?.gate_kind === 'human_input';
  const currentGateAssigneeRole = String(currentGate?.assignee_role || 'TEAM_MEMBER');
  const currentGateAssigneeRoleCopy = formatGateAssigneeRoleCopy(currentGateAssigneeRole);
  const userRoles = Array.isArray(user?.roles) ? (user.roles as string[]) : [];
  const gateAssigneeRoleRaw = String(currentGate?.assignee_role || '').trim();
  const canActOnCurrentGate =
    hasHumanGate &&
    (Boolean(isPlatformOperator(user)) || !gateAssigneeRoleRaw || userRoles.includes(gateAssigneeRoleRaw));
  const showsInlineHumanInputPanel = hasHumanInputGate && canActOnCurrentGate;
  // Generic-флаг рендера инлайн gate-панелей (input И approval). v1 рендерит обе панели по
  // `hasHumanGate && canActOnCurrentGate && gate_kind`; showsInlineHumanInputPanel (input-only)
  // нужен только для CSS-классов is-human-input(-gate). Без этого approval-панель — dead code.
  const showsInlineGatePanel = hasHumanGate && canActOnCurrentGate;
  const nonProductOwnerGateStatusText =
    hasHumanGate && !canActOnCurrentGate
      ? `Waiting for ${currentGateAssigneeRoleCopy} ${resolveGateActionLabel(currentGate?.gate_kind || '')} to continue`
      : null;

  const statusText = useMemo(() => {
    if (!activeRun) {
      return 'Waiting for run status…';
    }
    if (activeRun.status === 'running') {
      return `Running step ${runningStepInfo.step} of ${runningStepInfo.total}`;
    }
    if (nonProductOwnerGateStatusText) {
      return nonProductOwnerGateStatusText;
    }
    const publishSuffix = activeRun?.publish_status
      ? ` · publish ${formatRunStatusLabel(activeRun.publish_status)}`
      : '';
    return `${formatRunStatusLabel(activeRun.status)}${publishSuffix}`;
  }, [activeRun, nonProductOwnerGateStatusText, runningStepInfo.step, runningStepInfo.total]);

  return {
    state,
    task,
    setTask,
    projects,
    flows,
    selectedProject,
    setSelectedProject,
    selectedFlow,
    setSelectedFlow,
    activeRunId,
    activeRun,
    launching,
    stopping,
    composerDocked,
    revealHeadlineOnStop,
    stageReady,
    stageGapHeight,
    isRunningFlow,
    isRunLayoutActive,
    isStageVisible,
    isHeadlineHidden,
    keepHeadlineSpaceOnStop,
    shouldRenderHeadline,
    shellRef,
    centerZoneRef,
    composerRef,
    startRun: startRunFn,
    requestStopRun,
    recalcStageGapHeight,
    currentNodeTitle,
    currentProjectName,
    statusText,
    elapsedRunTimeLabel,
    hasHumanGate,
    showsInlineHumanInputPanel,
    showsInlineGatePanel,
    currentGate,
    loadRunRuntime,
    encodeBase64Utf8,
    resolveGateActionLabel,
    formatGateAssigneeRoleCopy,
    isFlowFinished,
    progressMessageIndex,
    selectedProjectRecord,
    selectedFlowRecord,
    launchRepository,
    launchConfirmOpen,
    setLaunchConfirmOpen,
    openLaunchConfirmation,
    confirmLaunch,
  };
}

function formatRunStatusLabel(status: string | undefined | null): string {
  return String(status || 'unknown')
    .replace(/_/g, ' ')
    .replace(/\b\w/g, (m) => m.toUpperCase());
}

function formatElapsedDuration(totalSeconds: number): string {
  const safeSeconds = Math.max(0, Math.floor(Number(totalSeconds) || 0));
  if (safeSeconds < 60) {
    return `${safeSeconds}s`;
  }
  const hours = Math.floor(safeSeconds / 3600);
  const minutes = Math.floor((safeSeconds % 3600) / 60);
  const seconds = safeSeconds % 60;
  if (hours > 0) {
    return `${hours}h ${String(minutes).padStart(2, '0')}m`;
  }
  return `${minutes}m ${String(seconds).padStart(2, '0')}s`;
}

// Реэкспорты для UI-стадий:
export { HumanFormViewer, isHumanForm, validateHumanForm };
export { submitGateInput, approveGate };
export type { GateSubmitInputArtifact };
