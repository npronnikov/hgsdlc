/**
 * Чистые функции и константы форматирования для FlowDebugger. Порт из
 * FlowDebugger.jsx (строки 54-114 v1):
 *   - ACTIVE_RUN_STATUSES / DEBUG_VIEW_PANELS / NODE_EXEC_STATUS_COLORS /
 *     FLOW_DEBUGGER_INFO_PANEL_HEIGHT_STORAGE_KEY
 *   - runStatusColor / timeAgo / timeElapsed / isDraftVersion
 *
 * timeAgo/timeElapsed дублируются внутри RunListElapsed для изоляции ре-рендеров,
 * но здесь тоже живут — для потребителей, не ведущих per-second tick (ExecutionTimeline
 * для versions list, header-бейджи).
 */

import type { BadgeProps } from 'antd';
import type { TFunction } from 'i18next';
import { i18n } from '@shared/i18n';
import { ACTIVE_RUN_STATUSES } from '@shared/lib/ACTIVE_RUN_STATUSES';

// Реэкспорт ACTIVE_RUN_STATUSES из @shared (R7: один источник; в v1 было 4 копии).
// Локальный дубликат убран — RunsSidePanel и другие потребители берут отсюда,
// здесь это тонкая витрина над каноном.
export { ACTIVE_RUN_STATUSES };

/** Список панелей в dropdown Views (R9: порядок и ключи 1:1). */
export const DEBUG_VIEW_PANELS = [
  { key: 'versions', labelKey: 'flowDebug.panelVersions' },
  { key: 'runs', labelKey: 'flowDebug.panelRuns' },
  { key: 'graph', labelKey: 'flowDebug.panelGraph' },
  { key: 'timeline', labelKey: 'flowDebug.panelTimeline' },
  { key: 'info', labelKey: 'flowDebug.panelInformation' },
] as const;

/** Badge color для статуса node-execution (используется в infoPanelTitle). 1:1 с v1. */
export const NODE_EXEC_STATUS_COLORS: Record<string, BadgeProps['status']> = {
  succeeded: 'success',
  failed: 'error',
  running: 'processing',
  created: 'default',
  skipped: 'default',
};

/** Storage key для info-panel-height (отдельный от runConsole). */
export const FLOW_DEBUGGER_INFO_PANEL_HEIGHT_STORAGE_KEY = 'flowDebugger.infoPanelHeightPx';

/** Цвет badge для статуса run (используется в шапке и run-list). 1:1 с v1. */
export function runStatusColor(status: string | undefined): BadgeProps['status'] {
  if (status === 'completed') return 'success';
  if (status === 'failed' || status === 'crashed') return 'error';
  if (status === 'running' || status === 'created') return 'processing';
  if (status === 'waiting_gate' || status === 'human_takeover' || status === 'waiting_publish') {
    return 'warning';
  }
  if (status === 'cancelled') return 'default';
  return 'default';
}

/** "5m ago"-стиль относительного времени. 1:1 с v1. */
export function timeAgo(isoString: string | null | undefined, t: TFunction = i18n.t): string {
  if (!isoString) return '';
  const diff = Date.now() - new Date(isoString).getTime();
  const s = Math.floor(diff / 1000);
  if (s < 60) return t('flowDebug.timeAgoSeconds', { count: s });
  const m = Math.floor(s / 60);
  if (m < 60) return t('flowDebug.timeAgoMinutes', { count: m });
  const h = Math.floor(m / 60);
  return t('flowDebug.timeAgoHours', { count: h });
}

/** "5m 23s"-стиль elapsed (без tick — caller передаёт nowMs). 1:1 с v1. */
export function timeElapsed(isoStart: string | null | undefined, nowMs: number): string {
  if (!isoStart) return '';
  const s = Math.max(0, Math.floor((nowMs - new Date(isoStart).getTime()) / 1000));
  if (s < 60) return `${s}s`;
  const m = Math.floor(s / 60);
  return `${m}m ${s % 60}s`;
}

/** Проверка, что версия является draft (с учётом разных регистров status). 1:1 с v1. */
export function isDraftVersion(version: { status?: string } | null | undefined): boolean {
  return version?.status === 'DRAFT' || version?.status === 'draft';
}
