/**
 * useProductPipeline — state-хук для ProductPipelinePage.
 * Порт дословный state-блока pages/ProductPipelineMvp.jsx:
 *   - загрузка projects/flows/runtime settings;
 *   - lifecycle запуска/останова/опциона run (launching/stopping/state);
 *   - polling run+nodes каждые 2 секунды пока run активен;
 *   - gate actions (input/approval);
 *   - elapsed timer для live-режима.
 */

import { usePermissionModal } from '@shared/rbac/PermissionModal';
import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { useSearchParams } from 'react-router-dom';
import { useTranslation } from 'react-i18next';
import {
  HumanFormViewer,
  isHumanForm,
  message,
  useAuth,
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
import { isRunActive } from '@shared/lib/ACTIVE_RUN_STATUSES';
import {
  buildFlowNodeMeta,
  encodeBase64Utf8,
  formatGateAssigneeRoleCopy,
  resolveGateActionLabel,
} from './productPipelineHelpers';
import { useProductPipelineDerived } from './useProductPipelineDerived';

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
  canSubmitInput: boolean;
  canApproveGate: boolean;
  gatePermissionsError: Error | null;
  gatePermissionsLoading: boolean;
  gateDraftIdentity: string;
  reloadGatePermissions: () => void;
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
  launchRepositories: { alias: string; repo_url: string; default_branch: string }[];
  setLaunchRepoAlias: (alias: string) => void;
  launchConfirmOpen: boolean;
  setLaunchConfirmOpen: (open: boolean) => void;
  openLaunchConfirmation: () => void;
  confirmLaunch: () => Promise<void>;
}

