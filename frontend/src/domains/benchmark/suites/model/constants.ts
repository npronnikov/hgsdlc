/**
 * Словари макета бенчмарк-v2 (01-mockup-spec §2). Глиф/цвет закрепляются
 * за кандидатом по ordinal на всё приложение. Подписи — только через ключи
 * bench.* (locales), словари дают тон/иконку/цвет.
 */

import type { CellStatus, SuiteStatus } from './types';

export const GLYPHS = ['●', '■', '◆', '✦', '⬢', '▲', '▼', '◈', '✚', '✜'] as const;
export const CAND_COLORS = ['#1677ff', '#722ed1', '#13c2c2', '#fa8c16', '#eb2f96', '#52c41a', '#d48806', '#531dab', '#c41d7f', '#08979c'] as const;

/** M×K ≥ 100 → квадраты прогресса сливаются в линии. */
export const MERGE_THRESHOLD = 100;

export function candGlyph(ordinal: number): string {
  const i = ((ordinal % GLYPHS.length) + GLYPHS.length) % GLYPHS.length;
  return GLYPHS[i]!;
}

export function candColor(ordinal: number): string {
  const i = ((ordinal % CAND_COLORS.length) + CAND_COLORS.length) % CAND_COLORS.length;
  return CAND_COLORS[i]!;
}

export type StatusTone = 'plain' | 'info' | 'cyan' | 'ok' | 'err' | 'warn';

/** Тон тега статуса клетки (макет §2.1); подпись — i18n-ключ bench.cell.status.<key>. */
export const STATUS: Record<CellStatus, { tone: StatusTone }> = {
  pending: { tone: 'plain' },
  running: { tone: 'info' },
  evaluating: { tone: 'cyan' },
  done: { tone: 'ok' },
  failed: { tone: 'err' },
  skipped: { tone: 'warn' },
};

/** Иконка статуса эксперимента в реестре/hero (макет §2.2); тултип — i18n-ключ bench.suite.status.<key>. */
export const UI_STATUS: Record<SuiteStatus, { icon: 'dot' | 'ok' | 'err' | 'off'; color: string }> = {
  running: { icon: 'dot', color: '#1677ff' },
  evaluating: { icon: 'dot', color: '#1677ff' },
  completed: { icon: 'ok', color: '#389e0d' },
  failed: { icon: 'err', color: '#cf1322' },
  cancelled: { icon: 'off', color: '#8c8c8c' },
};

/** Суффикс i18n-ключа bench.gates.*: значение enum 'auto_approve' → ключ 'auto'. */
export const gatesI18nKey = (m: string): string => (m === 'auto_approve' ? 'auto' : 'manual');

/** Лестница по десятичному значению (не Math.round): ≥4.8 · ≥4 · ≥3 · ниже. */
export const SCORE_LADDER = [
  { min: 4.8, color: '#389e0d', badge: 's6' },
  { min: 4, color: '#0958d9', badge: 's5' },
  { min: 3, color: '#d46b08', badge: 's34' },
  { min: 0, color: '#cf1322', badge: 's12' },
] as const;

export const SCORE_NULL_COLOR = 'var(--text-3)';
