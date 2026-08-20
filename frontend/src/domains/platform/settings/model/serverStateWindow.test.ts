/**
 * Пины оконной математики графика «Состояние сервера»:
 *   - текущее окно анкерится к now (to=now, from=now-окно);
 *   - шаг назад = сдвиг обеих границ на размер окна;
 *   - «вперёд» запрещён на текущем окне (epsilon на устаревший now) и разрешён на прошлом;
 *   - deriveLatest берёт последний сэмпл ASC-выборки, пустая выборка → null;
 *   - memPercent = used/total*100, total<=0 → null.
 */
import { describe, expect, it } from 'vitest';

import { canStepForward, deriveLatest, memPercent, windowBounds } from './serverStateWindow';
import type { ServerMetricSample } from './types';

const NOW = Date.UTC(2026, 7, 20, 12, 0, 0); // 2026-08-20T12:00:00Z
const HOUR = 60 * 60_000;

function sample(capturedAt: string, over: Partial<ServerMetricSample> = {}): ServerMetricSample {
  return { captured_at: capturedAt, cpu_percent: 10, mem_used_bytes: 4, mem_total_bytes: 16, ...over };
}

describe('windowBounds', () => {
  it('anchors the current window to now: to=now, from=now-60min', () => {
    expect(windowBounds(NOW, 60, 0)).toEqual({ from: NOW - HOUR, to: NOW });
  });

  it('shifts both bounds by one window per step back', () => {
    expect(windowBounds(NOW, 60, 1)).toEqual({ from: NOW - 2 * HOUR, to: NOW - HOUR });
  });

  it('two steps back keep the span contiguous', () => {
    expect(windowBounds(NOW, 60, 2)).toEqual({ from: NOW - 3 * HOUR, to: NOW - 2 * HOUR });
  });

  it('uses the 15-minute span', () => {
    expect(windowBounds(NOW, 15, 0)).toEqual({ from: NOW - 15 * 60_000, to: NOW });
    expect(windowBounds(NOW, 15, 2)).toEqual({ from: NOW - 45 * 60_000, to: NOW - 30 * 60_000 });
  });

  it('accepts an ISO string as now', () => {
    expect(windowBounds('2026-08-20T12:00:00Z', 60, 0)).toEqual({ from: NOW - HOUR, to: NOW });
  });
});

describe('canStepForward', () => {
  it('is false on the current window', () => {
    expect(canStepForward({ from: NOW - HOUR, to: NOW }, NOW)).toBe(false);
  });

  it('is false when to lags now by less than the epsilon', () => {
    expect(canStepForward({ from: NOW - HOUR, to: NOW - 500 }, NOW)).toBe(false);
  });

  it('is true on a past window', () => {
    expect(canStepForward({ from: NOW - 2 * HOUR, to: NOW - HOUR }, NOW)).toBe(true);
    expect(canStepForward({ from: NOW - HOUR, to: NOW - HOUR }, '2026-08-20T12:05:00Z')).toBe(true);
  });
});

describe('deriveLatest', () => {
  it('returns null for an empty sample list', () => {
    expect(deriveLatest([])).toBeNull();
  });

  it('maps the freshest sample (last of ASC list) to camelCase fields, keeping cpu null', () => {
    expect(
      deriveLatest([
        sample('2026-08-20T11:59:40Z', { cpu_percent: 12.5, mem_used_bytes: 8 }),
        sample('2026-08-20T11:59:50Z', { cpu_percent: null, mem_used_bytes: 10 }),
      ]),
    ).toEqual({ cpuPercent: null, memUsedBytes: 10, memTotalBytes: 16 });
  });
});

describe('memPercent', () => {
  it('computes used/total as percent', () => {
    expect(memPercent({ mem_used_bytes: 8, mem_total_bytes: 16 })).toBe(50);
    expect(memPercent({ mem_used_bytes: 1, mem_total_bytes: 4 })).toBeCloseTo(25);
  });

  it('returns null instead of dividing by a non-positive total', () => {
    expect(memPercent({ mem_used_bytes: 0, mem_total_bytes: 0 })).toBeNull();
    expect(memPercent({ mem_used_bytes: 5, mem_total_bytes: -1 })).toBeNull();
  });
});
