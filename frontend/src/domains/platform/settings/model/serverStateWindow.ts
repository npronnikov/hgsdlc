// Чистая оконная математика графика «Состояние сервера» (без React/api).
import type { ServerMetricSample } from './types';

export type ServerStateWindowMinutes = 60 | 15;

export interface ServerStateWindowBounds {
  from: number;
  to: number;
}

const MIN = 60_000;

/** Текущее окно (stepsBack=0) анкерится к now: to=now, from=now-окно; шаг назад сдвигает обе границы на окно. */
export function windowBounds(
  now: number | string,
  windowMinutes: ServerStateWindowMinutes,
  stepsBack: number,
): ServerStateWindowBounds {
  const nowMs = typeof now === 'string' ? Date.parse(now) : now;
  const span = windowMinutes * MIN;
  const to = nowMs - stepsBack * span;
  return { from: to - span, to };
}

const STEP_FORWARD_EPSILON_MS = 1_000;

/** Шаг «вперёд» разрешён, только если окно отстаёт от now больше чем на epsilon — дальше настоящего не идём. */
export function canStepForward(bounds: ServerStateWindowBounds, now: number | string): boolean {
  const nowMs = typeof now === 'string' ? Date.parse(now) : now;
  return bounds.to < nowMs - STEP_FORWARD_EPSILON_MS;
}

export interface LatestServerState {
  cpuPercent: number | null;
  memUsedBytes: number;
  memTotalBytes: number;
}

/** Последний (самый свежий) сэмпл из ASC-по-captured_at выборки → camelCase-поля бейджей. */
export function deriveLatest(samples: ServerMetricSample[]): LatestServerState | null {
  const last = samples[samples.length - 1];
  if (!last) return null;
  return {
    cpuPercent: last.cpu_percent,
    memUsedBytes: last.mem_used_bytes,
    memTotalBytes: last.mem_total_bytes,
  };
}

/** RAM % = used/total*100; null при total<=0 (нет деления на ноль). */
export function memPercent(sample: Pick<ServerMetricSample, 'mem_used_bytes' | 'mem_total_bytes'>): number | null {
  if (sample.mem_total_bytes <= 0) return null;
  return (sample.mem_used_bytes / sample.mem_total_bytes) * 100;
}
