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
    description: 'Choose how you want to take over this gate before starting.',
    followUp: null,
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

export function takeoverModeLabel(mode) {
  return mode === 'local' ? 'Browser Editor' : 'External IDE';
}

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

function normalizeComparablePath(path) {
  return String(path || '').trim().replaceAll('\\', '/').replace(/^\/+/, '');
}

export function toRunScopeWorkbenchPath(path) {
  const normalized = normalizeComparablePath(path);
  if (!normalized) {
    return '';
  }
  return normalized.startsWith('.hgsdlc/') ? normalized : `.hgsdlc/${normalized}`;
}

function artifactScope(artifact) {
  return String(artifact?.scope || 'run').trim().toLowerCase() === 'project' ? 'project' : 'run';
}

function escapeRegExp(value) {
  return String(value).replace(/[|\\{}()[\]^$+?.]/g, '\\$&');
}

function globPatternToRegExp(pattern) {
  const normalized = normalizeComparablePath(pattern);
  let source = '';
  for (let index = 0; index < normalized.length; index += 1) {
    const char = normalized[index];
    if (char !== '*') {
      source += escapeRegExp(char);
      continue;
    }
    if (normalized[index + 1] === '*') {
      source += '.*';
      index += 1;
      continue;
    }
    source += '[^/]*';
  }
  return new RegExp(`^${source}$`);
}

function pathMatchesDeclaration(actualPath, declaredPath) {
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

function stripPrimaryRepositoryPrefix(path) {
  const normalized = normalizeComparablePath(path);
  return normalized.startsWith('main/') ? normalized.slice('main/'.length) : normalized;
}

function gitChangeMatchesDeclaredArtifact(change, declaredPath) {
  return pathMatchesDeclaration(change?.workspace_path, declaredPath)
    || pathMatchesDeclaration(change?.path, declaredPath)
    || pathMatchesDeclaration(change?.path, stripPrimaryRepositoryPrefix(declaredPath));
}

function runScopeChangeMatchesArtifact(changePath, nodeId, artifactPath) {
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
  return pathMatchesDeclaration(attemptMatch[1], artifactPath);
}

function currentGateNodeProducedArtifacts(run, gate) {
  const nodeId = String(gate?.node_id || run?.current_node_id || '').trim();
  if (!nodeId) {
    return { nodeId: '', artifacts: [] };
  }
  const nodes = Array.isArray(run?.flow_snapshot?.nodes) ? run.flow_snapshot.nodes : [];
  const node = nodes.find((candidate) => candidate?.id === nodeId) || null;
  const artifacts = node?.produced_artifacts || node?.producedArtifacts || [];
  return {
    nodeId,
    artifacts: Array.isArray(artifacts) ? artifacts : [],
  };
}

export function resolveProducedArtifactFocus({ run, gate, changes, runScopeChanges }) {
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
    const hit = runChanges.find((change) => runScopeChangeMatchesArtifact(change?.path, nodeId, declaredPath));
    if (hit?.path) {
      return { path: toRunScopeWorkbenchPath(hit.path), panel: 'run' };
    }
  }
  return null;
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
