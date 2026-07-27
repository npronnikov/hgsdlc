/**
 * RunListElapsed — порт одноимённой функции из FlowDebugger.jsx (строки 116-126 v1).
 *
 * Изолированный 1s ticker для одной строки run-list'а. Держит per-second ре-рендер
 * в крошечном label вместо ре-рендера всего FlowDebugger (который тянет LiveGraph/
 * ReactFlow и Monaco-тяжёлую info-панель).
 *
 * Контракт 1:1 с v1.
 */

import { useEffect, useState } from 'react';

interface RunListElapsedProps {
  createdAt?: string;
  active?: boolean;
}

function timeAgo(isoString?: string): string {
  if (!isoString) return '';
  const diff = Date.now() - new Date(isoString).getTime();
  const s = Math.floor(diff / 1000);
  if (s < 60) return `${s}s ago`;
  const m = Math.floor(s / 60);
  if (m < 60) return `${m}m ago`;
  const h = Math.floor(m / 60);
  return `${h}h ago`;
}

function timeElapsed(isoStart: string | undefined, nowMs: number): string {
  if (!isoStart) return '';
  const s = Math.max(0, Math.floor((nowMs - new Date(isoStart).getTime()) / 1000));
  if (s < 60) return `${s}s`;
  const m = Math.floor(s / 60);
  return `${m}m ${s % 60}s`;
}

export function RunListElapsed({ createdAt, active }: RunListElapsedProps): JSX.Element {
  const [now, setNow] = useState(() => Date.now());
  useEffect(() => {
    if (!active) {
      return undefined;
    }
    const id = setInterval(() => setNow(Date.now()), 1000);
    return () => clearInterval(id);
  }, [active]);
  return <>{active ? `running ${timeElapsed(createdAt, now)}` : timeAgo(createdAt)}</>;
}
