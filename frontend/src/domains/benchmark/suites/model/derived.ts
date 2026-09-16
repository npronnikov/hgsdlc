/**
 * Чистые вычисления макета бенчмарк-v2 (01-mockup-spec §4–§5). RU-тексты по
 * умолчанию — дословно из макета.
 */

import { SCORE_LADDER, SCORE_NULL_COLOR } from './constants';
import type { CellDto, CellStatus, JudgeOutRecord } from './types';

export function needsHuman(judgeOut: readonly JudgeOutRecord[]): boolean {
  return judgeOut.some((r) => r.needsHuman);
}

export type WorkSquareState = 'done' | 'run' | 'pending' | 'failed' | 'skipped';

/** Квадрат hero-WorkBar отражает клетку (task_j × variant_i), а не счётчик byCand. */
export function workSquareState(status: CellStatus | undefined): WorkSquareState {
  switch (status) {
    case 'done':
      return 'done';
    case 'running':
    case 'evaluating':
      return 'run';
    case 'failed':
      return 'failed';
    case 'skipped':
      return 'skipped';
    default:
      return 'pending';
  }
}

export function scoreColor(score: number | null): string {
  if (score == null) return SCORE_NULL_COLOR;
  return SCORE_LADDER.find((s) => score >= s.min)!.color;
}

export type ScoreBadgeClass = 's6' | 's5' | 's34' | 's12' | 'unk';

export function scoreBadgeClass(score: number | null): ScoreBadgeClass {
  if (score == null) return 'unk';
  return SCORE_LADDER.find((s) => score >= s.min)!.badge;
}

/** Целое — без дробной части, иначе один знак. */
export function fmtScore(v: number | null): string {
  if (v == null) return '—';
  return v % 1 ? v.toFixed(1) : String(v);
}

/** k → m → b, округление до сотых. */
export function fmtTok(t: number): string {
  if (t >= 1_000_000_000) return `${(t / 1_000_000_000).toFixed(2)}b`;
  if (t >= 1_000_000) return `${(t / 1_000_000).toFixed(2)}m`;
  return t >= 1000 ? `${(t / 1000).toFixed(2)}k` : String(t);
}

/** «чч:мм:сс»; часы не ограничены двумя разрядами. */
export function fmtMs(ms: number): string {
  const s = Math.round(ms / 1000);
  const p = (x: number) => String(x).padStart(2, '0');
  return `${p(Math.floor(s / 3600))}:${p(Math.floor((s % 3600) / 60))}:${p(s % 60)}`;
}

export function pluralWord(n: number, one: string, few: string, many: string): string {
  const d10 = n % 10;
  const d100 = n % 100;
  if (d10 === 1 && d100 !== 11) return one;
  if (d10 >= 2 && d10 <= 4 && (d100 < 12 || d100 > 14)) return few;
  return many;
}

/** slug из макета: autoKey кандидатов и значения опций override (j:…). */
export function slug(s: string): string {
  return String(s)
    .toLowerCase()
    .replace(/[^a-zа-яё0-9]+/gi, '-')
    .replace(/^-+|-+$/g, '');
}

/** Ключ кандидата из подписи; пусто → 'v{i+1}'. */
export function autoKey(label: string, index: number): string {
  return slug(label) || `v${index + 1}`;
}

/** Пин флоу без дубля версии, когда canonical сам её содержит (как BE displayPin). */
export function flowPin(flow: string, version: string): string {
  return flow.endsWith(`@${version}`) ? flow : `${flow}@${version}`;
}

/** «11.09 12:42» — created без года (макет §6.3). */
export function dateNoYear(iso: string): string {
  const d = new Date(iso);
  if (Number.isNaN(d.getTime())) return iso;
  const p = (x: number) => String(x).padStart(2, '0');
  return `${p(d.getDate())}.${p(d.getMonth() + 1)} ${p(d.getHours())}:${p(d.getMinutes())}`;
}

function round1(v: number): number {
  return Math.round(v * 10) / 10;
}

/** «−1.6» / «+0.3» / «0» — минус U+2212; используется в diff «почему проиграл». */
export function fmtDelta(v: number): string {
  const r = round1(v);
  const abs = fmtScore(Math.abs(r));
  return r < 0 ? `−${abs}` : r > 0 ? `+${abs}` : abs;
}

/** Победители строки задачи: ключи кандидатов с максимальным agg (равенство → ничья). */
export function taskWinnerKeys(cells: ReadonlyArray<CellDto | undefined>): string[] | null {
  const aggs = cells.filter((c): c is CellDto => c != null && c.agg != null);
  if (!aggs.length) return null;
  const max = Math.max(...aggs.map((a) => a.agg!));
  return aggs.filter((a) => a.agg === max).map((a) => a.variantKey);
}

export interface LossMetricRow {
  key: string;
  loserScore: number;
  winnerScore: number;
  /** loser − winner, округление до 0.1. */
  diff: number;
}

/** Одноимённые метрики проигравшей клетки против победителя строки, сильнейший провал первым. */
export function lossSummary(loser: CellDto, winner: CellDto): LossMetricRow[] {
  const winScores = new Map(winner.judgeOut.filter((r) => r.score != null).map((r) => [r.key, r.score!]));
  return loser.judgeOut
    .filter((r) => r.score != null && winScores.has(r.key))
    .map((r) => ({
      key: r.key,
      loserScore: r.score!,
      winnerScore: winScores.get(r.key)!,
      diff: round1(r.score! - winScores.get(r.key)!),
    }))
    .sort((a, b) => a.diff - b.diff);
}
