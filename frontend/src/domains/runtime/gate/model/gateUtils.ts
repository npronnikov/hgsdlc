/**
 * Pure helpers for HumanGatePanel (no React/hooks/state). Extracted verbatim so the panel and
 * any future sub-panels can share them without duplicating logic. Behavior kept identical to the
 * original inline definitions in HumanGatePanel.jsx.
 */

import { matchesAnyEditablePath } from '@domains/runtime/code';
import type {
  EditorRange,
  GateArtifact,
  GateChange,
  GateRun,
  Gate,
  ReworkRequest,
  TakeoverCompletionMode,
  TakeoverContinuePanelConfigKind,
  TakeoverPanelConfig,
  TakeoverPanelConfigKind,
  TakeoverPanelMode,
} from './types';

export const TAKEOVER_NO_NEW_COMMITS_CONFLICT =
  'conflict: Takeover branch has no new commits to continue';

// Display-text fields hold i18n keys (resolved by consumers via t()); structural fields
// (submitAction / showExpectedRemoteHeadSha) stay literal.
export const TAKEOVER_PANEL_CONFIG = {
  start: {
    mode: 'start',
    drawerTitle: 'gate.humanTakeover',
    kicker: 'gate.currentAction',
    title: 'gate.takeoverStartTitle',
    description: 'gate.takeoverStartDesc',
    followUp: null,
    submitText: 'gate.startTakeover',
    submitAction: 'takeover-start',
    showExpectedRemoteHeadSha: false,
  },
  continueApprove: {
    mode: 'continue',
    completionMode: 'approve_and_continue',
    drawerTitle: 'gate.endHumanTakeover',
    kicker: 'gate.currentAction',
    title: 'gate.takeoverContinueApproveTitle',
    description: 'gate.takeoverContinueApproveDesc',
    followUp: null,
    outcomeColor: 'success',
    outcomeLabel: 'gate.flowWillContinue',
    submitText: 'gate.endTakeoverWithApproval',
    submitAction: 'takeover-continue',
    showExpectedRemoteHeadSha: true,
  },
  continueReturn: {
    mode: 'continue',
    completionMode: 'return_to_gate',
    drawerTitle: 'gate.endHumanTakeover',
    kicker: 'gate.currentAction',
    title: 'gate.takeoverContinueReturnTitle',
    description: 'gate.takeoverContinueReturnDesc',
    followUp: { text: 'gate.takeoverNoApprovalCommit', tone: 'warning' },
    outcomeColor: 'warning',
    outcomeLabel: 'gate.gateRemainsOpen',
    submitText: 'gate.returnToReview',
    submitAction: 'takeover-continue',
    showExpectedRemoteHeadSha: true,
  },
} satisfies Record<TakeoverPanelConfigKind, TakeoverPanelConfig>;

const TAKEOVER_CONTINUE_CONFIG_BY_COMPLETION_MODE = {
  approve_and_continue: TAKEOVER_PANEL_CONFIG.continueApprove,
  return_to_gate: TAKEOVER_PANEL_CONFIG.continueReturn,
} satisfies Record<
  TakeoverCompletionMode,
  (typeof TAKEOVER_PANEL_CONFIG)[TakeoverContinuePanelConfigKind]
>;

export function resolveTakeoverPanelConfig(
  mode: TakeoverPanelMode,
  completionMode: TakeoverCompletionMode,
): TakeoverPanelConfig | null {
  switch (mode) {
    case null:
      return null;
    case 'start':
      return TAKEOVER_PANEL_CONFIG.start;
    case 'continue':
      return TAKEOVER_CONTINUE_CONFIG_BY_COMPLETION_MODE[completionMode];
    default: {
      const exhaustiveMode: never = mode;
      throw new Error(`Unsupported takeover panel mode: ${String(exhaustiveMode)}`);
    }
  }
}

export function takeoverModeLabel(mode: string): string {
  return mode === 'local' ? 'gate.browserEditor' : 'gate.externalIde';
}

export function shortSha(value?: string | null): string {
  if (!value) {
    return '—';
  }
  return String(value).slice(0, 10);
}

export function formatGateAssigneeRoleLabel(role?: string | null): string {
  const normalized = String(role || '').trim();
  if (normalized === 'TEAM_MEMBER') {
    return 'Team Member';
  }
  if (normalized === 'PRODUCT_OWNER') {
    return 'Product Owner';
  }
  return normalized
    .toLowerCase()
    .split('_')
    .filter(Boolean)
    .map((part) => part.charAt(0).toUpperCase() + part.slice(1))
    .join(' ');
}

