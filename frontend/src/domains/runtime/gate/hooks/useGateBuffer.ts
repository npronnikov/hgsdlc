/**
 * Срез 2/3 useGate: буфер правок по путям, rework-запросы, comments для всех action-форм,
 * rework-политика (keep/discard + session-policy), takeover-comment/SHA/panel-mode,
 * action-panel, chat-decoration markers по диапазонам rework-запросов,
 * default-focus-path/panel, takeover-empty-state.
 *
 * Принимает набор derived-примитивов от useGateRun (gate/run/changes/runScopeChanges/...) —
 * берёт из них ровно то, что нужно для своих мемоизаций, и не дублирует состояние.
 *
 * Чисто state-слой (мутации делегированы в useGateActions, сеть — в api/gateApi.ts).
 */

import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { message } from '@shared/index';
import { matchesAnyEditablePath, matchesEditablePath } from '@domains/runtime/code';
import {
  artifactEditablePath,
  EMPTY_REQUEST_DRAFT,
  firstActionPath,
  resolveProducedArtifactFocus,
  resolveReworkDiscardBlockedReason,
} from '../model/gateUtils';
import type {
  ActionPanelKind,
  EditBufferEntry,
  Gate,
  GateArtifact,
  GateChange,
  GateContextMenuContext,
  GateRun,
  ReworkRequest,
  RequestDraft,
  TakeoverPanelMode,
  TakeoverStartMode,
} from '../model/types';

const EMPTY_EDIT_BUFFER: EditBufferEntry = {};

export interface UseGateBufferArgs {
  gate: Gate | null;
  bufferContext?: string;
  run: GateRun | null;
  changes: GateChange[];
  runScopeChanges: GateChange[];
  isInput: boolean;
  reworkResumeAvailable?: boolean;
  persistedCommentCount?: number;
  hasFileComments?: boolean;
  canUseRework: boolean;
  editablePaths: string[];
  requiredPaths: string[];
  isTakeoverInProgress: boolean;
  takeoverReviewHeadSha: string;
  selectedPath: string;
  focusFilePath: string;
  reworkDiscardUnavailableReason: string;
  reworkDiscardAvailable: boolean;
  isIsolatedAttemptSessionMode: boolean;
}

export interface UseGateBufferResult {
  // action-panel
  activeActionPanel: ActionPanelKind;
  setActiveActionPanel: (panel: ActionPanelKind) => void;
  // буфер правок
  gateBuffer: EditBufferEntry;
  handleBufferChange: (buffer: EditBufferEntry) => void;
  bufferContentForArtifact: (artifact: GateArtifact) => string | undefined;
  isArtifactChanged: (artifact: GateArtifact) => boolean;
  // comments для всех action-форм
  approveComment: string;
  setApproveComment: (value: string) => void;
  reworkComment: string;
  setReworkComment: (value: string) => void;
  reworkInstruction: string;
  setReworkInstruction: (value: string) => void;
  takeoverComment: string;
  setTakeoverComment: (value: string) => void;
  takeoverExpectedRemoteHeadSha: string;
  setTakeoverExpectedRemoteHeadSha: (value: string) => void;
  // rework-политика
  keepChanges: boolean;
  setKeepChanges: React.Dispatch<React.SetStateAction<boolean>>;
  reworkSessionPolicy: string;
  setReworkSessionPolicy: (policy: string) => void;
  effectiveKeepChanges: boolean;
  reworkMode: 'keep' | 'discard';
  effectiveSessionPolicy: string;
  showSessionPolicySelector: boolean;
  forceKeepChanges: boolean;
  keepChangesForcedByFileComments: boolean;
  reworkDiscardBlocked: boolean;
  reworkDiscardBlockedReason: string;
  handleKeepChangesToggle: (checked: boolean) => void;
  hasAnyReworkRequests: boolean;
  // rework-запросы
  reworkRequests: ReworkRequest[];
  setReworkRequests: React.Dispatch<React.SetStateAction<ReworkRequest[]>>;
  addRequestModalOpen: boolean;
  setAddRequestModalOpen: (open: boolean) => void;
  requestDraft: RequestDraft;
  setRequestDraft: React.Dispatch<React.SetStateAction<RequestDraft>>;
  openAddRequestFromContext: (ctx: GateContextMenuContext) => void;
  addReworkRequest: () => void;
  removeReworkRequest: (id: string) => void;
  // takeover-UI
  takeoverPanelMode: TakeoverPanelMode;
  setTakeoverPanelMode: React.Dispatch<React.SetStateAction<TakeoverPanelMode>>;
  takeoverStartMode: TakeoverStartMode;
  setTakeoverStartMode: (mode: TakeoverStartMode) => void;
  // derived markers
  reworkDecorations: { startLineNumber: number; message: string }[];
  defaultFocusPath: string;
  defaultWorkbenchPanel: 'changes' | 'tree' | 'run' | 'auto';
  showTakeoverEmptyDiffState: boolean;
  filteredChanges: GateChange[];
  canSubmitRework: boolean;
}

