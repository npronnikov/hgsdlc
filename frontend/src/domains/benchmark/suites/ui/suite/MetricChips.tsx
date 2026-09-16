/**
 * MetricChips — чипы телеметрии клетки и Σ-чипы шапки колонки кандидата (макет §5.7):
 * порядок строго время → исходящие → входящие → кэш; только информация,
 * в agg не входят.
 */

import { useTranslation } from 'react-i18next';
import { Tooltip } from 'antd';
import { fmtMs, fmtTok } from '../../model/derived';
import type { CellMetrics } from '../../model/types';

export const M_COLORS = {
  tokOut: '#c41d7f',
  tokIn: '#531dab',
  tokCached: '#08979c',
  dur: '#475569',
} as const;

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

/** Порядок чипов клетки строго: время → исходящие → входящие → кэш. */
export function metricsChips(m: CellMetrics): MetricChip[] {
  return [
    { kind: 'dur', color: M_COLORS.dur, text: fmtMs(m.durationMs) },
    { kind: 'tokOut', color: M_COLORS.tokOut, text: fmtTok(m.tokOut) },
    { kind: 'tokIn', color: M_COLORS.tokIn, text: fmtTok(m.tokIn) },
    { kind: 'tokCached', color: M_COLORS.tokCached, text: fmtTok(m.tokCached) },
  ];
}

/** tokens=false — тогл панели «Токены»: нет»: остаются только чипы времени. */
export function MetricChips({ metrics, tokens = true }: { metrics: CellMetrics; tokens?: boolean }): JSX.Element {
  return (
    <span className="mrow">
      {metricsChips(metrics)
        .filter((c) => tokens || c.kind === 'dur')
        .map((c) => (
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

/** Σ-чипы шапки колонки кандидата: суммарное время + суммы токенов. */
export function MetricSumChips({ metrics, tokens = true }: { metrics: VariantSumMetrics; tokens?: boolean }): JSX.Element {
  const items = [
    { kind: 'sumDur', color: M_COLORS.dur, text: fmtMs(metrics.sumDurationMs) },
    { kind: 'sumTokOut', color: M_COLORS.tokOut, text: fmtTok(metrics.tokOut) },
    { kind: 'sumTokIn', color: M_COLORS.tokIn, text: fmtTok(metrics.tokIn) },
    { kind: 'sumTokCached', color: M_COLORS.tokCached, text: fmtTok(metrics.tokCached) },
  ].filter((i) => tokens || i.kind === 'sumDur');
  return (
    <span className="mrow">
      {items.map((i) => (
        <Chip key={i.kind} {...i} />
      ))}
    </span>
  );
}
