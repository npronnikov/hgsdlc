/**
 * useNodeExecutionLog — polling-хук для накопительного лога исполнения ноды.
 * Машиная граница: NodeLogViewer (ui) вызывает только хук.
 *
 * Перенос логики polling из v1 LogViewer (NodeDetailPanel.jsx:379-430).
 */

import { useEffect, useMemo, useRef, useState } from 'react';
import { useRunPolling } from '@shared/lib/useRunPolling';
import { fetchNodeExecutionLog, type NodeExecutionLogResponse, type NodeLogSource } from '../api';

export interface UseNodeExecutionLogArgs {
  runId: string | null | undefined;
  nodeExecutionId: string | null | undefined;
  source?: NodeLogSource;
  enabled?: boolean;
  attemptStatus?: string;
  holdOnTrim?: boolean;
}

export interface UseNodeExecutionLogResult {
  content: string;
  running: boolean;
  hasStderr?: boolean;
  missing?: boolean;
  truncated?: boolean;
  paused?: boolean;
  oversizedEvent?: boolean;
  failed?: boolean;
  retry?: () => void;
}

const RETRY_DELAYS = [2000, 5000, 10000];
const IDLE_TIMEOUT_MS = 30_000;

const WINDOW_BYTES = 3 * 1024 * 1024;

interface LogBlock {
  content: string;
  from: number;
}

