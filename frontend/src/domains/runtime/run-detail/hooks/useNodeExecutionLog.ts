/**
 * useNodeExecutionLog — polling-хук для накопительного лога исполнения ноды.
 * Машиная граница: NodeLogViewer (ui) вызывает только хук.
 *
 * Перенос логики polling из v1 LogViewer (NodeDetailPanel.jsx:379-430).
 */

import { useEffect, useRef, useState } from 'react';
import { useRunPolling } from '@shared/lib/useRunPolling';
import { fetchNodeExecutionLog, type NodeLogSource } from '../api';

export interface UseNodeExecutionLogArgs {
  runId: string | null | undefined;
  nodeExecutionId: string | null | undefined;
  source?: NodeLogSource;
  enabled?: boolean;
}

export interface UseNodeExecutionLogResult {
  content: string;
  running: boolean;
}

export function useNodeExecutionLog({
  runId,
  nodeExecutionId,
  source = 'stdout',
  enabled = true,
}: UseNodeExecutionLogArgs): UseNodeExecutionLogResult {
  const [content, setContent] = useState('');
  const [running, setRunning] = useState(true);
  const offsetRef = useRef(0);
  const receivedContentRef = useRef(true);

  useEffect(() => {
    setContent('');
    offsetRef.current = 0;
    receivedContentRef.current = true;
    setRunning(true);
  }, [runId, nodeExecutionId, source]);

  useRunPolling(async (signal): Promise<void> => {
    if (!runId || !nodeExecutionId) {
      return;
    }
    try {
      const data = await fetchNodeExecutionLog(runId, nodeExecutionId, offsetRef.current, source, signal);
      if (signal.aborted) return;
      receivedContentRef.current = Boolean(data.content);
      if (data.content) {
        setContent((prev) => prev + data.content);
      }
      offsetRef.current = data.offset;
      setRunning(data.running);
    } catch {
      if (!signal.aborted) setRunning(false);
    }
  }, [runId, nodeExecutionId, source], {
    intervalMs: () => receivedContentRef.current ? 2000 : 5000,
    enabled: enabled && Boolean(runId && nodeExecutionId),
    repeat: running,
  });

  return { content, running };
}
