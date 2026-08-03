/**
 * Витрина кластера runtime/gate (гейт-панели + useGate + gateUtils). Перенос из
 * frontend/src/components/run/gate/ + frontend/src/pages/HumanGate.jsx (Шаг E.1 плана миграции).
 *
 * Декомпозиция GOD-хука useGate.js (777 строк) на 3 среза + композитор:
 *   - hooks/useGateRun:    загрузка run/gate/changes + базовые derived
 *   - hooks/useGateBuffer: буфер правок, rework-запросы, comments, chat-state, derived-маркеры
 *   - hooks/useGateActions: POST-мутации с submitting-state (через api/gateApi.ts)
 *   - hooks/useGate:       композитор (тот же контракт, что v1)
 *
 * API-машинная граница ui→api: все POST (approve/rework/takeover/chat/submit) идут через
 * api/gateApi.ts с idempotencyHeader(). В UI/hooks НИКАКИХ apiRequest напрямую.
 */

export { GatePanel, type GatePanelProps } from './ui/GatePanel';
export { default as GatePanelDefault } from './ui/GatePanel';
export { GateActionRail, type GateActionRailProps } from './ui/GateActionRail';
export { default as GateActionRailDefault } from './ui/GateActionRail';
export { GateChat, type GateChatProps } from './ui/GateChat';
export { default as GateChatDefault } from './ui/GateChat';
export {
  RequestReworkModal,
  ReworkRequestList,
  ReworkPolicyControls,
  type RequestReworkModalProps,
  type ReworkRequestListProps,
  type ReworkPolicyControlsProps,
} from './ui/GateReworkPanel';
export {
  default as GateTakeoverPanel,
  GateTakeoverEmptyDiff,
  type GateTakeoverPanelProps,
  type GateTakeoverEmptyDiffProps,
} from './ui/GateTakeoverPanel';

export { useGate, type UseGateArgs, type UseGateResult } from './hooks/useGate';

export {
  TAKEOVER_PANEL_CONFIG,
  TAKEOVER_NO_NEW_COMMITS_CONFLICT,
  DISCARD_DESTRUCTIVE_WARNING,
  EMPTY_REQUEST_DRAFT,
  takeoverModeLabel,
  shortSha,
  formatGateAssigneeRoleLabel,
  isNoNewTakeoverCommitsConflict,
  artifactEditablePath,
  toRunScopeWorkbenchPath,
  resolveProducedArtifactFocus,
  resolveReworkDiscardBlockedReason,
  resolveDiscardUnavailableReason,
  resolvePortalContainer,
  firstActionPath,
  formatRange,
  buildReworkInstruction,
  composeReworkInstruction,
  type ProducedArtifactFocus,
} from './model/gateUtils';

export { normalizeModelOptions, normalizeSessionOptions, type SelectOption } from './model/chatOptions';

export type {
  EditorRange,
  GateArtifact,
  GateChange,
  GateChangesSummary,
  GateChangesResponse,
  GatePayload,
  Gate,
  GateRun,
  ChatMessage,
  ChatModelOption,
  ChatSessionOption,
  EditBufferEntry,
  TakeoverPanelConfig,
  ReworkRequest,
  GateContextMenuContext,
  TakeoverReview,
  RequestDraft,
  ActionPanelKind,
  TakeoverPanelMode,
  TakeoverStartMode,
  SubmittingKind,
} from './model/types';

export type { ChatModelsResponse } from './api/gateApi';