export function useNodeExecutionLog({
  runId,
  nodeExecutionId,
  source = 'stdout',
  enabled = true,
  attemptStatus,
  holdOnTrim = false,
}: UseNodeExecutionLogArgs): UseNodeExecutionLogResult {
  const [blocks, setBlocks] = useState<LogBlock[]>([]);
  const [hasStderr, setHasStderr] = useState<boolean>();
  const [missing, setMissing] = useState(false);
  const generation = useRef<string | null>();
  const [blocked, setBlocked] = useState(false);
  const holdRef = useRef(holdOnTrim);
  holdRef.current = holdOnTrim;
  const [running, setRunning] = useState(true);
  const [failed, setFailed] = useState(false);
  const [oversizedEvent, setOversizedEvent] = useState(false);
  const failures = useRef(0);
  const watching = useRef(false);
  const finalCheck = useRef(false);
  const offsetRef = useRef(0);
  const receivedContentRef = useRef(true);

  useEffect(() => {
    setBlocks([]);
    generation.current = undefined;
    setHasStderr(undefined);
    setMissing(false);
    setFailed(false);
    setOversizedEvent(false);
    failures.current = 0;
    watching.current = false;
    finalCheck.current = false;
    setBlocked(false);
    offsetRef.current = 0;
    receivedContentRef.current = true;
    setRunning(true);
  }, [runId, nodeExecutionId, source]);

  useEffect(() => {
    if (!holdOnTrim) setBlocked(false);
  }, [holdOnTrim]);

  // Pause/resume needs a new initial read. Terminal status updates from the
  // parent must not restart polling after the stream has already confirmed EOF.
  const waiting = attemptStatus?.toLowerCase().startsWith('waiting') ?? false;
  useRunPolling(async (signal): Promise<void> => {
    if (!runId || !nodeExecutionId || failed) {
      return;
    }
    const request = new AbortController();
    const cancel = () => request.abort();
    signal.addEventListener('abort', cancel, { once: true });
    let watchdog = setTimeout(cancel, IDLE_TIMEOUT_MS);
    // Coalesce network frames before rebuilding the bounded Monaco value. Only
    // published blocks advance the retry cursor. Cancellation drops queued text.
    let publishTimer: ReturnType<typeof setTimeout> | undefined;
    let pending: LogBlock[] = [];
    let replaceContent = false;
    let cursor = offsetRef.current;
    let fileId = generation.current;
    const publish = () => {
      clearTimeout(publishTimer);
      publishTimer = undefined;
      if (signal.aborted || (!pending.length && !replaceContent)) return;
      const batch = pending;
      const reset = replaceContent;
      const lower = cursor - WINDOW_BYTES;
      pending = [];
      replaceContent = false;
      offsetRef.current = cursor;
      generation.current = fileId;
      if (reset) setOversizedEvent(false);
      setBlocks((current) => {
        const previous = reset ? [] : current;
        return [...previous, ...batch].filter(part => part.from >= lower);
      });
    };
    try {
      const requested = offsetRef.current;
      let received = false;
      let deferred = false;
      let replaced = false;
      const append = (block: NodeExecutionLogResponse) => {
        if (signal.aborted || request.signal.aborted || deferred || replaced) return;
        clearTimeout(watchdog);
        watchdog = setTimeout(cancel, IDLE_TIMEOUT_MS);
        if (block.running) watching.current = true;
        const previous = cursor;
        const from = block.from ?? previous;
        const changed = block.fileId !== undefined && fileId !== undefined
          && block.fileId !== fileId;
        const reset = from !== previous || changed;
        if (block.offset === previous && !reset && !block.content) return;
        // Don't evict the lines being read. Resume with the last applied byte cursor.
        if (holdRef.current && previous > 0 && (reset || block.offset > WINDOW_BYTES)) {
          deferred = true;
          setBlocked(true);
          return;
        }
        if (block.fileId !== undefined) fileId = block.fileId;
        if (changed && previous > 0 && from === previous) {
          // A replacement may be as long as the old file. The response starts
          // at a cursor from its predecessor, so reopen once from the head.
          replaced = true;
          cursor = 0;
          pending = [];
          replaceContent = true;
          publish();
          return;
        }
        received ||= Boolean(block.content);
        cursor = block.offset;
        if (reset) {
          pending = [];
          replaceContent = true;
        }
        if (block.offset > from || block.content) pending.push({ from, content: block.content });
        publishTimer ??= setTimeout(publish, 32);
      };
      const read = async () => {
        const response = await fetchNodeExecutionLog(runId, nodeExecutionId, offsetRef.current, source, request.signal, append);
        append(response);
        return response;
      };
      let data = await read();
      if (replaced && !signal.aborted) {
        replaced = false;
        data = await read();
      }
      if (signal.aborted) return;
      publish();
      if (request.signal.aborted) throw new Error('Log request timed out');
      if (deferred) return;
      setHasStderr(data.hasStderr);
      setMissing(data.fileId === null);
      receivedContentRef.current = received;
      failures.current = 0;
      setFailed(false);
      if (data.oversizedEvent) setOversizedEvent(true);

      // A file opened from history needs one read. On a live transition wait
      // for a second, stable EOF in case the process output was still draining.
      const wasLive = watching.current;
      watching.current = data.running;
      finalCheck.current = !data.running && (wasLive || (finalCheck.current && data.offset !== requested));
      setRunning(data.running || data.complete === false || finalCheck.current);
    } catch (error) {
      if (signal.aborted) return;
      publish();
      const status = error && typeof error === 'object' && 'status' in error ? Number(error.status) : 0;
      // The shared HTTP client also reports a non-JSON 401 through the error prefix.
      const unauthorized = error instanceof Error && error.message.startsWith('401');
      const permanent = unauthorized || (status >= 400 && status < 500 && status !== 408 && status !== 429);
      failures.current++;
      if (permanent || failures.current > RETRY_DELAYS.length) {
        setFailed(true);
        setRunning(false);
      }
    } finally {
      clearTimeout(publishTimer);
      clearTimeout(watchdog);
      signal.removeEventListener('abort', cancel);
    }
  }, [runId, nodeExecutionId, source, waiting], {
    intervalMs: () => {
      const delay = RETRY_DELAYS[failures.current - 1];
      if (delay !== undefined) return delay;
      return finalCheck.current || receivedContentRef.current ? 2000 : 5000;
    },
    enabled: enabled && !blocked && !failed && Boolean(runId && nodeExecutionId),
    repeat: running,
  });

  const retry = () => {
    failures.current = 0;
    setFailed(false);
    setRunning(true);
  };

  const content = useMemo(() => blocks.map(block => block.content).join(''), [blocks]);
  const truncated = (blocks[0]?.from ?? 0) > 0;
  return { content, running, hasStderr, missing, truncated, paused: blocked, oversizedEvent, failed, retry };
}
