/**
 * Чистые (без React/сети) утилиты для домена runtime/run-detail. Машиная граница
 * model: эти функции НЕ делают apiRequest, НЕ зависят от @domains/runtime/*.
 * Форматтеры дат реэкспортируются из @shared/lib/format (R7: один источник).
 */

import { formatDateTimeLocale, formatDuration as formatElapsedDuration } from '@shared/lib/format';
import type {
  AnyRecord,
  LoadedSkill,
  NodeArtifact,
  NormalizedStepSummary,
  ParsedSkillRef,
  ProducedArtifactRow,
} from './types';

const DIRECT_PUSH_ERROR_HINTS: Record<string, string> = {
  TARGET_BRANCH_MOVED: 'Target branch moved before publish. Retry the run after syncing with latest target branch state.',
  TARGET_PUSH_REJECTED: 'Remote rejected direct push (non-fast-forward or policy). Re-run from fresh branch state.',
  TARGET_PUSH_AUTH_FAILED: 'Authentication failed for direct push. Check SCM credentials and permissions.',
  TARGET_SYNC_FAILED: 'Failed to fetch target branch before push. Check network/remote availability.',
};

/** Подсказки по error_code publish-фазы, общие для всех publish-режимов. */
const PUBLISH_ERROR_HINTS: Record<string, string> = {
  ...DIRECT_PUSH_ERROR_HINTS,
  PR_CLOSED_WITHOUT_MERGE: 'Pull request was closed without merge. Retry publish to open a fresh pull request from the work branch.',
};

export { DIRECT_PUSH_ERROR_HINTS, PUBLISH_ERROR_HINTS };

const STATUS_COLORS: Record<string, string> = {
  succeeded: 'success',
  failed: 'error',
  running: 'processing',
  created: 'default',
  skipped: 'default',
};

// Общие viewer-опции Monaco для read-only просмотров (as const обязателен — wordWrap union).
export const READONLY_MONACO_VIEWER_OPTIONS = {
  readOnly: true,
  minimap: { enabled: false },
  scrollBeyondLastLine: false,
  wordWrap: 'on',
} as const;

export function shortSha(value: unknown): string {
  if (!value) {
    return '—';
  }
  return String(value).slice(0, 10);
}

export { formatDateTimeLocale as formatDateTime };

// Канон [H:]MM:SS — shared/lib/format formatDuration (R7: один источник).
export { formatElapsedDuration };

export function formatRunElapsed(startedAt: unknown, finishedAt: unknown, nowTimestamp: number): string {
  if (!startedAt) {
    return '—';
  }
  const startedTimestamp = new Date(startedAt as string).getTime();
  if (!Number.isFinite(startedTimestamp)) {
    return '—';
  }
  const finishedTimestamp = finishedAt ? new Date(finishedAt as string).getTime() : NaN;
  const effectiveEnd = Number.isFinite(finishedTimestamp) ? finishedTimestamp : nowTimestamp;
  const diffMs = Math.max(0, effectiveEnd - startedTimestamp);
  return formatElapsedDuration(diffMs / 1000);
}

export function parseCanonicalSkillRef(skillRef: unknown): ParsedSkillRef | null {
  if (!skillRef) {
    return null;
  }
  const raw = String(skillRef).trim();
  const atIndex = raw.lastIndexOf('@');
  if (atIndex <= 0 || atIndex >= raw.length - 1) {
    return null;
  }
  return {
    ref: raw,
    skillId: raw.slice(0, atIndex),
    version: raw.slice(atIndex + 1),
  };
}

export function normalizeStepSummary(stepSummaryJson: unknown): NormalizedStepSummary {
  if (stepSummaryJson === null || stepSummaryJson === undefined || stepSummaryJson === '') {
    return { content: '', language: 'json', invalidJson: false, isEmpty: true };
  }
  if (typeof stepSummaryJson === 'object') {
    return {
      content: JSON.stringify(stepSummaryJson, null, 2),
      language: 'json',
      invalidJson: false,
      isEmpty: false,
    };
  }
  const raw = String(stepSummaryJson);
  try {
    return {
      content: JSON.stringify(JSON.parse(raw), null, 2),
      language: 'json',
      invalidJson: false,
      isEmpty: false,
    };
  } catch {
    return { content: raw, language: 'plaintext', invalidJson: true, isEmpty: false };
  }
}

