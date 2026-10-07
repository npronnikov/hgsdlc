/**
 * Срез 1/3 useGate: загрузка run/gate/changes + workbench-refreshKey + базовые
 * derived-флаги гейта (isInput/isApproval/takeover/session-mode/...) + selection/viewed tracking.
 *
 * Чисто state-слой. Сетевые вызовы делегированы в api/gateApi.ts. Rework-политика, comments,
 * buffer и takeover-comment живут в useGateBuffer; мутации и chat — в useGateActions.
 */

import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { isPlatformOperator, message, useAuth, type AuthUser } from '@shared/index';
import { matchesAnyEditablePath, normalizeFocusFilePath } from '@domains/runtime/code';
import { loadRun, loadGateChanges } from '../api/gateApi';
import {
  artifactEditablePath,
  formatGateAssigneeRoleLabel,
  takeoverModeLabel,
} from '../model/gateUtils';
import type {
  Gate,
  GateArtifact,
  GateChange,
  GateChangesSummary,
  GateRun,
  TakeoverReview,
} from '../model/types';

const EMPTY_SUMMARY: GateChangesSummary = {
  files_changed: 0,
  added_lines: 0,
  removed_lines: 0,
  status_label: '—',
};

export interface UseGateRunArgs {
  runId?: string | null;
  gateId?: string | null;
  /** Вызывается, когда гейт стал неактивным (порт goBack = () => onResolved?.() из v1). */
  onResolved?: () => void | Promise<void>;
}

export interface UseGateRunResult {
  // данные
  run: GateRun | null;
  gate: Gate | null;
  changes: GateChange[];
  runScopeChanges: GateChange[];
  summary: GateChangesSummary;
  takeoverReview: TakeoverReview;
  focusFilePath: string;
  loading: boolean;
  workbenchRefreshKey: number;
  // базовые производные
  isInput: boolean;
  isApproval: boolean;
  canUseRework: boolean;
  isTakeoverInProgress: boolean;
  canStartTakeover: boolean;
  canContinueTakeover: boolean;
  isGateWaitingForAnotherRole: boolean;
  gateRoleWarningText: string;
  gateAssigneeRoleLabel: string;
  gateActionLabel: string;
  editableArtifacts: GateArtifact[];
  editablePaths: string[];
  requiredPaths: string[];
  userInstructions: string;
  takeoverPayload: Record<string, unknown>;
  activeTakeoverMode: string;
  activeTakeoverModeLabel: string;
  isIsolatedAttemptSessionMode: boolean;
  isSharedRunSessionMode: boolean;
  reworkDiscardUnavailableReason: string;
  reworkDiscardAvailable: boolean;
  // selection / viewed
  selectedPath: string;
  setSelectedPath: (path: string) => void;
  viewedFiles: Set<string>;
  viewedCount: number;
  totalFiles: number;
  handleViewedChange: (paths: string[], total: number) => void;
  // refresh
  refresh: () => Promise<void>;
  // утилиты для buffer/selection derived
  selectedEditable: GateArtifact | null;
  selectedIsEditable: boolean;
  setRunAndGate: (run: GateRun | null, gate: Gate | null) => void;
}

