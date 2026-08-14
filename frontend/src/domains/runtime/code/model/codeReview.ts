/**
 * Перенос frontend/src/utils/codeReview.js — чистые helpers код-поверхности.
 * Pure functions без React/сети — тестируются node --test.
 */

import type { TFunction } from 'i18next';
import type { CodeChange, CodeTreeNode } from '../model/types';

export interface ChangeStatusMeta {
  label: string;
  labelKey: string;
  color: string;
  short: string;
}

const STATUS_META: Record<string, ChangeStatusMeta> = {
  added: { label: 'Added', labelKey: 'code.statusAdded', color: '#389e0d', short: 'A' },
  modified: { label: 'Modified', labelKey: 'code.statusModified', color: '#d48806', short: 'M' },
  deleted: { label: 'Deleted', labelKey: 'code.statusDeleted', color: '#cf1322', short: 'D' },
  renamed: { label: 'Renamed', labelKey: 'code.statusRenamed', color: '#1677ff', short: 'R' },
  untracked: { label: 'Untracked', labelKey: 'code.statusUntracked', color: '#08979c', short: 'U' },
};

const DEFAULT_META: ChangeStatusMeta = { label: 'Changed', labelKey: 'code.statusChanged', color: '#8c8c8c', short: '•' };

export function changeStatusMeta(status?: string | null, t?: TFunction): ChangeStatusMeta | null {
  if (!status) return null;
  const meta = STATUS_META[status] || DEFAULT_META;
  return t ? { ...meta, label: t(meta.labelKey) } : meta;
}

/** "+5 −2" style badge text; returns '' for binary or zero-delta entries. */
export function formatChangeStat(change?: CodeChange | null, t?: TFunction): string {
  if (!change) return '';
  if (change.is_binary) return t ? t('code.binaryFileShort') : 'binary';
  const added = Number(change.added) || 0;
  const removed = Number(change.removed) || 0;
  if (added === 0 && removed === 0) return '';
  const parts: string[] = [];
  if (added > 0) parts.push(`+${added}`);
  if (removed > 0) parts.push(`−${removed}`);
  return parts.join(' ');
}

/** Diff base label shown to the user. */
export function diffBaseLabel(diffBase?: string | null, t?: TFunction): string {
  if (diffBase === 'run_base') return t ? t('code.sinceRunStart') : 'Since run start';
  if (diffBase === 'head') return t ? t('code.sinceLastCommit') : 'Since last commit';
  return '';
}

/** Sort tree nodes: directories first, then files, each alphabetical (case-insensitive). */
export function sortTreeNodes<T extends CodeTreeNode>(nodes?: T[] | null): T[] {
  return [...(nodes ?? [])].sort((a, b) => {
    const aDir = a.kind === 'dir' ? 0 : 1;
    const bDir = b.kind === 'dir' ? 0 : 1;
    if (aDir !== bDir) return aDir - bDir;
    return (a.name || '').toLowerCase().localeCompare((b.name || '').toLowerCase());
  });
}

/** Splits a relative path into its basename for display. */
export function baseName(path?: string | null): string {
  if (!path) return '';
  const normalized = String(path).replace(/\\/g, '/').replace(/\/+$/, '');
  const idx = normalized.lastIndexOf('/');
  return idx >= 0 ? normalized.slice(idx + 1) : normalized;
}

/**
 * Path-matching helpers shared with the human gate: a git-relative path (e.g. from the run's
 * changed-files list) may be longer than the "editable path" declared by a gate artifact
 * (workspace-relative), so a match is either an exact string match or a path-suffix match in
 * either direction. Semantics kept identical to HumanGatePanel's original (pre-extraction) copy.
 */
export function normalizePath(path?: string | null): string {
  return String(path ?? '').replaceAll('\\', '/');
}

export function matchesEditablePath(gitPath?: string | null, editablePath?: string | null): boolean {
  if (!gitPath || !editablePath) return false;
  const g = normalizePath(gitPath).replace(/^\.\/+/, '');
  const e = normalizePath(editablePath).replace(/^\.\/+/, '');
  return g === e || g.endsWith(`/${e}`);
}

export function matchesAnyEditablePath(
  gitPath?: string | null,
  editablePaths?: string[] | null,
): boolean {
  if (!gitPath || !Array.isArray(editablePaths) || editablePaths.length === 0) return false;
  // .hgsdlc/** — рантайм-staged-копии артефактов (видны в Changes после включения показа .hgsdlc),
  // но НЕ являются целью редактирования: submit пишет реальный файл workspace. Иначе staged-копия
  // ложно суффикс-совпадает с editable-путём и дублирует реальный артефакт в списке Editable.
  const g0 = normalizePath(gitPath).replace(/^\.\/+/, '');
  if (g0 === '.hgsdlc' || g0.startsWith('.hgsdlc/')) {
    if (g0 === '.hgsdlc' || !g0.startsWith('.hgsdlc/nodes/')) return false;
    return editablePaths.some((editablePath) => normalizePath(editablePath).replace(/^\.\/+/, '') === g0);
  }
  return editablePaths.some(
    (editablePath) =>
      matchesEditablePath(gitPath, editablePath) || matchesEditablePath(editablePath, gitPath),
  );
}
