/**
 * NodeExecDuration — порт frontend/src/components/run/NodeExecDuration.jsx (24 строки).
 * 1:1 перенос.
 *
 * Изолированный тикер длительности одной ноды в таймлайне. Перерисовывается раз
 * в секунду только сам (а не весь RunDetailView с ReactFlow-графом и Monaco).
 * Тикает только пока нода реально выполняется; завершённая показывает статичное
 * значение.
 */

import { useEffect, useState } from 'react';
import { ACTIVE_NODE_EXEC_STATUSES } from '@shared/index';
import { formatNodeExecutionDuration } from '@domains/runtime/lib';
import type { NodeExecDurationProps } from '../model';

export function NodeExecDuration({ exec }: NodeExecDurationProps): JSX.Element {
  const isActive = (ACTIVE_NODE_EXEC_STATUSES as readonly string[]).includes(String(exec?.status ?? ''))
    && Boolean(exec?.started_at) && !exec?.finished_at;
  const [now, setNow] = useState(() => Date.now());
  useEffect(() => {
    if (!isActive) {
      return undefined;
    }
    const id = window.setInterval(() => setNow(Date.now()), 1000);
    return () => window.clearInterval(id);
  }, [isActive]);
  return (
    <span className="mono run-console-debug-exec-duration">
      {formatNodeExecutionDuration(exec, now)}
    </span>
  );
}

export default NodeExecDuration;
