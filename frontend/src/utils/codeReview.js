// Pure helpers for the run code editor / shared code-changes workbench.
// Kept free of React so they can be unit-tested with `node --test`.

const STATUS_META = {
  added: { label: 'Added', color: '#389e0d', short: 'A' },
  modified: { label: 'Modified', color: '#d48806', short: 'M' },
  deleted: { label: 'Deleted', color: '#cf1322', short: 'D' },
  renamed: { label: 'Renamed', color: '#1677ff', short: 'R' },
  untracked: { label: 'Untracked', color: '#08979c', short: 'U' },
};

const DEFAULT_META = { label: 'Changed', color: '#8c8c8c', short: '•' };

export function changeStatusMeta(status) {
  if (!status) return null;
  return STATUS_META[status] || DEFAULT_META;
}

// "+5 −2" style badge text; returns '' for binary or zero-delta entries.
export function formatChangeStat(change) {
  if (!change || change.is_binary) return change?.is_binary ? 'binary' : '';
  const added = Number(change.added) || 0;
  const removed = Number(change.removed) || 0;
  if (added === 0 && removed === 0) return '';
  const parts = [];
  if (added > 0) parts.push(`+${added}`);
  if (removed > 0) parts.push(`−${removed}`);
  return parts.join(' ');
}

// Diff base label shown to the user.
export function diffBaseLabel(diffBase) {
  if (diffBase === 'run_base') return 'Since run start';
  if (diffBase === 'head') return 'Since last commit';
  return '';
}

// Sort tree nodes: directories first, then files, each alphabetical (case-insensitive).
export function sortTreeNodes(nodes) {
  return [...(nodes || [])].sort((a, b) => {
    const aDir = a.kind === 'dir' ? 0 : 1;
    const bDir = b.kind === 'dir' ? 0 : 1;
    if (aDir !== bDir) return aDir - bDir;
    return (a.name || '').toLowerCase().localeCompare((b.name || '').toLowerCase());
  });
}

// Splits a relative path into its basename for display.
export function baseName(path) {
  if (!path) return '';
  const normalized = String(path).replace(/\\/g, '/').replace(/\/+$/, '');
  const idx = normalized.lastIndexOf('/');
  return idx >= 0 ? normalized.slice(idx + 1) : normalized;
}

// Path-matching helpers shared with the human gate: a git-relative path (e.g. from the run's
// changed-files list) may be longer than the "editable path" declared by a gate artifact
// (workspace-relative), so a match is either an exact string match or a path-suffix match in
// either direction. Semantics kept identical to HumanGatePanel's original (pre-extraction) copy.
export function normalizePath(path) {
  return String(path || '').replaceAll('\\', '/');
}

export function matchesEditablePath(gitPath, editablePath) {
  if (!gitPath || !editablePath) return false;
  const g = normalizePath(gitPath).replace(/^\.\/+/, '');
  const e = normalizePath(editablePath).replace(/^\.\/+/, '');
  return g === e || g.endsWith(`/${e}`);
}

export function matchesAnyEditablePath(gitPath, editablePaths) {
  if (!gitPath || !Array.isArray(editablePaths) || editablePaths.length === 0) return false;
  // .hgsdlc/** — рантайм-staged-копии артефактов (видны в Changes после включения показа .hgsdlc),
  // но НЕ являются целью редактирования: submit пишет реальный файл workspace. Иначе staged-копия
  // ложно суффикс-совпадает с editable-путём и дублирует реальный артефакт в списке Editable.
  const g0 = normalizePath(gitPath).replace(/^\.\/+/, '');
  if (g0 === '.hgsdlc' || g0.startsWith('.hgsdlc/')) {
    if (g0 === '.hgsdlc' || !g0.startsWith('.hgsdlc/nodes/')) return false;
    return editablePaths.some((editablePath) => normalizePath(editablePath).replace(/^\.\/+/, '') === g0);
  }
  return editablePaths.some((editablePath) => (
    matchesEditablePath(gitPath, editablePath) || matchesEditablePath(editablePath, gitPath)
  ));
}
