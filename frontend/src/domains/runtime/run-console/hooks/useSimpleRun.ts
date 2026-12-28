import { useCallback, useEffect, useLayoutEffect, useRef, useState } from 'react';
import { useRunPolling } from '@shared/lib/useRunPolling';
import { readDiagnosis, readSnapshot, type Diagnosis, type LogSnapshot } from '../api/simpleRunApi';

type FailureDetails = Diagnosis & {
  log?: string;
  source?: string;
  pending?: boolean;
  unavailable?: boolean;
  refresh?: () => void;
};

const MAX_ATTEMPTS = 3;

function isPermanentError(status?: number) {
  return status != null && status >= 400 && status < 500 && status !== 408 && status !== 429;
}

export function useDiagnosis(id: string, failure: string, withLogs = true, onDenied?: (error: unknown) => void): FailureDetails | undefined {
  const [detail, setDetail] = useState<FailureDetails>();
  const [unavailable, setUnavailable] = useState(false);
  const attempts = useRef(0);
  const [version, setVersion] = useState(0);
  useLayoutEffect(() => { setDetail(undefined); setUnavailable(false); attempts.current = 0; }, [id, failure, version]);
  useRunPolling(async signal => {
    if (attempts.current >= MAX_ATTEMPTS) return;
    attempts.current++;
    try {
      const data = await readDiagnosis(id, signal);
      if (signal.aborted) return;
      attempts.current = MAX_ATTEMPTS;
      setDetail(data);
    } catch (error) {
      if (signal.aborted) return;
      onDenied?.(error);
      const status = (error as { status?: number } | null)?.status;
      if (isPermanentError(status)) attempts.current = MAX_ATTEMPTS;
      setUnavailable(attempts.current >= MAX_ATTEMPTS);
    }
  }, [id, failure, version], { enabled: !!failure && !detail && !unavailable, intervalMs: 3000 });

  // Both views need the action flags. Only the visible Simple view needs the log evidence.
  useEffect(() => {
    const execution = detail?.execution;
    if (detail?.event === 'external_gate_timed_out' || !withLogs || !execution || detail.log != null || (detail.code === 'NODE_VALIDATION_FAILED' && detail.message)) return;
    const controller = new AbortController();
    const { signal } = controller;
    void Promise.all(['stderr', 'stdout'].map(async source => {
      const log = await readSnapshot(id, execution, source, true, signal).catch(error => {
        if (!signal.aborted) onDenied?.(error);
        return null;
      });
      return log?.content.trim() ? { source, text: log.content.trim() } : null;
    })).then(outputs => {
      if (signal.aborted) return;
      const streams = outputs.filter(o => o !== null);
      setDetail(current => current !== detail ? current : { ...detail,
        log: streams.map(o => streams.length > 1 ? o.source + '\n' + o.text : o.text).join('\n'),
        source: streams.map(o => o.source).join(' + ') });
    });
    return () => controller.abort();
  }, [detail, id, withLogs, onDenied]);

  if (!failure) return undefined;
  return detail ?? { retryable: false, recoverable: false, pending: !unavailable,
    unavailable, refresh: () => setVersion(v => v + 1) };
}

export function useLogSnapshot(run: string, attempt: string, stream: string, expanded: boolean, visible: boolean,
  onDenied?: (error: unknown) => void) {
  const [data, setData] = useState<LogSnapshot>();
  const [error, setError] = useState<'retrying' | 'stopped' | 'denied'>();
  const failures = useRef(0);
  const last = useRef<LogSnapshot>();
  const copy = useRef<AbortController>();
  useLayoutEffect(() => {
    last.current = undefined;
    setData(undefined);
    setError(undefined);
    return () => copy.current?.abort();
  }, [run, attempt, stream, expanded]);
  const refresh = useRunPolling(async (signal, reason) => {
    if (reason !== 'poll') {
      failures.current = 0;
      setError(undefined);
    } else if (failures.current >= MAX_ATTEMPTS || last.current?.running === false) return;
    try {
      const next = await readSnapshot(run, attempt, stream, !expanded, signal, last.current, { restartExpired: true });
      if (signal.aborted) return;
      last.current = next;
      failures.current = 0;
      setData(prev => prev?.content === next.content && prev.lines === next.lines && prev.running === next.running ? prev : next);
      setError(undefined);
    } catch (err) {
      if (signal.aborted) return;
      last.current = undefined;
      setData(undefined);
      const status = (err as { status?: number } | null)?.status;
      failures.current = isPermanentError(status) ? MAX_ATTEMPTS : failures.current + 1;
      if (status === 401 || status === 403) {
        copy.current?.abort();
        setError('denied');
      } else {
        setError(failures.current >= MAX_ATTEMPTS ? 'stopped' : 'retrying');
      }
      onDenied?.(err);
    }
  }, [run, attempt, stream, expanded], {
    enabled: visible,
    intervalMs: () => 2500 * 2 ** failures.current,
    repeat: data?.running !== false && (!error || error === 'retrying'),
  });
  useLayoutEffect(() => { if (!visible) copy.current?.abort(); }, [visible]);
  const full = useCallback(async () => {
    copy.current?.abort();
    const controller = new AbortController();
    copy.current = controller;
    const result = await readSnapshot(run, attempt, stream, false, controller.signal).catch(err => {
      if (!controller.signal.aborted) onDenied?.(err);
      throw err;
    });
    if (controller.signal.aborted || !result.content) throw new Error();
    return result.content;
  }, [run, attempt, stream, onDenied]);
  return { data, error: !!error, full, refresh: visible && error === 'stopped' ? refresh : undefined };
}
