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
import { type ChangeEvent, createElement, useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { useSearchParams } from 'react-router-dom';
import { Input } from 'antd';
import { useTranslation } from 'react-i18next';
import {
  HumanFormViewer,
  isHumanForm,
  message,
  ApiRequestError,
  TESTIDS,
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
  startProfileRun,
  cancelRun,
  getRun,
  getRunNodes,
  submitGateInput,
  approveGate,
  projectRepositories,
} from '../api';
import { fetchProjectLaunchProfiles, type ProjectLaunchProfile } from '@domains/runtime/run-launch';
import { isRunActive } from '@shared/lib/ACTIVE_RUN_STATUSES';
import { useRunPolling } from '@shared/lib/useRunPolling';
import { useRunEventFeed } from '@shared/lib/useRunEventFeed';
import type { RunProjection } from '@shared/lib/runEventFeed';
import { mergeAttemptProjections, mergeRunProjection, runDetailChanged } from '@shared/lib/runEventProjection';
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
  profiles: ProjectLaunchProfile[];
  profilesLoading: boolean;
  profilesError: boolean;
  selectedProfileId: string | null;
  setSelectedProfileId: (value: string | null) => void;
  selectedProfile: ProjectLaunchProfile | undefined;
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
  launchRepository: { alias: string; repo_url: string; default_branch: string } | null;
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
  // запрос отмены уже ушёл: пока он не вернулся, второй не отправляется
  const cancelPendingRef = useRef(false);

  const [state, setState] = useState<AppState>(APP_STATES.IDLE);
  const [task, setTask] = useState('');
  const [projects, setProjects] = useState<PipelineProject[]>([]);
  const [flows, setFlows] = useState<PipelineFlow[]>([]);
  const [selectedProject, setSelectedProjectState] = useState<string | null>(null);
  const selectedProjectRef = useRef<string | null>(null);
  const [profiles, setProfiles] = useState<ProjectLaunchProfile[]>([]);
  const [profilesLoading, setProfilesLoading] = useState(false);
  const [profilesError, setProfilesError] = useState(false);
  const [selectedProfileId, setSelectedProfileId] = useState<string | null>(null);
  const setSelectedProject = useCallback((value: string | null) => {
    selectedProjectRef.current = value;
    setSelectedProjectState(value);
    setSelectedProfileId(null);
    setProfiles([]);
    setProfilesLoading(Boolean(value));
    setProfilesError(false);
  }, []);

  const [activeRunId, setActiveRunId] = useState<string | null>(null);
  const stream = useRunEventFeed(activeRunId ? { runIds: [activeRunId] } : null);
  const streamRef = useRef(stream);
  streamRef.current = stream;
  const observedProjection = useRef<RunProjection>();
  const richRunRequest = useRef<AbortController | null>(null);
  const runReadSequence = useRef(0);
  const committedRunRead = useRef(0);
  const runtimeSelectionRef = useRef<{ runId: string | null }>({ runId: null });
  const runtimeRequestRef = useRef<AbortController | null>(null);
  const selectRun = useCallback((runId: string | null) => {
    runtimeRequestRef.current?.abort();
    runtimeRequestRef.current = null;
    richRunRequest.current?.abort();
    observedProjection.current = undefined;
    // A new selection invalidates pending responses, even when returning to the same run.
    runtimeSelectionRef.current = { runId };
    setActiveRunId(runId);
  }, []);
  const [activeRun, setActiveRun] = useState<RunRecord | null>(null);
  const activeRunRef = useRef(activeRun);
  activeRunRef.current = activeRun;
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
        setSelectedProjectState((current) => {
          const next = current && result.projects.some((item) => item.id === current)
            ? current : (result.projects[0]?.id || null);
          selectedProjectRef.current = next;
          return next;
        });
        if (result.loadError) {
          message.errorFrom(result.loadError as Error, t('pipeline.failedLoadProjectsFlows'));
        }
      })
      .catch((err) => {
        if (!active) return;
        setProjects([]);
        setFlows([]);
        setSelectedProjectState(null);
        selectedProjectRef.current = null;
        message.errorFrom(err as Error, t('pipeline.failedLoadProjectsFlows'));
      });
    return () => {
      active = false;
    };
  }, [t]);

  useEffect(() => {
    if (!selectedProject) {
      setProfiles([]);
      setProfilesLoading(false);
      return;
    }
    let active = true;
    setProfilesLoading(true);
    setProfilesError(false);
    fetchProjectLaunchProfiles(selectedProject)
      .then((items) => {
        if (!active) return;
        setProfiles(items.filter((item) => item.shared_with_product_owner));
      })
      .catch(() => {
        if (!active) return;
        setProfiles([]);
        setProfilesError(true);
      })
      .finally(() => { if (active) setProfilesLoading(false); });
    return () => { active = false; };
  }, [selectedProject]);

  const selectedProfile = useMemo(() => profiles.find((item) => item.id === selectedProfileId),
    [profiles, selectedProfileId]);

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
      runtimeRequestRef.current?.abort();
      richRunRequest.current?.abort();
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
    async (runId: string | null, opts: { silent?: boolean; signal?: AbortSignal } = {}): Promise<void> => {
      const selection = runtimeSelectionRef.current;
      const scope = streamRef.current.scopeKey;
      const invalidated = streamRef.current.invalidated;
      if (!runId || runId !== selection.runId || opts.signal?.aborted) {
        return;
      }
      if (opts.signal && runtimeRequestRef.current && !runtimeRequestRef.current.signal.aborted) return;
      runtimeRequestRef.current?.abort();
      const request = new AbortController();
      runtimeRequestRef.current = request;
      const runRead = ++runReadSequence.current;
      const abort = () => request.abort();
      opts.signal?.addEventListener('abort', abort, { once: true });
      try {
        const [runResult, nodeResult] = await Promise.allSettled([
          getRun(runId, request.signal),
          getRunNodes(runId, request.signal),
        ]);
        if (runtimeSelectionRef.current !== selection || request.signal.aborted || streamRef.current.scopeKey !== scope
            || (streamRef.current.invalidated && !invalidated)) return;
        const feed = streamRef.current;
        const projection = feed.ready ? feed.runs.find((item) => item.runId === runId) : undefined;
        if (feed.ready && !projection) {
          setActiveRun(null);
          setRunNodes([]);
          return;
        }
        const errors: unknown[] = [];
        if (runResult.status === 'fulfilled') {
          if (runRead >= committedRunRead.current) {
            committedRunRead.current = runRead;
            setActiveRun(projection ? mergeRunProjection<RunRecord>(runResult.value, projection) : runResult.value || null);
          }
        } else {
          errors.push(runResult.reason);
        }
        if (nodeResult.status === 'fulfilled') {
          const nodes = Array.isArray(nodeResult.value) ? nodeResult.value : [];
          setRunNodes(projection ? mergeAttemptProjections(nodes, projection) : nodes);
        } else {
          errors.push(nodeResult.reason);
        }
        if (!opts.silent && errors.length === 2) {
          message.errorFrom(errors[0] as Error, t('pipeline.failedLoadRunData'));
        }
      } catch (err) {
        if (runtimeSelectionRef.current === selection && !request.signal.aborted && !opts.silent) {
          message.errorFrom(err as Error, t('pipeline.failedLoadRunData'));
        }
      } finally {
        opts.signal?.removeEventListener('abort', abort);
        if (runtimeRequestRef.current === request) runtimeRequestRef.current = null;
      }
    },
    [t],
  );

  useEffect(() => {
    if (stream.invalidated) {
      runtimeRequestRef.current?.abort();
      richRunRequest.current?.abort();
      setActiveRun(null);
      setRunNodes([]);
      observedProjection.current = undefined;
      return;
    }
    if (!activeRunId || !stream.ready) return;
    const projection = stream.runs.find((item) => item.runId === activeRunId);
    if (!projection) {
      setActiveRun(null);
      setRunNodes([]);
      richRunRequest.current?.abort();
      return;
    }
    const previous = observedProjection.current;
    observedProjection.current = projection;
    setActiveRun((current) => mergeRunProjection<RunRecord>(current, projection));
    setRunNodes((current) => mergeAttemptProjections(current, projection));
    // The inline form requires the authorized rich gate payload; its version changes independently of Run status.
    const currentGate = activeRunRef.current?.current_gate;
    const needsInitialGate = !previous && projection.currentGate != null
      && (currentGate?.gate_id !== projection.currentGate.gateId
        || currentGate.resource_version !== projection.currentGate.resourceVersion || currentGate.event_payload_pending === true);
    if (!needsInitialGate && !runDetailChanged(previous, projection)) return;
    richRunRequest.current?.abort();
    const controller = new AbortController();
    richRunRequest.current = controller;
    const runRead = ++runReadSequence.current;
    const selection = runtimeSelectionRef.current;
    const scope = stream.scopeKey;
    void getRun(activeRunId, controller.signal).then((run) => {
      if (controller.signal.aborted || runtimeSelectionRef.current !== selection || streamRef.current.scopeKey !== scope) return;
      const latest = streamRef.current;
      const current = latest.ready ? latest.runs.find((item) => item.runId === activeRunId) : undefined;
      if (current && runRead >= committedRunRead.current) {
        committedRunRead.current = runRead;
        setActiveRun(mergeRunProjection<RunRecord>(run, current));
      }
    }).catch(() => undefined);
  }, [stream.invalidated, stream.ready, stream.runs, stream.scopeKey, activeRunId]);

  useRunPolling((signal) => loadRunRuntime(activeRunId, { silent: true, signal }), [activeRunId, t, stream.scopeKey], {
    enabled: Boolean(activeRunId && isRunningFlow),
    intervalMs: 5000,
    repeat: !stream.ready && (activeRun?.status === undefined || isRunActive(activeRun?.status)),
  });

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
    if (!selectedProject || !selectedProfile) {
      message.warning(t('pipeline.selectProjectAndProfile'));
      return;
    }
    const project = projects.find((item) => item.id === selectedProject);
    // Проверяем сохранённый для конфигурации репозиторий перед запросом.
    const repos = projectRepositories(project);
    const launchRepo = repos.find((r) => r.alias === selectedProfile.product_owner_repository_alias);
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
      const { runResponse, flowDetails } = await startProfileRun({
        projectId: selectedProject,
        profile: selectedProfile,
        flow: flows.find((item) => item.canonical_name === selectedProfile.flow_canonical_name),
        task,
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
      if (err instanceof ApiRequestError && (err.status === 409 || err.status === 404)) {
        setSelectedProfileId(null);
        void fetchProjectLaunchProfiles(selectedProject).then((items) => {
          if (selectedProjectRef.current !== selectedProject) return;
          setProfiles(items.filter((item) => item.shared_with_product_owner));
        }).catch(() => {
          if (selectedProjectRef.current !== selectedProject) return;
          setProfiles([]);
          setProfilesError(true);
        });
      }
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
    loadRunRuntime,
    projects,
    selectedProfile,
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
  const launchRepository = useMemo(() => {
    if (!selectedProfile?.product_owner_repository_alias) return null;
    return projectRepositories(selectedProjectRecord)
      .find((repo) => repo.alias === selectedProfile.product_owner_repository_alias) ?? null;
  }, [selectedProjectRecord, selectedProfile]);
  const [launchConfirmOpen, setLaunchConfirmOpen] = useState(false);

  const openLaunchConfirmation = useCallback(() => {
    if (!task.trim()) {
      return;
    }
    if (!selectedProject || !selectedProfile) {
      message.warning(t('pipeline.selectProjectAndProfile'));
      return;
    }
    if (!launchRepository?.alias) {
      message.warning(t('pipeline.noRepositoryConfigured'));
      return;
    }
    setLaunchConfirmOpen(true);
  }, [launchRepository, selectedProfile, selectedProject, t, task]);

  // Поведенческий фикс: модалка остаётся открытой во время запуска (startRunFn
  // переводит launching=true → confirmLoading отрисуется), закрывается после.
  // Раньше setLaunchConfirmOpen(false) шёл до await → confirmLoading был мёртв.
  const confirmLaunch = useCallback(async (): Promise<void> => {
    await startRunFn();
    setLaunchConfirmOpen(false);
  }, [startRunFn]);

  // отменяет запуск и говорит, принял ли сервер отмену: успех сообщает ответ сервера, а не нажатие кнопки
  const stopRun = useCallback(async (comment?: string): Promise<boolean> => {
    if (stopping || cancelPendingRef.current) {
      return false;
    }
    if (activeRunId && activeRun && isRunActive(activeRun.status)) {
      cancelPendingRef.current = true;
      try {
        await cancelRun(activeRunId, comment);
      } catch (err) {
        // отказ не глотается: запуск продолжает идти, а введённый комментарий остаётся в открытом диалоге
        message.errorFrom(err, t('pipeline.cancelRunFailed'));
        return false;
      } finally {
        cancelPendingRef.current = false;
      }
    }
    launchAttemptRef.current += 1;
    clearTimers();
    message.success({
      key: 'product-pipeline-run-cancelled',
      message: t('pipeline.runCancelled'),
      duration: 2,
    });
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
    return true;
  }, [activeRun, activeRunId, clearRunRuntime, clearTimers, setSearchParams, stopping, t]);

  const requestStopRun = useCallback(() => {
    if (stopping || isFlowFinished) {
      return;
    }
    // комментарий читается в момент подтверждения: у диалога подтверждения нет своей формы
    let comment = '';
    // диалог закрывается только по принятой сервером отмене: при отказе комментарий остаётся в поле
    const dialog = modal.confirm({
      title: t('pipeline.cancelFlowTitle'),
      content: createElement(
        'div',
        null,
        createElement('p', null, t('pipeline.cancelFlowContent')),
        createElement(Input, {
          'data-testid': TESTIDS.pipeline.cancelComment,
          maxLength: 500,
          autoComplete: 'off',
          placeholder: t('pipeline.cancelFlowCommentPlaceholder'),
          'aria-label': t('pipeline.cancelFlowCommentLabel'),
          onChange: (event: ChangeEvent<HTMLInputElement>) => { comment = event.target.value; },
        }),
      ),
      okText: t('pipeline.cancelFlow'),
      okButtonProps: { danger: true },
      cancelText: t('pipeline.keepRunning'),
      onOk: (close: () => void) => {
        dialog.update({ okButtonProps: { danger: true, loading: true } });
        void stopRun(comment).then((stopped) => {
          if (stopped) {
            close();
            return;
          }
          dialog.update({ okButtonProps: { danger: true, loading: false } });
        });
      },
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
    profiles,
    profilesLoading,
    profilesError,
    selectedProfileId,
    setSelectedProfileId,
    selectedProfile,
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
    launchRepository,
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