// ───── glob/path helpers для matching produced-artifacts ─────

export function normalizeScope(value: unknown): string {
  return String(value || 'run').trim().toLowerCase() === 'project' ? 'project' : 'run';
}

export function normalizePath(value: unknown): string {
  return String(value || '').trim().replace(/\\/g, '/');
}

function hasGlobSyntax(value: string): boolean {
  return /[*?[\]]/.test(value);
}

function escapeRegexChar(value: string): string {
  return value.replace(/[|\\{}()[\]^$+?.]/g, '\\$&');
}

function globToRegex(glob: string): RegExp {
  const source = normalizePath(glob);
  let pattern = '';
  for (let i = 0; i < source.length; i += 1) {
    const char = source[i] ?? '';
    if (char === '*') {
      const next = source[i + 1];
      if (next === '*') {
        const after = source[i + 2];
        if (after === '/') {
          pattern += '(?:.*/)?';
          i += 2;
          continue;
        }
        pattern += '.*';
        i += 1;
        continue;
      }
      pattern += '[^/]*';
      continue;
    }
    if (char === '?') {
      pattern += '[^/]';
      continue;
    }
    if (char === '[') {
      const closeIndex = source.indexOf(']', i + 1);
      if (closeIndex > i + 1) {
        pattern += source.slice(i, closeIndex + 1);
        i = closeIndex;
        continue;
      }
    }
    pattern += escapeRegexChar(char);
  }
  return new RegExp(`^${pattern}$`);
}

function globMatchesPath(path: string, pattern: string): boolean {
  const normalizedPath = normalizePath(path).replace(/^\/+/, '');
  const normalizedPattern = normalizePath(pattern).replace(/^\/+/, '');
  if (!normalizedPath || !normalizedPattern) {
    return false;
  }
  try {
    const regex = globToRegex(normalizedPattern);
    if (regex.test(normalizedPath)) {
      return true;
    }
    const segments = normalizedPath.split('/');
    for (let i = 1; i < segments.length; i += 1) {
      if (regex.test(segments.slice(i).join('/'))) {
        return true;
      }
    }
    return false;
  } catch {
    return false;
  }
}

export function pathMatchesDeclaration(artifactPath: unknown, declaredPath: unknown): boolean {
  const normalizedDeclared = normalizePath(declaredPath);
  if (!normalizedDeclared) {
    return false;
  }
  const normalizedArtifact = normalizePath(artifactPath);
  if (normalizedArtifact === normalizedDeclared) {
    return true;
  }
  if (hasGlobSyntax(normalizedDeclared)) {
    return globMatchesPath(normalizedArtifact, normalizedDeclared);
  }
  return normalizedArtifact.endsWith(`/${normalizedDeclared}`);
}

/**
 * Строит строки для таблицы produced-artifacts: матчинг деклараций из
 * nodeModel.producedArtifacts с реально созданными node-артефактами.
 */
export function buildProducedArtifactRows(
  producedArtifacts: AnyRecord[] | null | undefined,
  nodeArtifacts: NodeArtifact[],
): ProducedArtifactRow[] {
  if (!Array.isArray(producedArtifacts) || producedArtifacts.length === 0) {
    return [];
  }
  return producedArtifacts.map((requirement, index) => {
    const path = normalizePath(requirement?.path);
    const scope = normalizeScope(requirement?.scope);
    const artifact = nodeArtifacts.find((candidate) => (
      normalizeScope(candidate?.scope) === scope
        && pathMatchesDeclaration(candidate?.path, path)
    )) as AnyRecord | null ?? null;
    return {
      key: `${scope}:${path || `artifact-${index}`}:${index}`,
      index: index + 1,
      path,
      scope,
      required: requirement?.required === true,
      modifiable: requirement?.modifiable === true,
      artifact,
    };
  });
}

export { STATUS_COLORS };

/** Заглушка-маркер для LoadedSkill с ошибкой. */
export function makeErroredSkill(ref: string, error: string): LoadedSkill {
  return { ref, path: null, textContent: '', error };
}