export function useGateBuffer({
  gate,
  bufferContext = gate?.gate_id ?? '',
  run,
  changes,
  runScopeChanges,
  isInput,
  reworkResumeAvailable,
  persistedCommentCount = 0,
  hasFileComments = false,
  canUseRework,
  editablePaths,
  requiredPaths,
  isTakeoverInProgress,
  takeoverReviewHeadSha,
  selectedPath,
  focusFilePath,
  reworkDiscardUnavailableReason,
  reworkDiscardAvailable,
  isIsolatedAttemptSessionMode,
}: UseGateBufferArgs): UseGateBufferResult {
  const { t } = useTranslation();
  const [bufferState, setBufferState] = useState<{ context: string; value: EditBufferEntry }>(
    () => ({ context: bufferContext, value: {} }),
  );
  const gateBuffer = bufferState.context === bufferContext ? bufferState.value : EMPTY_EDIT_BUFFER;
  const [approveComment, setApproveComment] = useState('');
  const [reworkComment, setReworkComment] = useState('');
  const [reworkInstruction, setReworkInstruction] = useState('');
  const [takeoverComment, setTakeoverComment] = useState('');
  const [takeoverExpectedRemoteHeadSha, setTakeoverExpectedRemoteHeadSha] = useState('');
  const [takeoverPanelMode, setTakeoverPanelMode] = useState<TakeoverPanelMode>(null);
  const [takeoverStartMode, setTakeoverStartMode] = useState<TakeoverStartMode>('local');

  // Local rework requests are retained only for the separate human_input contract.
  const [reworkRequests, setReworkRequests] = useState<ReworkRequest[]>([]);
  const [addRequestModalOpen, setAddRequestModalOpen] = useState(false);
  const [requestDraft, setRequestDraft] = useState<RequestDraft>({
    scope: 'file',
    path: '',
    selectedText: '',
    range: null,
    instruction: '',
  });
  const [keepChanges, setKeepChanges] = useState(true);
  const [selectedSessionPolicy, setReworkSessionPolicy] = useState<string>();
  const defaultSessionPolicy = reworkResumeAvailable ? 'resume_previous_session' : 'new_session';
  const reworkSessionPolicy = reworkResumeAvailable === false ? 'new_session' : selectedSessionPolicy ?? defaultSessionPolicy;

  const [activeActionPanel, setActiveActionPanel] = useState<ActionPanelKind>(null);

  useEffect(() => {
    setReworkRequests([]); setAddRequestModalOpen(false); setRequestDraft({ ...EMPTY_REQUEST_DRAFT });
  }, [bufferContext, isInput]);

  // ── derived rework-policy ─────────────────────────────────────────────────────

  const forceKeepChanges = reworkDiscardUnavailableReason === 'rework_target_checkpoint_disabled' || hasFileComments;
  const effectiveKeepChanges = forceKeepChanges ? true : keepChanges;
  const reworkMode = effectiveKeepChanges ? 'keep' : 'discard';
  const isDiscardPolicy = reworkMode === 'discard';
  const hasAnyReworkRequests = isInput && reworkRequests.length > 0;
  const discardBlockedByRequests = reworkDiscardAvailable && hasAnyReworkRequests;
  const effectiveDiscardAvailable = reworkDiscardAvailable && !discardBlockedByRequests && !hasFileComments;
  const reworkDiscardBlockedReason = hasFileComments
    ? 'gate.rollbackDisabledByFileCommentsReason'
    : resolveReworkDiscardBlockedReason(reworkDiscardUnavailableReason, discardBlockedByRequests);
  const reworkDiscardBlocked = isDiscardPolicy && !effectiveDiscardAvailable;
  const showSessionPolicySelector = effectiveKeepChanges && isIsolatedAttemptSessionMode && reworkResumeAvailable !== false;
  const effectiveSessionPolicy = !effectiveKeepChanges
    ? 'new_session'
    : isIsolatedAttemptSessionMode
      ? reworkSessionPolicy
      : 'resume_previous_session';
  const hasManualReworkInstruction = !!(reworkInstruction || '').trim();
  const canSubmitRework = canUseRework
    ? hasAnyReworkRequests || (!isInput && persistedCommentCount > 0) || hasManualReworkInstruction
    : hasManualReworkInstruction;

  // ── effects: reset policy/comment only on selection change ────────────────────────

  const initializedPolicy = useRef<string>();
  useEffect(() => {
    if (!gate || initializedPolicy.current === bufferContext) return;
    initializedPolicy.current = bufferContext;
    setKeepChanges(gate.payload?.rework_keep_changes !== false);
  }, [bufferContext, gate]);

  useEffect(() => {
    setReworkSessionPolicy(undefined);
  }, [bufferContext]);

  useEffect(() => {
    setTakeoverComment('');
    setTakeoverExpectedRemoteHeadSha('');
    setTakeoverPanelMode(null);
    setTakeoverStartMode('local');
  }, [bufferContext]);

  useEffect(() => {
    if (discardBlockedByRequests && !keepChanges) {
      setKeepChanges(true);
      message.info(t('gate.discardDisabledByRequests'));
    }
  }, [discardBlockedByRequests, keepChanges, t]);

  useEffect(() => {
    if (forceKeepChanges && !keepChanges) {
      setKeepChanges(true);
    }
  }, [forceKeepChanges, keepChanges]);

  const handleKeepChangesToggle = (checked: boolean) => {
    if (!checked && forceKeepChanges) {
      message.warning(t(reworkDiscardBlockedReason));
      return;
    }
    if (!checked && !effectiveDiscardAvailable) {
      message.warning(t(reworkDiscardBlockedReason));
      return;
    }
    setKeepChanges(checked);
  };

  // ── buffer handlers ───────────────────────────────────────────────────────────

  const handleBufferChange = useCallback((buf: EditBufferEntry) => {
    setBufferState(previous => previous.context === bufferContext && previous.value === buf
      ? previous : { context: bufferContext, value: buf || {} });
  }, [bufferContext]);

  const bufferContentForArtifact = useCallback(
    (artifact: GateArtifact): string | undefined => {
      const editablePath = artifactEditablePath(artifact);
      const bufPath = (artifact.path as string) || '';
      if (Object.prototype.hasOwnProperty.call(gateBuffer, bufPath)) {
        return gateBuffer[bufPath];
      }
      const matchKey = Object.keys(gateBuffer).find((bufKey) =>
        matchesAnyEditablePath(bufKey, [editablePath]),
      );
      return matchKey === undefined ? undefined : gateBuffer[matchKey];
    },
    [gateBuffer],
  );

  const isArtifactChanged = useCallback(
    (artifact: GateArtifact): boolean => {
      const content = bufferContentForArtifact(artifact);
      return content !== undefined && content !== ((artifact.content as string) || '');
    },
    [bufferContentForArtifact],
  );

  // ── rework-запросы ────────────────────────────────────────────────────────────

  const openAddRequestFromContext = useCallback(
    (ctx: GateContextMenuContext) => {
      if (!isInput) return;
      if (!selectedPath) {
        message.warning(t('gate.selectFileFirst'));
        return;
      }
      const hasSelection = !!(ctx?.selectedText && ctx?.range);
      setRequestDraft(
        hasSelection
          ? {
              scope: 'selection',
              path: selectedPath,
              selectedText: ctx.selectedText || '',
              range: (ctx.range as RequestDraft['range']) || null,
              instruction: '',
            }
          : { ...EMPTY_REQUEST_DRAFT, scope: 'file', path: selectedPath },
      );
      setAddRequestModalOpen(true);
    },
    [isInput, selectedPath, t],
  );

  const addReworkRequest = useCallback(() => {
    if (!isInput) return;
    setRequestDraft((draft) => {
      const instruction = (draft.instruction || '').trim();
      if (!instruction) {
        message.warning(t('gate.instructionRequired'));
        return draft;
      }
      const request: ReworkRequest = {
        id: `${Date.now()}-${Math.random().toString(16).slice(2)}`,
        path: draft.path || selectedPath,
        scope: draft.scope || 'file',
        instruction,
        selectedText: draft.selectedText || '',
        range: draft.range || null,
        createdAt: Date.now(),
      };
      setReworkRequests((prev) => [...prev, request]);
      setAddRequestModalOpen(false);
      message.success(t('gate.reworkRequestAdded'));
      return { ...EMPTY_REQUEST_DRAFT };
    });
  }, [isInput, selectedPath, t]);

  const removeReworkRequest = useCallback((id: string) => {
    if (isInput) setReworkRequests((prev) => prev.filter((item) => item.id !== id));
  }, [isInput]);

  // ── derived markers / focus / takeover-empty ─────────────────────────────────

  const producedArtifactFocus = useMemo(
    () => resolveProducedArtifactFocus({ run, gate, changes, runScopeChanges }),
    [changes, gate, run, runScopeChanges],
  );

  const defaultFocusPath = useMemo<string>(() => {
    if (isInput) {
      return (
        firstActionPath(changes, requiredPaths) ||
        requiredPaths[0] ||
        focusFilePath ||
        editablePaths[0] ||
        firstActionPath(changes, editablePaths)
      );
    }
    return (producedArtifactFocus?.path as string) || focusFilePath || '';
  }, [changes, requiredPaths, focusFilePath, editablePaths, isInput, producedArtifactFocus]);

  const defaultWorkbenchPanel = useMemo<'changes' | 'tree' | 'run' | 'auto'>(() => {
    if (isInput) {
      return 'changes';
    }
    return (producedArtifactFocus?.panel as 'changes' | 'run' | undefined) || 'auto';
  }, [isInput, producedArtifactFocus]);

  const filteredChanges = useMemo<GateChange[]>(() => {
    const list = (changes || []).filter((item) => item.path);
    if (!isInput) {
      return list;
    }
    return list.filter((item) => matchesAnyEditablePath(item.path, editablePaths));
  }, [changes, editablePaths, isInput]);
  const hasRunScopeChanges = (runScopeChanges || []).some((item) => item?.path);
  const showTakeoverEmptyDiffState =
    isTakeoverInProgress && filteredChanges.length === 0 && !hasRunScopeChanges;

  const reworkDecorations = useMemo<{ startLineNumber: number; message: string }[]>(() => {
    if (!isInput || !canUseRework || !selectedPath) {
      return [];
    }
    return reworkRequests
      .filter((request) => {
        const path = (request?.path as string) || '';
        return matchesEditablePath(path, selectedPath) || matchesEditablePath(selectedPath, path);
      })
      .map((request, index) => ({
        startLineNumber:
          Number.isInteger(request?.range?.startLineNumber) &&
          (request?.range?.startLineNumber as number) > 0
            ? (request!.range!.startLineNumber as number)
            : 1,
        message: `Rework request #${index + 1}\n\n${request.instruction || ''}`,
      }));
  }, [isInput, canUseRework, reworkRequests, selectedPath]);

  // Внутренний sink для takeoverReviewHeadSha — сохраняет семантику "пересоздать data source при
  // изменении review-head SHA", который потребляет useGate (через createGateCodeDataSource).
  // Сам хук не хранит SHA (он в useGateRun.takeoverReview), но использует его для мемоизаций ниже.
  void takeoverReviewHeadSha;

  return {
    activeActionPanel,
    setActiveActionPanel,
    gateBuffer,
    handleBufferChange,
    bufferContentForArtifact,
    isArtifactChanged,
    approveComment,
    setApproveComment,
    reworkComment,
    setReworkComment,
    reworkInstruction,
    setReworkInstruction,
    takeoverComment,
    setTakeoverComment,
    takeoverExpectedRemoteHeadSha,
    setTakeoverExpectedRemoteHeadSha,
    keepChanges,
    setKeepChanges,
    reworkSessionPolicy,
    setReworkSessionPolicy,
    effectiveKeepChanges,
    reworkMode,
    effectiveSessionPolicy,
    showSessionPolicySelector,
    forceKeepChanges,
    keepChangesForcedByFileComments: hasFileComments,
    reworkDiscardBlocked,
    reworkDiscardBlockedReason,
    handleKeepChangesToggle,
    hasAnyReworkRequests,
    reworkRequests,
    setReworkRequests,
    addRequestModalOpen,
    setAddRequestModalOpen,
    requestDraft,
    setRequestDraft,
    openAddRequestFromContext,
    addReworkRequest,
    removeReworkRequest,
    takeoverPanelMode,
    setTakeoverPanelMode,
    takeoverStartMode,
    setTakeoverStartMode,
    reworkDecorations,
    defaultFocusPath,
    defaultWorkbenchPanel,
    showTakeoverEmptyDiffState,
    filteredChanges,
    canSubmitRework,
  };
}