export function isNoNewTakeoverCommitsConflict(error: unknown): boolean {
  const messageText = String((error as { message?: string } | null)?.message || '');
  return (
    messageText.includes(TAKEOVER_NO_NEW_COMMITS_CONFLICT) ||
    messageText.includes('Takeover branch has no new commits to continue')
  );
}

export const DISCARD_DESTRUCTIVE_WARNING = 'gate.discardDestructiveWarning';

export function artifactEditablePath(artifact?: GateArtifact | null): string {
  return (artifact?.workspace_path as string) || (artifact?.path as string) || '';
}

function normalizeComparablePath(path?: string | null): string {
  return String(path || '')
    .trim()
    .replaceAll('\\', '/')
    .replace(/^\/+/, '');
}

export function toRunScopeWorkbenchPath(path?: string | null): string {
  const normalized = normalizeComparablePath(path);
  if (!normalized) {
    return '';
  }
  return normalized.startsWith('.hgsdlc/') ? normalized : `.hgsdlc/${normalized}`;
}

function artifactScope(artifact?: GateArtifact | null): 'project' | 'run' {
  return String(artifact?.scope || 'run').trim().toLowerCase() === 'project' ? 'project' : 'run';
}

function escapeRegExp(value: string): string {
  return String(value).replace(/[|\\{}()[\]^$+?.]/g, '\\$&');
}

function globPatternToRegExp(pattern: string): RegExp {
  const normalized = normalizeComparablePath(pattern);
  let source = '';
  for (let index = 0; index < normalized.length; index += 1) {
    const char = normalized.charAt(index);
    if (char !== '*') {
      source += escapeRegExp(char);
      continue;
    }
    if (normalized.charAt(index + 1) === '*') {
      source += '.*';
      index += 1;
      continue;
    }
    source += '[^/]*';
  }
  return new RegExp(`^${source}$`);
}

function pathMatchesDeclaration(actualPath: string, declaredPath: string): boolean {
  const actual = normalizeComparablePath(actualPath);
  const declared = normalizeComparablePath(declaredPath);
  if (!actual || !declared) {
    return false;
  }
  if (!declared.includes('*')) {
    return actual === declared;
  }
  return globPatternToRegExp(declared).test(actual);
}

function stripPrimaryRepositoryPrefix(path: string): string {
  const normalized = normalizeComparablePath(path);
  return normalized.startsWith('main/') ? normalized.slice('main/'.length) : normalized;
}

function gitChangeMatchesDeclaredArtifact(change: GateChange, declaredPath: string): boolean {
  return (
    pathMatchesDeclaration((change?.workspace_path as string) || '', declaredPath) ||
    pathMatchesDeclaration((change?.path as string) || '', declaredPath) ||
    pathMatchesDeclaration((change?.path as string) || '', stripPrimaryRepositoryPrefix(declaredPath))
  );
}

function runScopeChangeMatchesArtifact(
  changePath: string,
  nodeId: string,
  artifactPath: string,
): boolean {
  const normalizedNodeId = normalizeComparablePath(nodeId);
  const normalizedChangePath = toRunScopeWorkbenchPath(changePath);
  const prefix = `.hgsdlc/nodes/${normalizedNodeId}/`;
  if (!normalizedNodeId || !normalizedChangePath.startsWith(prefix)) {
    return false;
  }
  const afterNode = normalizedChangePath.slice(prefix.length);
  const attemptMatch = afterNode.match(/^attempt-\d+\/(.+)$/);
  if (!attemptMatch) {
    return false;
  }
  return pathMatchesDeclaration(attemptMatch[1] || '', artifactPath);
}

function currentGateNodeProducedArtifacts(
  run?: GateRun | null,
  gate?: Gate | null,
): { nodeId: string; artifacts: GateArtifact[] } {
  const nodeId = String(gate?.node_id || run?.current_node_id || '').trim();
  if (!nodeId) {
    return { nodeId: '', artifacts: [] };
  }
  const nodes = Array.isArray(run?.flow_snapshot?.nodes) ? run!.flow_snapshot!.nodes! : [];
  const node = nodes.find((candidate) => candidate?.id === nodeId) || null;
  const artifacts = (node?.produced_artifacts || node?.producedArtifacts || []) as GateArtifact[];
  return {
    nodeId,
    artifacts: Array.isArray(artifacts) ? artifacts : [],
  };
}

export interface ProducedArtifactFocus {
  path: string;
  panel: 'changes' | 'run';
}

