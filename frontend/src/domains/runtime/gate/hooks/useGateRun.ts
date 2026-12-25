/**
 * Срез 1/3 useGate: загрузка run/gate/changes + workbench-refreshKey + базовые
 * derived-флаги гейта (isInput/isApproval/takeover/session-mode/...) + selection/viewed tracking.
 *
 * Чисто state-слой. Сетевые вызовы делегированы в api/gateApi.ts. Rework-политика, comments,
 * buffer и takeover-comment живут в useGateBuffer; мутации и chat — в useGateActions.
 */

import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { useGateReadBarrier } from './useGateReadBarrier';
import { useTranslation } from 'react-i18next';
import { message, useAuth, useRunSectionRefresh } from '@shared/index';
import { matchesAnyEditablePath, normalizeFocusFilePath } from '@domains/runtime/code';
import { loadRun, loadRunGates, loadGateChanges, loadInputGatePermissions } from '../api/gateApi';
import {
  artifactEditablePath,
  formatGateAssigneeRoleLabel,
  takeoverModeLabel,
} from '../model/gateUtils';
import type {
  Gate,
  InputGatePermissions,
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
  active?: boolean;
  /** Non-current input resolves as before; approval read refresh retains selected history. */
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
  readInvalidated: boolean;
  // базовые производные
  isInput: boolean;
  isApproval: boolean;
  canUseRework: boolean;
  canSubmitInput: boolean;
  canViewCode: boolean;
  inputCodeReady: boolean;
  inputPermissions: InputGatePermissions | null;
  inputPermissionsError: Error | null;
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

export function useGateRun({ runId, gateId, active = true, onResolved }: UseGateRunArgs): UseGateRunResult {
  const { t } = useTranslation();
  const { user, token, roleCatalog } = useAuth();
  const actorKey = typeof user?.id === "string" ? user.id : user?.username || "";
  const context = JSON.stringify([runId, gateId, actorKey, token]);

  const readableContext = useRef("");
  const selectedContext = useRef(context);
  const contextEpoch = useRef(0);
  if (selectedContext.current !== context) {
    selectedContext.current = context;
    ++contextEpoch.current;
    readableContext.current = "";
  }
  const [permissionRead, setPermissionRead] = useState<{ context: string; epoch: number; value: InputGatePermissions } | null>(null);
  const [inputPermissionsError, setInputPermissionsError] = useState<Error | null>(null);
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
  const [loading, setLoading] = useState(active && !!runId && !!gateId);
  const [readInvalidated, setReadInvalidated] = useState(false);
  // Workbench refreshes only if Gate metadata governing its source changed, or on explicit refresh.
  const [workbenchRefreshKey, setWorkbenchRefreshKey] = useState(0);

  const isInput = gate?.gate_kind === 'human_input';
  const isApproval = gate?.gate_kind === 'human_approval';
  const gateAssigneeRole = String(gate?.assignee_role || '').trim();
  const gateAssigneeRoleLabel = formatGateAssigneeRoleLabel(gateAssigneeRole, roleCatalog?.roles);
  const gateActionLabel = isInput ? 'input' : 'approval';
  const inputPermissions = permissionRead?.context === context && permissionRead.epoch === contextEpoch.current
    && permissionRead.value.gate_id === gateId
    && String(permissionRead.value.gate_version) === String(gate?.resource_version)
    ? permissionRead.value : null;
  const canSubmitInput = isInput && inputPermissions?.permissions?.can_submit === true;
  const canViewCode = isApproval || (isInput && inputPermissions?.permissions?.can_view_code === true);
  const inputCodeReady = isInput && readableContext.current === context;
  const isGateWaitingForAnotherRole = isInput && !canSubmitInput;
  const gateRoleWarningText = t('gate.waitingForRoleAction', {
    role: gateAssigneeRoleLabel,
    action: t(isInput ? 'gate.actionInput' : 'gate.actionApproval'),
  });
  const canUseRework = isApproval || (isInput && inputPermissions?.permissions?.can_rework === true);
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
  // Approval command eligibility is supplied by the selected gate /review GET in useGate.
  const canStartTakeover = false;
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
    return () => { mountedRef.current = false; };
  }, []);

  const selectionRef = useRef(context);
  selectionRef.current = context;
  const refreshSequence = useRef(0);
  const readBarrier = useGateReadBarrier();
  const changesIdentity = useRef<string | null>(null);
  const loadedGateRef = useRef(gate);
  loadedGateRef.current = gate;

  const load = useCallback(async (signal: AbortSignal, forceChanges: boolean, retryOnError: boolean) => {
    if (!runId || !gateId) {
      // Пропсы стали невалидными (gateId/runId исчез): инвалидируем in-flight запрос и
      // сами снимаем loading — нового запроса не будет, а stale-ответ свой finally пропустит.
      refreshSequence.current += 1;
      setLoading(false);
      return;
    }
    const selection = context;
    const epoch = contextEpoch.current;
    const request = ++refreshSequence.current;
    // Ignore late responses after unmount, actor/selection changes, or a newer refresh.
    const isStaleResponse = () => signal.aborted || !mountedRef.current
      || selectionRef.current !== selection
      || epoch !== contextEpoch.current
      || request !== refreshSequence.current;
    if (forceChanges || !loadedGateRef.current) setLoading(true);
    if (forceChanges) setPermissionRead(null);
    setInputPermissionsError(null);
    try {
      const runData = await loadRun(runId, signal);
      if (isStaleResponse()) return;
      const responseRunId = runData.run_id ?? runData.id;
      if (responseRunId && responseRunId !== runId) throw new Error(t('gate.loadGateFailed'));
      const current = runData.current_gate;
      // An already displayed input needs no historical/workspace read to detect resolution.
      const loadedInput = loadedGateRef.current?.gate_id === gateId
        && loadedGateRef.current.gate_kind === 'human_input' ? loadedGateRef.current : null;
      const currentGate = current?.gate_id === gateId ? current
        : loadedInput ?? (await loadRunGates(runId, signal)).find((item) => item.gate_id === gateId);
      if (isStaleResponse()) return;
      if (!currentGate || currentGate.can_open === false) throw new Error(t('gate.gateNotFound'));
      setRun(runData);
      setReadInvalidated(false);
      if (currentGate.gate_kind === 'human_input' && !['awaiting_input', 'failed_validation'].includes(currentGate.status || '')) {
        // Explicitly selected closed input remains readable without publishing its editable form.
        try {
          const permissions = await loadInputGatePermissions(gateId, signal);
          if (isStaleResponse()) return;
          if (permissions.gate_id !== gateId || permissions.run_id !== runId || permissions.gate_kind !== 'human_input') throw new Error(t('gate.loadGateFailed'));
          readableContext.current = permissions.permissions?.can_view_code === true ? selection : '';
          setPermissionRead({ context: selection, epoch, value: permissions });
          setGate({ ...currentGate, status: permissions.phase, resource_version: permissions.gate_version });
          setChanges([]); setRunScopeChanges([]); setSummary({ ...EMPTY_SUMMARY });
          return;
        } catch {
          if (isStaleResponse()) return;
          // An unreadable historical gate follows the existing resolution path below.
        }
      }
      if (currentGate.gate_kind === 'human_input' && (current?.gate_id !== gateId
          || !['awaiting_input', 'failed_validation'].includes(currentGate.status || '') || currentGate.closed_at != null)) {
        // Do not publish an obsolete form, including while onResolved is asynchronous/absent.
        setGate(null);
        setChanges([]);
        setRunScopeChanges([]);
        setSummary({ ...EMPTY_SUMMARY });
        setTakeoverReview({ baseHeadSha: '', headSha: '' });
        setSelectedPath('');
        setFocusFilePath('');
        await onResolved?.();
        return;
      }
      setGate(currentGate);
      let sourceVersion = currentGate.resource_version;
      if (currentGate.gate_kind === 'ai_clarification') return;
      if (currentGate.gate_kind === 'human_input') {
        try {
          const permissions = await loadInputGatePermissions(gateId, signal);
          if (isStaleResponse()) return;
          if (permissions.gate_id !== gateId || permissions.run_id !== runId
              || permissions.gate_kind !== 'human_input') throw new Error(t('gate.loadGateFailed'));
          readableContext.current = permissions.permissions?.can_view_code === true ? selection : "";
          setPermissionRead({ context: selection, epoch, value: permissions });
          setGate({ ...currentGate, status: permissions.phase, resource_version: permissions.gate_version });
          sourceVersion = permissions.gate_version;
          if (permissions.permissions?.can_view_code !== true) {
            changesIdentity.current = null;
            setChanges([]); setRunScopeChanges([]); setSummary({ ...EMPTY_SUMMARY });
            setTakeoverReview({ baseHeadSha: '', headSha: '' }); setFocusFilePath('');
            setWorkbenchRefreshKey((prev) => prev + 1);
            return;
          }
          if (!['awaiting_input', 'failed_validation'].includes(permissions.phase.toLowerCase())) {
            setChanges([]); setRunScopeChanges([]); setSummary({ ...EMPTY_SUMMARY }); return;
          }
        } catch (err) {
          if (!isStaleResponse()) {
            setInputPermissionsError(err as Error);
            setPermissionRead(null);
          }
          if (retryOnError) throw err;
          return;
        }
      }
      if (currentGate.gate_kind === 'human_approval' && ['approved', 'rework_requested', 'cancelled'].includes(currentGate.status || '')) {
        setChanges([]);
        setRunScopeChanges([]);
        setSummary({ ...EMPTY_SUMMARY });
        return;
      }
      const payload = currentGate.payload;
      const diffIdentity = JSON.stringify([selection, currentGate.node_execution_id, currentGate.gate_kind,
        currentGate.status === 'takeover_in_progress', runData.status === 'human_takeover',
        payload?.human_input_artifacts, payload?.takeover_mode, payload?.takeover_branch, payload?.takeover_base_head_sha,
        payload?.review_base_head_sha, payload?.review_base_head_shas, payload?.review_head_sha, payload?.review_head_shas,
        payload?.takeover_snapshot_commit_sha, payload?.takeover_repositories, payload?.takeover_completed_at,
        payload?.takeover_run_scope_baseline, payload?.takeover_completed_repositories, payload?.focus_file_path,
        currentGate.gate_kind === 'human_input' ? sourceVersion : undefined]);
      if (!forceChanges && changesIdentity.current === diffIdentity) return;
      const changesData = await loadGateChanges(gateId, signal);
      if (isStaleResponse()) return;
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
      changesIdentity.current = diffIdentity;
      setWorkbenchRefreshKey((prev) => prev + 1);
    } catch (err) {
      if (!isStaleResponse()) {
        message.errorFrom(err, t('gate.loadGateFailed'));
        if (retryOnError) throw err;
      }
    } finally {
      if (!isStaleResponse()) setLoading(false);
    }
  }, [context, gateId, onResolved, runId, t]);

  const clearReads = useCallback(() => {
    ++refreshSequence.current;
    ++contextEpoch.current;
    readBarrier.cancelManual();
    readableContext.current = '';
    changesIdentity.current = null;
    setRun(null); setGate(null); setPermissionRead(null); setInputPermissionsError(null);
    setReadInvalidated(true);
    setChanges([]); setRunScopeChanges([]); setSummary({ ...EMPTY_SUMMARY });
    setTakeoverReview({ baseHeadSha: '', headSha: '' }); setFocusFilePath('');
    setWorkbenchRefreshKey((prev) => prev + 1);
    setLoading(active && !!runId && !!gateId);
  }, [active, runId, gateId, readBarrier]);

  const refresh = useCallback(async () => {
    const manual = readBarrier.beginManual();
    try { await load(manual.signal, true, false); }
    finally { manual.finish(); }
  }, [load, readBarrier]);

  useEffect(() => {
    clearReads();
    return () => { ++refreshSequence.current; readBarrier.cancelManual(); };
    // Only selection changes clear read state; hiding the panel retains drafts and history.
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [context]);

  // The workspace can change in the editor without changing Gate metadata.
  // The next visible section read must refresh the diff once in that case.
  useEffect(() => {
    if (!active) changesIdentity.current = null;
  }, [active]);

  const resolvedGate = gate ? gate.closed_at != null || ['approved', 'rework_requested', 'cancelled', 'completed', 'submitted'].includes(gate.status || '')
    : !!run && run.current_gate?.gate_id !== gateId;
  useRunSectionRefresh(async (signal, reason) => {
    await readBarrier.runAutomatic(signal, () => load(signal, reason === 'manual', true));
  }, { runId, section: 'gate', resourceKey: context, enabled: active && !!runId && !!gateId,
    repeat: !resolvedGate, intervalMs: 5000, onInvalidate: clearReads });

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
    readInvalidated,
    isInput,
    isApproval,
    canUseRework,
    canSubmitInput,
    canViewCode,
    inputCodeReady,
    inputPermissions,
    inputPermissionsError,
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
