/**
 * MetricChips — чипы телеметрии клетки и Σ-чипы шапки колонки кандидата (макет §5.7):
 * порядок строго исходящие → входящие → кэш → время; только информация,
 * в agg не входят.
 */

import { useTranslation } from 'react-i18next';
import { Tooltip } from 'antd';
import { fmtMs, fmtTok, type DurUnits } from '../../model/derived';
import type { CellMetrics } from '../../model/types';

export const M_COLORS = {
  tokOut: '#c41d7f',
  tokIn: '#531dab',
  tokCached: '#08979c',
  dur: '#475569',
} as const;

function durUnits(t: (key: string) => string): DurUnits {
  return { min: t('bench.cell.metrics.unitMin'), sec: t('bench.cell.metrics.unitSec') };
}

function Chip({ kind, color, text }: { kind: string; color: string; text: string }): JSX.Element {
  const { t } = useTranslation();
  return (
    <Tooltip title={t(`bench.cell.metrics.${kind}`)} placement="top">
      <span className="mchip" style={{ color }}>
        <span className="msq" style={{ background: color }} />
        {text}
      </span>
    </Tooltip>
  );
}

export interface MetricChip {
  kind: 'tokOut' | 'tokIn' | 'tokCached' | 'dur';
  color: string;
  text: string;
}

/** Порядок чипов клетки строго: исходящие → входящие → кэш → время. */
export function metricsChips(m: CellMetrics, units: DurUnits = { min: 'мин', sec: 'с' }): MetricChip[] {
  return [
    { kind: 'tokOut', color: M_COLORS.tokOut, text: fmtTok(m.tokOut) },
    { kind: 'tokIn', color: M_COLORS.tokIn, text: fmtTok(m.tokIn) },
    { kind: 'tokCached', color: M_COLORS.tokCached, text: fmtTok(m.tokCached) },
    { kind: 'dur', color: M_COLORS.dur, text: fmtMs(m.durationMs, units) },
  ];
}

export function MetricChips({ metrics }: { metrics: CellMetrics }): JSX.Element {
  const { t } = useTranslation();
  return (
    <span className="mrow">
      {metricsChips(metrics, durUnits(t)).map((c) => (
        <Chip key={c.kind} {...c} />
      ))}
    </span>
  );
}

export interface VariantSumMetrics {
  tokIn: number;
  tokOut: number;
  tokCached: number;
  /** Σ времени работы флоу по клеткам кандидата с метриками. */
  sumDurationMs: number;
}

/** Σ-чипы шапки колонки кандидата: суммы токенов + суммарное время. */
export function MetricSumChips({ metrics }: { metrics: VariantSumMetrics }): JSX.Element {
  const { t } = useTranslation();
  const items = [
    { kind: 'sumTokOut', color: M_COLORS.tokOut, text: fmtTok(metrics.tokOut) },
    { kind: 'sumTokIn', color: M_COLORS.tokIn, text: fmtTok(metrics.tokIn) },
    { kind: 'sumTokCached', color: M_COLORS.tokCached, text: fmtTok(metrics.tokCached) },
    { kind: 'sumDur', color: M_COLORS.dur, text: fmtMs(metrics.sumDurationMs, durUnits(t)) },
  ];
  return (
    <span className="mrow">
      {items.map((i) => (
        <Chip key={i.kind} {...i} />
      ))}
    </span>
  );
}