export function useProductPipeline(): ProductPipelineState {
  const modal = usePermissionModal();
  const { t } = useTranslation();
  const [searchParams, setSearchParams] = useSearchParams();
  const { user, token, roleCatalog } = useAuth();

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
  const runtimeSelectionRef = useRef<{ runId: string | null }>({ runId: null });
  const selectRun = useCallback((runId: string | null) => {
    // A new selection invalidates pending responses, even when returning to the same run.
    runtimeSelectionRef.current = { runId };
    setActiveRunId(runId);
  }, []);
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
  // Выбранный для запуска репозиторий (alias). null → берётся первый репозиторий
  // проекта (паритет с v1). Селектор в launch-модале переключает это значение,
  // когда у проекта больше одного репозитория.
  const [launchRepoAlias, setLaunchRepoAlias] = useState<string | null>(null);

  const runIdFromQuery = searchParams.get('runId');

  const clearTimers = useCallback(() => {
    if (stopResetTimerRef.current) {
      window.clearTimeout(stopResetTimerRef.current);
      stopResetTimerRef.current = null;
    }
  }, []);

  const clearRunRuntime = useCallback(() => {
    selectRun(null);
    setActiveRun(null);
    setRunNodes([]);
    setFlowNodeTitlesById({});
    setFlowNodeOrder([]);
    setElapsedNowMs(Date.now());
  }, [selectRun]);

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
          message.errorFrom(result.loadError as Error, t('pipeline.failedLoadProjectsFlows'));
        }
      })
      .catch((err) => {
        if (!active) return;
        setProjects([]);
        setFlows([]);
        setSelectedProject(null);
        setSelectedFlow(null);
        message.errorFrom(err as Error, t('pipeline.failedLoadProjectsFlows'));
      });
    return () => {
      active = false;
    };
  }, [t]);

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
      runtimeSelectionRef.current = { runId: null };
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
    selectRun(runIdFromQuery);
    setActiveRun(null);
    setRunNodes([]);
    setFlowNodeTitlesById({});
    setFlowNodeOrder([]);
    writeLastRunId(runIdFromQuery);
  }, [activeRunId, clearTimers, runIdFromQuery, selectRun, stopping]);

  const loadRunRuntime = useCallback(
    async (runId: string | null, opts: { silent?: boolean } = {}): Promise<void> => {
      const selection = runtimeSelectionRef.current;
      if (!runId || runId !== selection.runId) {
        return;
      }
      try {
        const [runResult, nodeResult] = await Promise.allSettled([
          getRun(runId),
          getRunNodes(runId),
        ]);
        if (runtimeSelectionRef.current !== selection) return;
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
          message.errorFrom(errors[0] as Error, t('pipeline.failedLoadRunData'));
        }
      } catch (err) {
        if (runtimeSelectionRef.current === selection && !opts.silent) {
          message.errorFrom(err as Error, t('pipeline.failedLoadRunData'));
        }
      }
    },
    [t],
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
    const shouldPoll = activeRun?.status === undefined || isRunActive(activeRun?.status);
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
      message.warning(t('pipeline.selectProjectAndFlow'));
      return;
    }
    const project = projects.find((item) => item.id === selectedProject);
    // Порт repository-handling из ProductPipelineMvp.jsx:365-368,589-597:
    // всегда отправляем alias первого репозитория проекта и блокируем запуск без репозитория.
    const repos = projectRepositories(project);
    const launchRepo =
      (launchRepoAlias ? repos.find((r) => r.alias === launchRepoAlias) : undefined) ?? repos[0];
    if (!launchRepo?.alias) {
      message.warning(t('pipeline.noRepositoryConfigured'));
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
        throw new Error(t('pipeline.runIdMissing'));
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
      selectRun(runId);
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
      message.errorFrom(err as Error, t('pipeline.failedStartRun'));
    }
  }, [
    clearRunRuntime,
    clearTimers,
    flows,
    launchRepoAlias,
    loadRunRuntime,
    projects,
    selectedFlow,
    selectedProject,
    selectRun,
    setSearchParams,
    t,
    task,
  ]);

  const derived = useProductPipelineDerived({
    activeRun,
    runNodes,
    flowNodeTitlesById,
    flowNodeOrder,
    projects,
    elapsedNowMs,
    user,
    roleDescriptors: roleCatalog?.roles,
    actorSession: token || undefined,
  });
  const { isFlowFinished, hasHumanGate } = derived;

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
  const launchRepositories = useMemo(
    () => projectRepositories(selectedProjectRecord),
    [selectedProjectRecord],
  );
  const launchRepository = useMemo(() => {
    const list = launchRepositories;
    if (list.length === 0) return null;
    const picked = launchRepoAlias ? list.find((r) => r.alias === launchRepoAlias) : undefined;
    return picked ?? list[0] ?? null;
  }, [launchRepositories, launchRepoAlias]);
  const [launchConfirmOpen, setLaunchConfirmOpen] = useState(false);

  const openLaunchConfirmation = useCallback(() => {
    if (!task.trim()) {
      return;
    }
    const flowRecord = flows.find((item) => item.flow_id === selectedFlow);
    if (!selectedProject || !selectedFlow || !flowRecord?.canonical_name) {
      message.warning(t('pipeline.selectProjectAndFlow'));
      return;
    }
    if (!launchRepository?.alias) {
      message.warning(t('pipeline.noRepositoryConfigured'));
      return;
    }
    setLaunchConfirmOpen(true);
  }, [flows, launchRepository, selectedFlow, selectedProject, t, task]);

  // Поведенческий фикс: модалка остаётся открытой во время запуска (startRunFn
  // переводит launching=true → confirmLoading отрисуется), закрывается после.
  // Раньше setLaunchConfirmOpen(false) шёл до await → confirmLoading был мёртв.
  const confirmLaunch = useCallback(async (): Promise<void> => {
    await startRunFn();
    setLaunchConfirmOpen(false);
  }, [startRunFn]);

  const stopRun = useCallback(() => {
    if (stopping) {
      return;
    }
    launchAttemptRef.current += 1;
    clearTimers();
    message.success({
      key: 'product-pipeline-run-cancelled',
      message: t('pipeline.runCancelled'),
      duration: 2,
    });
    if (activeRunId && activeRun && isRunActive(activeRun.status)) {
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
  }, [activeRun, activeRunId, clearRunRuntime, clearTimers, setSearchParams, stopping, t]);

  const requestStopRun = useCallback(() => {
    if (stopping || isFlowFinished) {
      return;
    }
    modal.confirm({
      title: t('pipeline.cancelFlowTitle'),
      content: t('pipeline.cancelFlowContent'),
      okText: t('pipeline.cancelFlow'),
      okButtonProps: { danger: true },
      cancelText: t('pipeline.keepRunning'),
      onOk: stopRun,
    });
  }, [isFlowFinished, modal, stopRun, stopping, t]);

  // Live-run derived state (currentNode/status/gate/elapsed) — в useProductPipelineDerived.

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
    currentNodeTitle: derived.currentNodeTitle,
    currentProjectName: derived.currentProjectName,
    statusText: derived.statusText,
    elapsedRunTimeLabel: derived.elapsedRunTimeLabel,
    hasHumanGate,
    showsInlineHumanInputPanel: derived.showsInlineHumanInputPanel,
    showsInlineGatePanel: derived.showsInlineGatePanel,
    currentGate: derived.currentGate,
    canSubmitInput: derived.canSubmitInput,
    canApproveGate: derived.canApproveGate,
    gatePermissionsError: derived.gatePermissionsError,
    gatePermissionsLoading: derived.gatePermissionsLoading,
    gateDraftIdentity: derived.gateDraftIdentity,
    reloadGatePermissions: derived.reloadGatePermissions,
    loadRunRuntime,
    encodeBase64Utf8,
    resolveGateActionLabel,
    formatGateAssigneeRoleCopy: (role: string) => formatGateAssigneeRoleCopy(role, roleCatalog?.roles),
    isFlowFinished,
    progressMessageIndex,
    selectedProjectRecord,
    selectedFlowRecord,
    launchRepository,
    launchRepositories,
    setLaunchRepoAlias,
    launchConfirmOpen,
    setLaunchConfirmOpen,
    openLaunchConfirmation,
    confirmLaunch,
  };
}

// Реэкспорты для UI-стадий:
export { HumanFormViewer, isHumanForm, validateHumanForm };
export { submitGateInput, approveGate };
export type { GateSubmitInputArtifact };
