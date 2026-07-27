/**
 * Срез 2/3 useGate: буфер правок по путям, rework-запросы, comments для всех action-форм,
 * rework-политика (keep/discard + session-policy), takeover-comment/SHA/panel-mode,
 * chat-history/model/session/input/loading + openChat/sendChat/changeSession, action-panel,
 * chat-decoration markers по диапазонам rework-запросов, default-focus-path/panel,
 * takeover-empty-state.
 *
 * Принимает набор derived-примитивов от useGateRun (gate/run/changes/runScopeChanges/...) —
 * берёт из них ровно то, что нужно для своих мемоизаций, и не дублирует состояние.
 *
 * Чисто state-слой (мутации делегированы в useGateActions, сеть — в api/gateApi.ts).
 */

import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { message } from '@shared/index';
import { matchesAnyEditablePath, matchesEditablePath } from '@domains/runtime/code';
import { loadChatHistory, loadChatModels } from '../api/gateApi';
import {
  artifactEditablePath,
  EMPTY_REQUEST_DRAFT,
  firstActionPath,
  resolveProducedArtifactFocus,
  resolveReworkDiscardBlockedReason,
} from '../model/gateUtils';
import type {
  ActionPanelKind,
  ChatMessage,
  ChatModelOption,
  ChatSessionOption,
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

export interface UseGateBufferArgs {
  gate: Gate | null;
  run: GateRun | null;
  changes: GateChange[];
  runScopeChanges: GateChange[];
  isInput: boolean;
  isApproval: boolean;
  canUseRework: boolean;
  editablePaths: string[];
  requiredPaths: string[];
  isTakeoverInProgress: boolean;
  takeoverReviewHeadSha: string;
  gateId?: string | null;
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
  setReworkSessionPolicy: React.Dispatch<React.SetStateAction<string>>;
  effectiveKeepChanges: boolean;
  reworkMode: 'keep' | 'discard';
  effectiveSessionPolicy: string;
  showSessionPolicySelector: boolean;
  forceKeepChanges: boolean;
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
  // chat
  chatOpen: boolean;
  setChatOpen: (open: boolean) => void;
  chatHistory: ChatMessage[];
  setChatHistory: React.Dispatch<React.SetStateAction<ChatMessage[]>>;
  chatInput: string;
  setChatInput: (value: string) => void;
  chatModel: string;
  setChatModel: React.Dispatch<React.SetStateAction<string>>;
  chatModelOptions: ChatModelOption[];
  chatSessionOptions: ChatSessionOption[];
  chatSession: string;
  setChatSession: (value: string) => void;
  chatLoading: boolean;
  chatBottomRef: React.RefObject<HTMLDivElement>;
  // chat-loaders (используются useGateActions для preload+send)
  loadChatModelsInternal: (sessionId?: string) => Promise<void>;
  setChatModelOptions: React.Dispatch<React.SetStateAction<ChatModelOption[]>>;
  setChatSessionOptions: React.Dispatch<React.SetStateAction<ChatSessionOption[]>>;
  setChatLoading: (loading: boolean) => void;
  openChat: () => Promise<void>;
  changeChatSession: (sessionId: string) => Promise<void>;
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
  run,
  changes,
  runScopeChanges,
  isInput,
  canUseRework,
  editablePaths,
  requiredPaths,
  isTakeoverInProgress,
  takeoverReviewHeadSha,
  gateId,
  selectedPath,
  focusFilePath,
  reworkDiscardUnavailableReason,
  reworkDiscardAvailable,
  isIsolatedAttemptSessionMode,
}: UseGateBufferArgs): UseGateBufferResult {
  const [gateBuffer, setGateBuffer] = useState<EditBufferEntry>({});
  const [approveComment, setApproveComment] = useState('');
  const [reworkComment, setReworkComment] = useState('');
  const [reworkInstruction, setReworkInstruction] = useState('');
  const [takeoverComment, setTakeoverComment] = useState('');
  const [takeoverExpectedRemoteHeadSha, setTakeoverExpectedRemoteHeadSha] = useState('');
  const [takeoverPanelMode, setTakeoverPanelMode] = useState<TakeoverPanelMode>(null);
  const [takeoverStartMode, setTakeoverStartMode] = useState<TakeoverStartMode>('local');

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
  const [reworkSessionPolicy, setReworkSessionPolicy] = useState('new_session');

  const [activeActionPanel, setActiveActionPanel] = useState<ActionPanelKind>(null);

  const [chatOpen, setChatOpen] = useState(false);
  const [chatHistory, setChatHistory] = useState<ChatMessage[]>([]);
  const [chatInput, setChatInput] = useState('');
  const [chatModel, setChatModel] = useState('');
  const [chatModelOptions, setChatModelOptions] = useState<ChatModelOption[]>([]);
  const [chatSession, setChatSession] = useState('');
  const [chatSessionOptions, setChatSessionOptions] = useState<ChatSessionOption[]>([]);
  const [chatLoading, setChatLoading] = useState(false);
  const chatBottomRef = useRef<HTMLDivElement>(null);

  // ── derived rework-policy ─────────────────────────────────────────────────────

  const forceKeepChanges = reworkDiscardUnavailableReason === 'rework_target_checkpoint_disabled';
  const effectiveKeepChanges = forceKeepChanges ? true : keepChanges;
  const reworkMode = effectiveKeepChanges ? 'keep' : 'discard';
  const isDiscardPolicy = reworkMode === 'discard';
  const hasAnyReworkRequests = reworkRequests.length > 0;
  const discardBlockedByRequests = reworkDiscardAvailable && hasAnyReworkRequests;
  const effectiveDiscardAvailable = reworkDiscardAvailable && !discardBlockedByRequests;
  const reworkDiscardBlockedReason = resolveReworkDiscardBlockedReason(
    reworkDiscardUnavailableReason,
    discardBlockedByRequests,
  );
  const reworkDiscardBlocked = isDiscardPolicy && !effectiveDiscardAvailable;
  const showSessionPolicySelector = effectiveKeepChanges && isIsolatedAttemptSessionMode;
  const effectiveSessionPolicy = !effectiveKeepChanges
    ? 'new_session'
    : isIsolatedAttemptSessionMode
      ? reworkSessionPolicy
      : 'resume_previous_session';
  const hasManualReworkInstruction = !!(reworkInstruction || '').trim();
  const canSubmitRework = canUseRework
    ? hasAnyReworkRequests || hasManualReworkInstruction
    : hasManualReworkInstruction;

  // ── effects: reset policy/comment на смене gate-версии ────────────────────────

  useEffect(() => {
    setKeepChanges(gate?.payload?.rework_keep_changes !== false);
  }, [gate?.gate_id, gate?.resource_version, gate?.payload?.rework_keep_changes]);

  useEffect(() => {
    setReworkSessionPolicy('new_session');
  }, [gate?.gate_id, gate?.resource_version]);

  useEffect(() => {
    setTakeoverComment('');
    setTakeoverExpectedRemoteHeadSha('');
    setTakeoverPanelMode(null);
    setTakeoverStartMode('local');
  }, [gate?.gate_id, gate?.resource_version]);

  useEffect(() => {
    if (discardBlockedByRequests && !keepChanges) {
      setKeepChanges(true);
      message.info('Discard to checkpoint was disabled because Rework requests are present.');
    }
  }, [discardBlockedByRequests, keepChanges]);

  useEffect(() => {
    if (forceKeepChanges && !keepChanges) {
      setKeepChanges(true);
    }
  }, [forceKeepChanges, keepChanges]);

  const handleKeepChangesToggle = (checked: boolean) => {
    if (!checked && forceKeepChanges) {
      message.warning(reworkDiscardBlockedReason);
      return;
    }
    if (!checked && !effectiveDiscardAvailable) {
      message.warning(reworkDiscardBlockedReason);
      return;
    }
    setKeepChanges(checked);
  };

  // ── buffer handlers ───────────────────────────────────────────────────────────

  const handleBufferChange = useCallback((buf: EditBufferEntry) => setGateBuffer(buf || {}), []);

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
      if (!selectedPath) {
        message.warning('Select a file first');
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
    [selectedPath],
  );

  const addReworkRequest = useCallback(() => {
    setRequestDraft((draft) => {
      const instruction = (draft.instruction || '').trim();
      if (!instruction) {
        message.warning('Instruction is required');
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
      message.success('Rework request added');
      return { ...EMPTY_REQUEST_DRAFT };
    });
  }, [selectedPath]);

  const removeReworkRequest = useCallback((id: string) => {
    setReworkRequests((prev) => prev.filter((item) => item.id !== id));
  }, []);

  // ── chat-loaders ──────────────────────────────────────────────────────────────

  const loadChatModelsInternal = useCallback(
    async (sessionId = '') => {
      if (!gateId) {
        return;
      }
      try {
        const data = await loadChatModels(gateId, sessionId);
        const modelOptions = Array.isArray(data?.available_models) ? data.available_models : [];
        const sessionOptions = Array.isArray(data?.available_sessions) ? data.available_sessions : [];
        const currentModelId = data?.current_model_id || '';
        const currentSessionId = data?.current_session_id || sessionId || '';
        setChatModelOptions(modelOptions);
        setChatSessionOptions(sessionOptions);
        if (currentSessionId) {
          setChatSession(currentSessionId);
        }
        if (currentModelId) {
          setChatModel((prev) => prev || currentModelId);
        }
      } catch {
        setChatModelOptions([]);
        setChatSessionOptions([]);
      }
    },
    [gateId],
  );

  const openChat = useCallback(async () => {
    setChatOpen(true);
    if (!gateId) {
      return;
    }
    if (chatHistory.length === 0) {
      try {
        const data = await loadChatHistory(gateId);
        setChatHistory(data || []);
      } catch {
        // ignore, start with empty history
      }
    }
    await loadChatModelsInternal();
  }, [chatHistory.length, gateId, loadChatModelsInternal, setChatHistory]);

  const changeChatSession = useCallback(
    async (sessionId: string) => {
      const nextSessionId = sessionId || '';
      setChatSession(nextSessionId);
      setChatModel('');
      if (!gateId || !nextSessionId) {
        return;
      }
      try {
        await loadChatModelsInternal(nextSessionId);
      } catch {
        setChatModelOptions([]);
      }
    },
    [gateId, loadChatModelsInternal],
  );

  useEffect(() => {
    if (chatBottomRef.current) {
      chatBottomRef.current.scrollIntoView({ behavior: 'smooth' });
    }
  }, [chatHistory]);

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
    if (!canUseRework || !selectedPath) {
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
  }, [canUseRework, reworkRequests, selectedPath]);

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
    chatOpen,
    setChatOpen,
    chatHistory,
    setChatHistory,
    chatInput,
    setChatInput,
    chatModel,
    setChatModel,
    chatModelOptions,
    chatSessionOptions,
    chatSession,
    setChatSession,
    chatLoading,
    setChatLoading,
    chatBottomRef,
    loadChatModelsInternal,
    setChatModelOptions,
    setChatSessionOptions,
    openChat,
    changeChatSession,
    reworkDecorations,
    defaultFocusPath,
    defaultWorkbenchPanel,
    showTakeoverEmptyDiffState,
    filteredChanges,
    canSubmitRework,
  };
}
