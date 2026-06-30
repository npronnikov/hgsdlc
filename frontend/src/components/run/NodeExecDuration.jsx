import { useEffect, useState } from 'react';
import { ACTIVE_NODE_EXEC_STATUSES, formatNodeExecutionDuration } from '../../utils/runConsoleFormat.js';

// Изолированный тикер длительности одной ноды в таймлайне. Перерисовывается раз
// в секунду только сам (а не весь RunDetailView с ReactFlow-графом и Monaco).
// Тикает только пока нода реально выполняется; завершённая показывает статичное
// значение. Тот же паттерн, что RunElapsed (NodeDetailPanel) / RunListElapsed.
export default function NodeExecDuration({ exec }) {
  const isActive = ACTIVE_NODE_EXEC_STATUSES.includes(exec?.status)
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