export function useGateRun({ runId, gateId, onResolved }: UseGateRunArgs): UseGateRunResult {
  const { t } = useTranslation();
  const { user, loading: authLoading } = useAuth();

  const [run, setRun] = useState<GateRun | null>(null);
  const [gate, setGate] = useState<Gate | null>(null);
  const [changes, setChanges] = useState<GateChange[]>([]);
  const [runScopeChanges, setRunScopeChanges] = useState<GateChange[]>([]);
  const [summary, setSummary] = useState<GateChangesSummary>({ ...EMPTY_SUMMARY });
  const [takeoverReview, setTakeoverReview] = useState<TakeoverReview>({
    baseHeadSha: '',
    headSha: '',
  });
  const [focusFilePath, setFocusFilePath] = useState('');
  const [viewedFiles, setViewedFiles] = useState<Set<string>>(new Set());
  const [viewedTotal, setViewedTotal] = useState(0);
  const [selectedPath, setSelectedPath] = useState('');
  const [loading, setLoading] = useState(false);
  // Гейт не поллит: workbench перечитывает changes/diff, когда бампаем refreshKey (после refresh()).
  const [workbenchRefreshKey, setWorkbenchRefreshKey] = useState(0);

  const isInput = gate?.gate_kind === 'human_input';
  const isApproval = gate?.gate_kind === 'human_approval';
  const gateAssigneeRole = String(gate?.assignee_role || '').trim();
  const gateAssigneeRoleLabel = formatGateAssigneeRoleLabel(gateAssigneeRole);
  const gateActionLabel = isInput ? 'input' : 'approval';
  const userRoles: string[] = Array.isArray((user as AuthUser | null)?.roles)
    ? ((user as AuthUser | null)!.roles as unknown as string[])
    : [];
  const isGateWaitingForAnotherRole =
    !authLoading &&
    !!gateAssigneeRole &&
    !isPlatformOperator(user) &&
    !userRoles.includes(gateAssigneeRole);
  const gateRoleWarningText = t('gate.waitingForRoleAction', {
    role: gateAssigneeRoleLabel,
    action: t(isInput ? 'gate.actionInput' : 'gate.actionApproval'),
  });
  const canUseRework = isInput || isApproval;
  const reworkDiscardUnavailableReason =
    (gate?.payload?.rework_discard_unavailable_reason as string) || '';
  const runAiSessionMode = (run?.ai_session_mode as string | null) || null;
  const isIsolatedAttemptSessionMode = runAiSessionMode === 'isolated_attempt_sessions';
  const isSharedRunSessionMode = runAiSessionMode === 'shared_run_session';
  const reworkDiscardAvailable = gate?.payload?.rework_discard_available === true;
  const userInstructions = (gate?.payload?.user_instructions as string) || '';
  const takeoverPayload: Record<string, unknown> =
    gate?.payload && typeof gate.payload === 'object' && !Array.isArray(gate.payload)
      ? (gate.payload as Record<string, unknown>)
      : {};
  const activeTakeoverMode = String((takeoverPayload.takeover_mode as string) || '').trim() || 'ide';
  const activeTakeoverModeLabel = takeoverModeLabel(activeTakeoverMode);
  const isTakeoverInProgress =
    gate?.status === 'takeover_in_progress' || run?.status === 'human_takeover';
  const canStartTakeover =
    isApproval && gate?.status === 'awaiting_decision' && run?.status === 'waiting_gate';
  const canContinueTakeover = isApproval && isTakeoverInProgress;

  const editableArtifacts = useMemo<GateArtifact[]>(
    () =>
      Array.isArray(gate?.payload?.human_input_artifacts)
        ? gate!.payload!.human_input_artifacts!
        : [],
    // eslint-disable-next-line react-hooks/exhaustive-deps
    [gate?.payload?.human_input_artifacts],
  );
  const editablePaths = useMemo<string[]>(
    () => editableArtifacts.map((artifact) => artifactEditablePath(artifact)).filter(Boolean),
    [editableArtifacts],
  );
  const requiredPaths = useMemo<string[]>(
    () =>
      editableArtifacts
        .filter((artifact) => artifact && artifact.required)
        .map((artifact) => artifactEditablePath(artifact))
        .filter(Boolean),
    [editableArtifacts],
  );

  const selectedEditable = useMemo<GateArtifact | null>(() => {
    if (!isInput || !selectedPath) {
      return null;
    }
    return (
      editableArtifacts.find((artifact) =>
        matchesAnyEditablePath(selectedPath, [artifactEditablePath(artifact)]),
      ) || null
    );
  }, [editableArtifacts, isInput, selectedPath]);
  const selectedIsEditable = !!selectedEditable;

  const handleViewedChange = useCallback((viewedPathsArr: string[], total: number) => {
    setViewedFiles(new Set(viewedPathsArr));
    setViewedTotal(total);
  }, []);

  const viewedCount = viewedFiles.size;
  const totalFiles = viewedTotal;

  const mountedRef = useRef(true);
  useEffect(() => {
    mountedRef.current = true;
    return () => {
      mountedRef.current = false;
    };
  }, []);
  // Зеркала пропсов и эпоха запросов refresh(): see guard в refresh ниже.
  const refreshEpochRef = useRef(0);
  const runIdRef = useRef(runId);
  const gateIdRef = useRef(gateId);
  runIdRef.current = runId;
  gateIdRef.current = gateId;

  const refresh = useCallback(async () => {
    if (!runId || !gateId) {
      // Пропсы стали невалидными (gateId/runId исчез): инвалидируем in-flight запрос и
      // сами снимаем loading — нового запроса не будет, а stale-ответ свой finally пропустит.
      refreshEpochRef.current += 1;
      setLoading(false);
      return;
    }
    // Guard от устаревшего ответа: панель может пережить смену рана (keep-alive табов,
    // транзитный коммит до сброса run у хоста) или размонтироваться, пока запрос в полёте.
    // Ответ чужого запроса не показывает тост «гейт не активен» и не дёргает onResolved —
    // оба действия легальны только для актуального запроса актуальной панели.
    const requestEpoch = ++refreshEpochRef.current;
    const requestRunId = runId;
    const requestGateId = gateId;
    const isStaleResponse = (): boolean => (
      !mountedRef.current
      || requestEpoch !== refreshEpochRef.current
      || runIdRef.current !== requestRunId
      || gateIdRef.current !== requestGateId
    );
    setLoading(true);
    try {
      const runData = await loadRun(runId);
      if (isStaleResponse()) {
        return;
      }
      const currentGate = (runData as { current_gate?: Gate }).current_gate;
      if (!currentGate || currentGate.gate_id !== gateId) {
        message.warning(t('gate.gateNoLongerActive'));
        // Порт useGate.js:230-234 — увести пользователя с устаревшего гейта
        // (standalone-страница → навигация назад; compact-панель → reload + graph-tab).
        await onResolved?.();
        return;
      }
      setRun(runData);
      setGate(currentGate);
      const currentAssigneeRole = String(currentGate?.assignee_role || '').trim();
      const currentUserRoles: string[] = Array.isArray((user as AuthUser | null)?.roles)
        ? ((user as AuthUser | null)!.roles as unknown as string[])
        : [];
      const gateBelongsToAnotherRole =
        !authLoading &&
        !!currentAssigneeRole &&
        !isPlatformOperator(user) &&
        !currentUserRoles.includes(currentAssigneeRole);
      if (gateBelongsToAnotherRole) {
        setChanges([]);
        setRunScopeChanges([]);
        setSummary({ ...EMPTY_SUMMARY });
        setTakeoverReview({ baseHeadSha: '', headSha: '' });
        setSelectedPath('');
        setFocusFilePath('');
        return;
      }
      const changesData = await loadGateChanges(gateId);
      if (isStaleResponse()) {
        return;
      }
      setChanges(changesData.git_changes || []);
      setRunScopeChanges(changesData.run_scope_changes || []);
      setSummary(changesData.git_summary || { ...EMPTY_SUMMARY });
      setTakeoverReview({
        baseHeadSha: changesData.review_base_head_sha || '',
        headSha: changesData.review_head_sha || '',
      });
      setFocusFilePath(
        normalizeFocusFilePath(changesData.focus_file_path, changesData.git_changes || []),
      );
      // Гейт не поллит — заставляем workbench перечитать changes/diff после ручного refresh().
      setWorkbenchRefreshKey((prev) => prev + 1);
    } catch (err) {
      // Ошибка устаревшего запроса — не новость для пользователя: панель уже
      // переехала на другой ран/гейт или размонтирована.
      if (!isStaleResponse()) {
        message.errorFrom(err, t('gate.loadGateFailed'));
      }
    } finally {
      // Флаг loading принадлежит последнему запросу: устаревший его не трогает.
      if (!isStaleResponse()) {
        setLoading(false);
      }
    }
  }, [authLoading, gateId, onResolved, runId, t, user]);

  useEffect(() => {
    void refresh();
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [runId, gateId]);

  const setRunAndGate = useCallback((nextRun: GateRun | null, nextGate: Gate | null) => {
    setRun(nextRun);
    setGate(nextGate);
  }, []);

  return {
    run,
    gate,
    changes,
    runScopeChanges,
    summary,
    takeoverReview,
    focusFilePath,
    loading,
    workbenchRefreshKey,
    isInput,
    isApproval,
    canUseRework,
    isTakeoverInProgress,
    canStartTakeover,
    canContinueTakeover,
    isGateWaitingForAnotherRole,
    gateRoleWarningText,
    gateAssigneeRoleLabel,
    gateActionLabel,
    editableArtifacts,
    editablePaths,
    requiredPaths,
    userInstructions,
    takeoverPayload,
    activeTakeoverMode,
    activeTakeoverModeLabel,
    isIsolatedAttemptSessionMode,
    isSharedRunSessionMode,
    reworkDiscardUnavailableReason,
    reworkDiscardAvailable,
    selectedPath,
    setSelectedPath,
    viewedFiles,
    viewedCount,
    totalFiles,
    handleViewedChange,
    refresh,
    selectedEditable,
    selectedIsEditable,
    setRunAndGate,
  };
}
