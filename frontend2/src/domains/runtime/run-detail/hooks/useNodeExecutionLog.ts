/**
 * useNodeExecutionLog — polling-хук для накопительного лога исполнения ноды.
 * Машиная граница: NodeLogViewer (ui) вызывает только хук.
 *
 * Перенос логики polling из v1 LogViewer (NodeDetailPanel.jsx:379-430).
 */

import { useCallback, useEffect, useRef, useState } from 'react';
import { fetchNodeExecutionLog } from '../api';

export interface UseNodeExecutionLogArgs {
  runId: string | null | undefined;
  nodeExecutionId: string | null | undefined;
}

export interface UseNodeExecutionLogResult {
  content: string;
  running: boolean;
}

export function useNodeExecutionLog({
  runId,
  nodeExecutionId,
}: UseNodeExecutionLogArgs): UseNodeExecutionLogResult {
  const [content, setContent] = useState('');
  const [running, setRunning] = useState(true);
  const timerRef = useRef<ReturnType<typeof setTimeout> | null>(null);
  const offsetRef = useRef(0);

  const poll = useCallback(async (): Promise<void> => {
    if (!runId || !nodeExecutionId) {
      return;
    }
    try {
      const data = await fetchNodeExecutionLog(runId, nodeExecutionId, offsetRef.current);
      if (data.content) {
        setContent((prev) => prev + data.content);
      }
      offsetRef.current = data.offset;
      setRunning(data.running);
      if (data.running) {
        timerRef.current = setTimeout(poll, 2000);
      }
    } catch {
      setRunning(false);
    }
  }, [runId, nodeExecutionId]);

  useEffect(() => {
    setContent('');
    offsetRef.current = 0;
    setRunning(true);
    if (timerRef.current) {
      clearTimeout(timerRef.current);
    }
    poll();
    return () => {
      if (timerRef.current) {
        clearTimeout(timerRef.current);
      }
    };
  }, [nodeExecutionId, poll]);

  return { content, running };
}
