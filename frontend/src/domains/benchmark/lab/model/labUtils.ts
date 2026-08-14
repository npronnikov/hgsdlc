/**
 * Чистые функции BenchmarkLab, перенесённые из frontend/src/utils/benchmarkLabFormat.js.
 *
 * НЕ в @domains/benchmark/lib (там — только форматтеры verdict/run-status/run-info,
 * расшаренные между cases и lab). Здесь — Lab-специфичные хелперы: version-резолверы,
 * line-comment парсеры, file-tree builder, file-diff детектор, shortId/formatBytes.
 *
 * detectLanguage/formatDate НЕ дублируются — импортируются из @shared/index.
 */

import type { TFunction } from 'i18next';
import type {
  LabResultFile,
  LabFileTreeNode,
  LabLineComment,
  LabSkillVersion,
} from './types';

/** Цвет статуса BenchRun для Tag. */
export function benchmarkRunStatusColor(
  status: string | null | undefined,
): 'default' | 'success' | 'error' | 'processing' | 'warning' {
  const normalized = String(status || '').toUpperCase();
  if (normalized === 'COMPLETED') return 'success';
  if (normalized === 'FAILED') return 'error';
  if (normalized === 'RUNNING' || normalized === 'CREATED') return 'processing';
  if (
    normalized === 'WAITING_COMPARISON'
    || normalized === 'WAITING_GATE'
    || normalized === 'WAITING_PUBLISH'
  ) return 'warning';
  if (normalized === 'PUBLISH_FAILED') return 'error';
  return 'default';
}

/** Короткая подпись id (первые 8 символов). */
export function shortId(id: string | null | undefined): string {
  if (!id) return '—';
  return String(id).slice(0, 8);
}

/** Подпись для Run B без артефакта. */
export function formatWithoutArtifactShort(
  artifactType: string | null | undefined,
  t: TFunction,
): string {
  if (artifactType === 'SKILL') return t('benchmark.woSkill');
  return t('benchmark.woArtifact');
}

/** Подпись для отсутствующего артефакта в Versions-панели. */
export function formatNoArtifactLabel(
  artifactType: string | null | undefined,
  t: TFunction,
): string {
  if (artifactType === 'SKILL') return t('benchmark.noSkill');
  return t('benchmark.noArtifact');
}

function normalizeId(value: unknown): string | null {
  const text = String(value || '').trim();
  return text ? text.toLowerCase() : null;
}

/** Проверяет, что комментарий относится к текущему run (по run_id или benchmark_run_id). */
export function isCommentForRun(
  commentRunId: unknown,
  runRef: string | null | undefined,
  benchmarkRunId: string | null | undefined,
): boolean {
  const commentId = normalizeId(commentRunId);
  if (!commentId) return true;
  const runId = normalizeId(runRef);
  const benchId = normalizeId(benchmarkRunId);
  if (runId && commentId === runId) return true;
  if (benchId && commentId === benchId) return true;
  return false;
}

/** Нормализует массив линейных комментариев (валидация + приведение полей). */
export function normalizeLineComments(value: unknown): LabLineComment[] {
  if (!Array.isArray(value)) return [];
  return value.reduce<LabLineComment[]>((acc, item) => {
    const raw = (item ?? {}) as Record<string, unknown>;
    const path = String(raw.path || '').trim();
    const sideRaw = String(raw.side || '').toUpperCase();
    const side = sideRaw === 'A' || sideRaw === 'B' ? sideRaw : null;
    const benchmarkRunId = normalizeId(raw.benchmark_run_id);
    const runIdRaw = normalizeId(raw.run_id);
    const runId = runIdRaw && runIdRaw !== benchmarkRunId ? runIdRaw : null;
    const line = Number(raw.line || 0);
    const text = String(raw.text || '').trim();
    if (!path || !side || !Number.isInteger(line) || line < 1 || !text) {
      return acc;
    }
    acc.push({
      id: raw.id ? String(raw.id) : `${benchmarkRunId || 'benchmark'}:${runId || side}:${path}:${line}`,
      benchmark_run_id: benchmarkRunId,
      run_id: runId,
      path,
      side,
      line,
      text,
      created_at: (raw.created_at as string | undefined) || new Date().toISOString(),
    });
    return acc;
  }, []);
}

/** Парсит line_comments_json (строка → массив). */
export function parseLineCommentsJson(raw: unknown): LabLineComment[] {
  if (typeof raw !== 'string' || raw.trim() === '') {
    return [];
  }
  try {
    return normalizeLineComments(JSON.parse(raw));
  } catch {
    return [];
  }
}

/** Сериализует массив комментариев в line_comments_json. */
export function toLineCommentsJson(comments: unknown): string {
  return JSON.stringify(normalizeLineComments(comments));
}

/** Парсит major-часть версии ('1.2' → 1). */
export function parseMajor(version: string | null | undefined): number | null {
  if (!version) return null;
  const parts = String(version).split('.');
  const major = parts[0];
  if (major === undefined) return null;
  const parsed = Number.parseInt(major, 10);
  return Number.isFinite(parsed) ? parsed : null;
}