export function resolveProducedArtifactFocus(args: {
  run?: GateRun | null;
  gate?: Gate | null;
  changes?: GateChange[] | null;
  runScopeChanges?: GateChange[] | null;
}): ProducedArtifactFocus | null {
  const { run = null, gate = null, changes = null, runScopeChanges = null } = args;
  const { nodeId, artifacts } = currentGateNodeProducedArtifacts(run, gate);
  if (!nodeId || artifacts.length === 0) {
    return null;
  }
  const gitChanges = Array.isArray(changes) ? changes : [];
  const runChanges = Array.isArray(runScopeChanges) ? runScopeChanges : [];

  for (const artifact of artifacts) {
    const declaredPath = artifactEditablePath(artifact);
    if (!declaredPath) {
      continue;
    }
    if (artifactScope(artifact) === 'project') {
      const hit = gitChanges.find((change) => gitChangeMatchesDeclaredArtifact(change, declaredPath));
      if (hit?.path) {
        return { path: hit.path, panel: 'changes' };
      }
      continue;
    }
    const hit = runChanges.find((change) =>
      runScopeChangeMatchesArtifact((change?.path as string) || '', nodeId, declaredPath),
    );
    if (hit?.path) {
      return { path: toRunScopeWorkbenchPath(hit.path), panel: 'run' };
    }
  }
  return null;
}

// Первый изменённый файл, совпадающий с editable-путями (файл, где гейт ждёт действия человека).
// Используется как дефолтный focusPath, чтобы при открытии гейта сразу показать нужный артефакт.
export function firstActionPath(
  changes: GateChange[] | null | undefined,
  editablePaths: string[] | null | undefined,
): string {
  if (!Array.isArray(changes) || !Array.isArray(editablePaths) || editablePaths.length === 0) {
    return '';
  }
  const hit = changes.find((c) => c && c.path && matchesAnyEditablePath(c.path, editablePaths));
  return hit ? hit.path : '';
}

export function formatRange(range?: EditorRange | null): string {
  if (!range) {
    return '';
  }
  return `L${range.startLineNumber}:C${range.startColumn} - L${range.endLineNumber}:C${range.endColumn}`;
}

export function buildReworkInstruction(requests: ReworkRequest[]): string {
  return requests
    .map((request, index) => {
      const lines: string[] = [
        `${index + 1}.`,
        `Path: ${request.path}`,
        `Scope: ${request.scope}`,
        `Instruction: ${request.instruction}`,
      ];
      if (request.range) {
        lines.push(`Range: ${formatRange(request.range)}`);
      }
      if (request.selectedText) {
        lines.push('Selected fragment:');
        lines.push('```');
        lines.push(request.selectedText);
        lines.push('```');
      }
      return lines.join('\n');
    })
    .join('\n\n');
}

export function composeReworkInstruction(
  instructionFromForm: string,
  requests: ReworkRequest[],
): string {
  const parts: string[] = [];
  const manual = (instructionFromForm || '').trim();
  const fromRequests = buildReworkInstruction(requests || []);
  if (manual) {
    parts.push(manual);
  }
  if (fromRequests.trim()) {
    parts.push(fromRequests);
  }
  return parts.join('\n\n');
}

// Returns an i18n key (gate.*); consumers render via t().
export function resolveDiscardUnavailableReason(reasonCode?: string | null): string {
  switch (reasonCode) {
    case 'rework_target_missing':
      return 'gate.reworkTargetMissing';
    case 'rework_target_kind_unsupported':
      return 'gate.reworkTargetKindUnsupported';
    case 'rework_target_checkpoint_disabled':
      return 'gate.reworkTargetCheckpointDisabled';
    case 'target_checkpoint_not_found':
      return 'gate.reworkTargetCheckpointNotFound';
    default:
      return 'gate.discardUnavailable';
  }
}

// Returns an i18n key (gate.*); consumers render via t().
export function resolveReworkDiscardBlockedReason(
  reasonCode?: string | null,
  blockedByRequests = false,
): string {
  if (blockedByRequests) {
    return 'gate.rollbackDisabledByRequests';
  }
  return resolveDiscardUnavailableReason(reasonCode);
}

export const EMPTY_REQUEST_DRAFT = {
  scope: 'file',
  path: '',
  selectedText: '',
  range: null,
  instruction: '',
} as const;

export function resolvePortalContainer(): HTMLElement | null {
  if (typeof document === 'undefined') {
    return null;
  }
  const fullscreen = document.fullscreenElement;
  // fullscreenElement возвращает Element; в нашей UI он всегда HTMLElement (body или корневой
  // div). Сужаем тип, чтобы потребители могли передавать значение в antd getContainer.
  return (fullscreen as HTMLElement | null) || document.body;
}
