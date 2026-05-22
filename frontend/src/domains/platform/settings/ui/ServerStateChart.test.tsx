import { render, screen } from '@testing-library/react';
import dayjs from 'dayjs';
import { describe, expect, it } from 'vitest';

import { TESTIDS } from '@shared/index';
import type { ServerMetricSample } from '../model';
import { ServerStateChart } from './ServerStateChart';

const FROM = Date.parse('2026-08-20T10:00:00Z');
const TO = Date.parse('2026-08-20T11:00:00Z');
const GB = 1024 ** 3;

const samples: ServerMetricSample[] = [
  { captured_at: '2026-08-20T10:05:00Z', cpu_percent: 10, mem_used_bytes: 1 * GB, mem_total_bytes: 8 * GB },
  { captured_at: '2026-08-20T10:30:00Z', cpu_percent: 25, mem_used_bytes: 4 * GB, mem_total_bytes: 8 * GB },
  { captured_at: '2026-08-20T10:55:00Z', cpu_percent: 40, mem_used_bytes: 4 * GB, mem_total_bytes: 8 * GB },
];

function renderChart(
  data: ServerMetricSample[],
  props: { intervalSeconds?: number; bounds?: { from: number; to: number } } = {},
): ReturnType<typeof render> {
  const last = data[data.length - 1];
  return render(
    <ServerStateChart
      samples={data}
      bounds={props.bounds ?? { from: FROM, to: TO }}
      latest={
        last
          ? {
              cpuPercent: last.cpu_percent,
              memUsedBytes: last.mem_used_bytes,
              memTotalBytes: last.mem_total_bytes,
            }
          : null
      }
      byteUnits={['B', 'KB', 'MB', 'GB', 'TB']}
      intervalSeconds={props.intervalSeconds ?? 1800}
    />,
  );
}

describe('ServerStateChart', () => {
  it('renders a single 2px segment per series for a gapless fixture', () => {
    renderChart(samples);

    const cpuLines = screen.getAllByTestId(TESTIDS.serverState.cpuLine);
    const ramLines = screen.getAllByTestId(TESTIDS.serverState.ramLine);
    expect(cpuLines).toHaveLength(1);
    expect(ramLines).toHaveLength(1);
    expect(cpuLines[0]).toHaveAttribute('stroke', 'var(--chart-cpu)');
    expect(cpuLines[0]).toHaveAttribute('stroke-width', '2');
    expect(ramLines[0]).toHaveAttribute('stroke', 'var(--chart-ram)');
  });

  it('breaks the line at a time gap (server downtime) instead of interpolating', () => {
    renderChart(
      [
        { captured_at: '2026-08-20T10:05:00Z', cpu_percent: 10, mem_used_bytes: 1 * GB, mem_total_bytes: 8 * GB },
        { captured_at: '2026-08-20T10:05:30Z', cpu_percent: 12, mem_used_bytes: 2 * GB, mem_total_bytes: 8 * GB },
        { captured_at: '2026-08-20T10:40:00Z', cpu_percent: 40, mem_used_bytes: 4 * GB, mem_total_bytes: 8 * GB },
        { captured_at: '2026-08-20T10:40:30Z', cpu_percent: 45, mem_used_bytes: 4 * GB, mem_total_bytes: 8 * GB },
      ],
      { intervalSeconds: 10 },
    );

    expect(screen.getAllByTestId(TESTIDS.serverState.cpuLine)).toHaveLength(2);
    expect(screen.getAllByTestId(TESTIDS.serverState.ramLine)).toHaveLength(2);
  });

  it('renders a visible dot instead of an empty path for a single-sample segment', () => {
    renderChart([samples[0]!], { intervalSeconds: 10 });

    const cpuDot = screen.getAllByTestId(TESTIDS.serverState.cpuLine);
    expect(cpuDot).toHaveLength(1);
    expect(cpuDot[0]!.tagName.toLowerCase()).toBe('circle');
    expect(cpuDot[0]).toHaveAttribute('fill', 'var(--chart-cpu)');
    expect(screen.getAllByTestId(TESTIDS.serverState.ramLine)[0]!.tagName.toLowerCase()).toBe('circle');
  });

  it('places x-ticks on a round minute grid, not on width fractions of an arbitrary now', () => {
    const from = Date.parse('2026-08-20T10:07:00Z');
    const to = Date.parse('2026-08-20T11:07:00Z');
    const { container } = renderChart(samples, { bounds: { from, to } });

    const labels = [...container.querySelectorAll('svg text')]
      .map((node) => node.textContent ?? '')
      .filter((text) => /^\d{2}:\d{2}$/.test(text));
    const expected: string[] = [];
    for (let t = Math.ceil(from / 600_000) * 600_000; t <= to; t += 600_000) {
      expected.push(dayjs(t).format('HH:mm'));
    }
    expect(labels).toEqual(expected);
    expect(labels[0]).toBe(dayjs(Date.parse('2026-08-20T10:10:00Z')).format('HH:mm'));
  });

  it('shows the latest values in the legend badges', () => {
    renderChart(samples);

    expect(screen.getByTestId(TESTIDS.serverState.cpuBadge)).toHaveTextContent('CPU40%');
    expect(screen.getByTestId(TESTIDS.serverState.ramBadge)).toHaveTextContent('RAM4.0 GB / 8.0 GB');
  });

  it('breaks the CPU line at a null sample instead of drawing zero', () => {
    renderChart([
      { captured_at: '2026-08-20T10:05:00Z', cpu_percent: 10, mem_used_bytes: 1 * GB, mem_total_bytes: 8 * GB },
      { captured_at: '2026-08-20T10:30:00Z', cpu_percent: null, mem_used_bytes: 2 * GB, mem_total_bytes: 8 * GB },
      { captured_at: '2026-08-20T10:55:00Z', cpu_percent: 40, mem_used_bytes: 4 * GB, mem_total_bytes: 8 * GB },
    ]);

    expect(screen.getAllByTestId(TESTIDS.serverState.cpuLine)).toHaveLength(2);
    expect(screen.getAllByTestId(TESTIDS.serverState.ramLine)).toHaveLength(1);
  });

  it('renders the centered empty stub when there are no samples', () => {
    renderChart([]);

    expect(screen.getByText('No samples yet')).toBeInTheDocument();
    expect(screen.queryByTestId(TESTIDS.serverState.cpuLine)).not.toBeInTheDocument();
  });
});