function isUuidLike(value: unknown): boolean {
  return /^[0-9a-f]{8}-[0-9a-f]{4}-[1-5][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/i.test(
    String(value || '').trim(),
  );
}

/** Человекочитаемая подпись версии (не UUID). */
export function resolveReadableVersion(
  artifactVersion: LabSkillVersion | null | undefined,
): string {
  if (!artifactVersion) return '';
  const direct = String(
    artifactVersion.version_display
      || artifactVersion.version_label
      || artifactVersion.version
      || '',
  ).trim();
  if (direct && !isUuidLike(direct)) {
    return direct;
  }
  const canonical = String(artifactVersion.canonical_name || '').trim();
  if (canonical.includes('@')) {
    const fromCanonical = canonical.split('@').pop()?.trim();
    if (fromCanonical) {
      return fromCanonical;
    }
  }
  return direct || '';
}

/** Находит человекочитаемую подпись версии по её id. */
export function resolveVersionLabelById(
  versions: LabSkillVersion[] | null | undefined,
  versionId: string | null | undefined,
): string | null {
  if (!versionId) return null;
  const normalizedId = String(versionId);
  const version = (versions || []).find(
    (item) => String(item.version_id || '') === normalizedId,
  );
  return resolveReadableVersion(version) || null;
}

/** Резолвит итоговый version_id для использования в payload рана. */
export function resolveEffectiveVersionId(
  selectedVersionId: string | null | undefined,
  versions: LabSkillVersion[] | null | undefined,
): string | null {
  const normalizedSelected = selectedVersionId ? String(selectedVersionId) : null;
  if (normalizedSelected) {
    const exists = (versions || []).some(
      (item) => String(item.version_id || '') === normalizedSelected,
    );
    if (exists) {
      return normalizedSelected;
    }
  }
  const latest = (versions || []).find((item) => item?.version_id);
  return latest?.version_id || null;
}

/** Строит treeData для Results-таблицы из плоского списка файлов. */
export function toTreeData(files: LabResultFile[]): LabFileTreeNode[] {
  interface TreeNode {
    __children: Record<string, TreeNode>;
    __path: string | null;
  }
  const root: Record<string, TreeNode> = {};

  files.forEach((file) => {
    const parts = String(file.path || '').split('/').filter(Boolean);
    if (parts.length === 0) return;
    let node: Record<string, TreeNode> = root;
    parts.forEach((part, index) => {
      if (!node[part]) node[part] = { __children: {}, __path: null };
      if (index === parts.length - 1) {
        const target = node[part];
        if (target) target.__path = file.path;
      }
      const next = node[part]?.__children;
      if (next) node = next;
    });
  });

  const buildNodes = (obj: Record<string, TreeNode>, prefix = ''): LabFileTreeNode[] =>
    Object.keys(obj)
      .sort((a, b) => a.localeCompare(b))
      .map((name) => {
        const item = obj[name];
        if (!item) {
          return { key: `${prefix}/${name}`, title: name, isLeaf: false };
        }
        const key = item.__path || `${prefix}/${name}`;
        const children = buildNodes(item.__children, key);
        return {
          key,
          title: name,
          children: children.length > 0 ? children : undefined,
          isLeaf: Boolean(item.__path),
        };
      });

  return buildNodes(root);
}

/** Форматирует размер файла в B/KB/MB/GB. */
export function formatBytes(value: unknown): string {
  const size = Number(value || 0);
  if (!Number.isFinite(size) || size <= 0) {
    return '0 B';
  }
  if (size < 1024) {
    return `${size} B`;
  }
  const units = ['KB', 'MB', 'GB'];
  let current = size / 1024;
  let idx = 0;
  while (current >= 1024 && idx < units.length - 1) {
    current /= 1024;
    idx += 1;
  }
  return `${current.toFixed(current >= 10 || idx === 0 ? 1 : 2)} ${units[idx]}`;
}

/** Детектор изменений файла в Results-таблице. */
export function isFileDifferent(file: LabResultFile | null | undefined): boolean {
  if (!file) return false;
  const existsA = Boolean(file.exists_a);
  const existsB = Boolean(file.exists_b);
  if (existsA !== existsB) return true;
  if (!existsA && !existsB) return false;

  const binaryA = Boolean(file.binary_a);
  const binaryB = Boolean(file.binary_b);
  if (binaryA !== binaryB) return true;
  if (binaryA && binaryB) {
    return Number(file.size_bytes_a || 0) !== Number(file.size_bytes_b || 0);
  }

  const contentA = String(file.content_a || '');
  const contentB = String(file.content_b || '');
  return contentA !== contentB;
}

/** Цвет chip'а «rerun» в списке ранов. */
export const BENCH_LAB_RUN_CHIP_COLORS: Record<'rerun', string> = {
  rerun: '#4f46e5',
};

/** Список панелей Lab (1:1 с BENCHMARK_LAB_PANELS v1). */
export const BENCHMARK_LAB_PANELS = [
  { key: 'versions', label: 'Versions' },
  { key: 'runs', label: 'Runs' },
  { key: 'workbench', label: 'Workbench' },
  { key: 'info', label: 'Run Info' },
  { key: 'verdict', label: 'Review Verdict' },
] as const;

/** Опции фильтра Results-таблицы. */
export const FILE_FILTER_OPTIONS = [
  { label: 'Different', value: 'different' },
  { label: 'All', value: 'all' },
  { label: 'Same', value: 'same' },
] as const;

export type ResultsFileFilter = (typeof FILE_FILTER_OPTIONS)[number]['value'];

/** Резолвит resource_version для draft-сохранения (matching draft по major). */
export function computeEffectiveDraftResourceVersion(
  versions: LabSkillVersion[] | null | undefined,
  currentVersion: string | null | undefined,
  fallbackResourceVersion: number | null | undefined,
): number {
  const major = parseMajor(currentVersion);
  if (major === null) {
    return fallbackResourceVersion ?? 0;
  }
  const matchingDraft = (versions || []).find(
    (item) => item.status === 'draft' && parseMajor(item.version) === major,
  );
  if (matchingDraft) {
    return matchingDraft.resource_version ?? 0;
  }
  return fallbackResourceVersion ?? 0;
}
