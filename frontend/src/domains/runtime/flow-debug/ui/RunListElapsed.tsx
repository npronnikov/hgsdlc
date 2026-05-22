/**
 * RunListElapsed — порт одноимённой функции из FlowDebugger.jsx .
 *
 * Изолированный 1s ticker для одной строки run-list'а. Держит per-second ре-рендер
 * в крошечном label вместо ре-рендера всего FlowDebugger (который тянет LiveGraph/
 * ReactFlow и Monaco-тяжёлую info-панель).
 *
 * Контракт 1:1 с v1.
 */

import { useEffect, useState } from 'react';
import { useTranslation } from 'react-i18next';

import { timeAgo, timeElapsed } from '../lib/flowDebuggerFormat';

interface RunListElapsedProps {
  createdAt?: string;
  active?: boolean;
}

export function RunListElapsed({ createdAt, active }: RunListElapsedProps): JSX.Element {
  const { t } = useTranslation();
  const [now, setNow] = useState(() => Date.now());
  useEffect(() => {
    if (!active) {
      return undefined;
    }
    const id = setInterval(() => setNow(Date.now()), 1000);
    return () => clearInterval(id);
  }, [active]);
  return <>{active ? t('flowDebug.runListRunning', { elapsed: timeElapsed(createdAt, now) }) : timeAgo(createdAt, t)}</>;
}
