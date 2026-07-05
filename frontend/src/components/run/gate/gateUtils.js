// Pure helpers for HumanGatePanel (no React/hooks/state). Extracted verbatim so the panel and
// any future sub-panels can share them without duplicating logic. Behavior kept identical to the
// original inline definitions in HumanGatePanel.jsx.
import { matchesAnyEditablePath } from '../../../utils/codeReview.js';

export const TAKEOVER_NO_NEW_COMMITS_CONFLICT = 'conflict: Takeover branch has no new commits to continue';
export const TAKEOVER_PANEL_CONFIG = {
  start: {
    drawerTitle: 'Human Takeover',
    kicker: 'Current action',
    title: 'You are starting human takeover for this gate.',
    description: 'Runtime will freeze this gate, snapshot and push the current work branch, then hand control to you so you can continue in the remote repository or edit files directly in the Code tab here.',
    followUp: 'Next: make changes in the remote repository (or in the Code tab), commit and push them, then come back here and click Pull Diff.',
    submitText: 'Start takeover',
    submitAction: 'takeover-start',
    showExpectedRemoteHeadSha: false,
  },
  continue: {
    drawerTitle: 'End Human Takeover',
    kicker: 'Current action',
    title: 'You are ending human takeover for this gate.',
    description: 'After you pull the latest remote changes into this gate and verify the diff, press End Takeover to resume the flow.',
    followUp: null,
    submitText: 'End Takeover',
    submitAction: 'takeover-continue',
    showExpectedRemoteHeadSha: true,
  },
};

export function shortSha(value) {
  if (!value) {
    return '—';
  }
  return String(value).slice(0, 10);
}

export function formatGateAssigneeRoleLabel(role) {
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

export function isNoNewTakeoverCommitsConflict(error) {
  const messageText = String(error?.message || '');
  return messageText.includes(TAKEOVER_NO_NEW_COMMITS_CONFLICT)
    || messageText.includes('Takeover branch has no new commits to continue');
}

export const DISCARD_DESTRUCTIVE_WARNING = 'Discard rollback will reset to the target node checkpoint and remove all downstream changes and gate commits in the current cycle.';

export function artifactEditablePath(artifact) {
  return artifact?.workspace_path || artifact?.path || '';
}

// Первый изменённый файл, совпадающий с editable-путями (файл, где гейт ждёт действия человека).
// Используется как дефолтный focusPath, чтобы при открытии гейта сразу показать нужный артефакт.
export function firstActionPath(changes, editablePaths) {
  if (!Array.isArray(changes) || !Array.isArray(editablePaths) || editablePaths.length === 0) {
    return '';
  }
  const hit = changes.find((c) => c && c.path && matchesAnyEditablePath(c.path, editablePaths));
  return hit ? hit.path : '';
}

export function formatRange(range) {
  if (!range) {
    return '';
  }
  return `L${range.startLineNumber}:C${range.startColumn} - L${range.endLineNumber}:C${range.endColumn}`;
}

export function buildReworkInstruction(requests) {
  return requests.map((request, index) => {
    const lines = [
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
  }).join('\n\n');
}

export function composeReworkInstruction(instructionFromForm, requests) {
  const parts = [];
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

export function resolveDiscardUnavailableReason(reasonCode) {
  switch (reasonCode) {
    case 'rework_target_missing':
      return 'Rework target node is missing.';
    case 'rework_target_kind_unsupported':
      return 'Rework target must be an AI/Command node.';
    case 'rework_target_checkpoint_disabled':
      return 'Rollback before rework is unavailable because checkpoint creation is disabled on the target node.';
    case 'target_checkpoint_not_found':
      return 'Checkpoint is not available yet for the rework target node.';
    default:
      return 'Discard to checkpoint is currently unavailable.';
  }
}

export function resolveReworkDiscardBlockedReason(reasonCode, blockedByRequests) {
  if (blockedByRequests) {
    return 'Rollback is disabled because there are pending rework requests. Select "Keep changes" and run rework to apply the requested edits.';
  }
  return resolveDiscardUnavailableReason(reasonCode);
}

export const EMPTY_REQUEST_DRAFT = {
  scope: 'file',
  path: '',
  selectedText: '',
  range: null,
  instruction: '',
};

export function resolvePortalContainer() {
  if (typeof document === 'undefined') {
    return null;
  }
  return document.fullscreenElement || document.body;
}
