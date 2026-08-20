/**
 * ServerStateChart — inline-SVG график загрузки сервера: CPU % и RAM % на одной
 * оси 0–100, абсолютные ГБ — в легенде/тултипе. Без chart-библиотек.
 */

import { useEffect, useId, useMemo, useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import dayjs from 'dayjs';
import { TESTIDS } from '@shared/index';
import { formatBytes } from '../lib';
import { memPercent, type LatestServerState, type ServerStateWindowBounds } from '../model';
import type { ServerMetricSample } from '../model';

const HEIGHT = 220;
const FALLBACK_WIDTH = 640;
const PAD = { top: 12, right: 54, bottom: 24, left: 38 };
const Y_TICKS = [0, 25, 50, 75, 100];
const X_TICK_COUNT = 6;

interface ServerStateChartProps {
  samples: ServerMetricSample[];
  bounds: ServerStateWindowBounds;
  latest: LatestServerState | null;
  byteUnits: readonly string[];
}

interface Point {
  x: number;
  y: number;
}

/** Непрерывные сегменты: null-значение разрывает линию (не ноль). */
function buildSegments(points: Array<Point | null>): Point[][] {
  const segments: Point[][] = [];
  let current: Point[] = [];
  for (const point of points) {
    if (point) {
      current.push(point);
    } else if (current.length > 0) {
      segments.push(current);
      current = [];
    }
  }
  if (current.length > 0) segments.push(current);
  return segments;
}

const pathOf = (points: Point[]): string =>
  points.map((p, i) => `${i === 0 ? 'M' : 'L'}${p.x.toFixed(1)},${p.y.toFixed(1)}`).join(' ');

export function ServerStateChart({
  samples,
  bounds,
  latest,
  byteUnits,
}: ServerStateChartProps): JSX.Element {
  const { t } = useTranslation();
  const containerRef = useRef<HTMLDivElement>(null);
  const svgRef = useRef<SVGSVGElement>(null);
  const [width, setWidth] = useState(FALLBACK_WIDTH);
  const [hoverIndex, setHoverIndex] = useState<number | null>(null);
  const clipId = useId();

  useEffect(() => {
    const el = containerRef.current;
    if (!el || typeof ResizeObserver === 'undefined') return;
    const observer = new ResizeObserver((entries) => {
      const next = entries[0]?.contentRect?.width;
      if (next && next > 0) setWidth(Math.floor(next));
    });
    observer.observe(el);
    return () => observer.disconnect();
  }, []);

  const plotWidth = Math.max(60, width - PAD.left - PAD.right);
  const plotHeight = HEIGHT - PAD.top - PAD.bottom;
  const span = Math.max(1, bounds.to - bounds.from);
  const xOf = (time: number): number => PAD.left + ((time - bounds.from) / span) * plotWidth;
  const yOf = (percent: number): number => PAD.top + plotHeight * (1 - percent / 100);

  const points = useMemo(
    () =>
      samples.map((sample) => {
        const time = Date.parse(sample.captured_at);
        return Number.isFinite(time)
          ? {
              time,
              x: xOf(time),
              cpu: sample.cpu_percent == null ? null : { x: xOf(time), y: yOf(sample.cpu_percent) },
              ram:
                memPercent(sample) == null
                  ? null
                  : { x: xOf(time), y: yOf(memPercent(sample) as number) },
            }
          : null;
      }),
    // eslint-disable-next-line react-hooks/exhaustive-deps
    [samples, bounds.from, bounds.to, plotWidth, plotHeight],
  );

  const cpuSegments = useMemo(
    () => buildSegments(points.map((p) => (p ? p.cpu : null))),
    [points],
  );
  const ramSegments = useMemo(
    () => buildSegments(points.map((p) => (p ? p.ram : null))),
    [points],
  );

  const xTicks = useMemo(
    () =>
      Array.from({ length: X_TICK_COUNT }, (_, i) => ({
        x: PAD.left + (plotWidth * i) / (X_TICK_COUNT - 1),
        label: dayjs(bounds.from + (span * i) / (X_TICK_COUNT - 1)).format('HH:mm'),
      })),
    [bounds.from, span, plotWidth],
  );

  const lastCpu = cpuSegments[cpuSegments.length - 1]?.at(-1) ?? null;
  const lastRam = ramSegments[ramSegments.length - 1]?.at(-1) ?? null;

  const hoverSample = hoverIndex != null ? samples[hoverIndex] : null;
  const hoverPoint = hoverIndex != null ? points[hoverIndex] : null;

  const handleMouseMove = (event: React.MouseEvent<SVGSVGElement>): void => {
    const rect = svgRef.current?.getBoundingClientRect();
    if (!rect || points.length === 0) return;
    const px = event.clientX - rect.left;
    const time = bounds.from + ((px - PAD.left) / plotWidth) * span;
    let best = 0;
    let bestDelta = Infinity;
    points.forEach((point, index) => {
      if (!point) return;
      const delta = Math.abs(point.time - time);
      if (delta < bestDelta) {
        bestDelta = delta;
        best = index;
      }
    });
    setHoverIndex(best);
  };

  const cpuLabel =
    latest?.cpuPercent == null ? '—' : `${Math.round(latest.cpuPercent)}%`;
  const ramLabel = latest
    ? `${formatBytes(latest.memUsedBytes, byteUnits)} / ${formatBytes(latest.memTotalBytes, byteUnits)}`
    : '—';

  if (samples.length === 0) {
    return (
      <div
        style={{
          height: HEIGHT,
          display: 'flex',
          alignItems: 'center',
          justifyContent: 'center',
          border: '1px solid var(--border)',
          borderRadius: 6,
          color: 'var(--text-muted)',
          fontSize: 12.5,
        }}
      >
        {t('settingsPage.serverState.noData')}
      </div>
    );
  }

  return (
    <div data-testid={TESTIDS.serverState.chart}>
      <div style={{ display: 'flex', gap: 18, marginBottom: 6, alignItems: 'center' }}>
        <div
          data-testid={TESTIDS.serverState.cpuBadge}
          style={{ display: 'flex', gap: 6, alignItems: 'center', fontSize: 12, color: 'var(--text-secondary)' }}
        >
          <span style={{ width: 10, height: 3, borderRadius: 2, background: 'var(--chart-cpu)' }} />
          {t('settingsPage.serverState.cpu')}
          <b style={{ color: 'var(--text)' }}>{cpuLabel}</b>
        </div>
        <div
          data-testid={TESTIDS.serverState.ramBadge}
          style={{ display: 'flex', gap: 6, alignItems: 'center', fontSize: 12, color: 'var(--text-secondary)' }}
        >
          <span style={{ width: 10, height: 3, borderRadius: 2, background: 'var(--chart-ram)' }} />
          {t('settingsPage.serverState.ram')}
          <b style={{ color: 'var(--text)' }}>{ramLabel}</b>
        </div>
      </div>
      <div ref={containerRef} style={{ position: 'relative', width: '100%' }}>
        <svg
          ref={svgRef}
          width={width}
          height={HEIGHT}
          style={{ display: 'block', overflow: 'visible' }}
          onMouseMove={handleMouseMove}
          onMouseLeave={() => setHoverIndex(null)}
        >
          <defs>
            <clipPath id={clipId}>
              <rect x={PAD.left} y={PAD.top - 2} width={plotWidth} height={plotHeight + 4} />
            </clipPath>
          </defs>
          {Y_TICKS.map((tick) => (
            <g key={tick}>
              <line
                x1={PAD.left}
                x2={PAD.left + plotWidth}
                y1={yOf(tick)}
                y2={yOf(tick)}
                stroke="var(--border)"
                strokeWidth={1}
                shapeRendering="crispEdges"
              />
              <text
                x={PAD.left - 6}
                y={yOf(tick) + 3}
                textAnchor="end"
                fontSize={10}
                fill="var(--text-muted)"
              >
                {tick}%
              </text>
            </g>
          ))}
          {xTicks.map((tick) => (
            <text
              key={tick.x}
              x={tick.x}
              y={HEIGHT - 6}
              textAnchor="middle"
              fontSize={10}
              fill="var(--text-muted)"
            >
              {tick.label}
            </text>
          ))}
          <g clipPath={`url(#${clipId})`}>
            {cpuSegments.map((segment, index) => (
              <path
                key={`cpu-${index}`}
                data-testid={TESTIDS.serverState.cpuLine}
                d={pathOf(segment)}
                fill="none"
                stroke="var(--chart-cpu)"
                strokeWidth={2}
                strokeLinejoin="round"
              />
            ))}
            {ramSegments.map((segment, index) => (
              <path
                key={`ram-${index}`}
                data-testid={TESTIDS.serverState.ramLine}
                d={pathOf(segment)}
                fill="none"
                stroke="var(--chart-ram)"
                strokeWidth={2}
                strokeLinejoin="round"
              />
            ))}
          </g>
          {lastCpu && (
            <g>
              <circle cx={PAD.left + plotWidth + 4} cy={lastCpu.y} r={3} fill="var(--chart-cpu)" />
              <text
                x={PAD.left + plotWidth + 10}
                y={lastCpu.y + 3}
                fontSize={10}
                fill="var(--text-secondary)"
              >
                {t('settingsPage.serverState.cpu')}
              </text>
            </g>
          )}
          {lastRam && (
            <g>
              <circle cx={PAD.left + plotWidth + 4} cy={lastRam.y} r={3} fill="var(--chart-ram)" />
              <text
                x={PAD.left + plotWidth + 10}
                y={lastRam.y + 3}
                fontSize={10}
                fill="var(--text-secondary)"
              >
                {t('settingsPage.serverState.ram')}
              </text>
            </g>
          )}
          {hoverPoint && hoverSample && (
            <g pointerEvents="none">
              <line
                x1={hoverPoint.x}
                x2={hoverPoint.x}
                y1={PAD.top}
                y2={PAD.top + plotHeight}
                stroke="var(--border-strong)"
                strokeWidth={1}
              />
              {hoverPoint.cpu && (
                <circle cx={hoverPoint.cpu.x} cy={hoverPoint.cpu.y} r={3.5} fill="var(--chart-cpu)" />
              )}
              {hoverPoint.ram && (
                <circle cx={hoverPoint.ram.x} cy={hoverPoint.ram.y} r={3.5} fill="var(--chart-ram)" />
              )}
            </g>
          )}
        </svg>
        {hoverPoint && hoverSample && (
          <div
            style={{
              position: 'absolute',
              left: Math.min(Math.max(hoverPoint.x + 12, 4), Math.max(4, width - 190)),
              top: 6,
              pointerEvents: 'none',
              background: 'var(--surface)',
              border: '1px solid var(--border)',
              borderRadius: 6,
              boxShadow: 'var(--shadow-1)',
              padding: '6px 10px',
              fontSize: 11.5,
              lineHeight: 1.6,
              color: 'var(--text-secondary)',
              whiteSpace: 'nowrap',
            }}
          >
            <div style={{ color: 'var(--text-muted)' }}>
              {dayjs(hoverSample.captured_at).format('HH:mm:ss')}
            </div>
            <div>
              {t('settingsPage.serverState.cpu')}:{' '}
              <b style={{ color: 'var(--chart-cpu)' }}>
                {hoverSample.cpu_percent == null
                  ? '—'
                  : `${Math.round(hoverSample.cpu_percent)}%`}
              </b>
            </div>
            <div>
              {t('settingsPage.serverState.ram')}:{' '}
              <b style={{ color: 'var(--chart-ram)' }}>
                {formatBytes(hoverSample.mem_used_bytes, byteUnits)} /{' '}
                {formatBytes(hoverSample.mem_total_bytes, byteUnits)}
                {memPercent(hoverSample) == null
                  ? ''
                  : ` (${Math.round(memPercent(hoverSample) as number)}%)`}
              </b>
            </div>
          </div>
        )}
      </div>
    </div>
  );
}
