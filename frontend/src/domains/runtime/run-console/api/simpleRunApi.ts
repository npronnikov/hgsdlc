import { apiRequest } from '@shared/api/request';

export interface LogSnapshot { next?: number; resume?: number; unstable?: number; content: string; lines: number; offset: number; running: boolean }
export interface Diagnosis {
  execution?: string;
  code?: string;
  message?: string;
  event?: string;
  evidence?: string;
  retryable: boolean;
  recoverable: boolean;
  republishable?: boolean;
}

export async function readSnapshot(run: string, attempt: string, stream: string, tail: boolean, signal: AbortSignal,
  previous?: LogSnapshot, { restartExpired = false } = {}): Promise<LogSnapshot> {
  const base = `/runs/${run}/nodes/${attempt}/log-snapshot?source=${stream}&tail=${tail}`;
  let cursor = tail ? undefined : previous?.resume;
  const seen = new Set<number>();
  const parts: string[] = [];
  if (cursor && previous) parts.push(previous.content.slice(0, previous.content.length - (previous.unstable ?? 0)));
  let end: number | undefined;
  for (;;) {
    signal.throwIfAborted();
    if (cursor != null) {
      if (!Number.isSafeInteger(cursor) || cursor <= 0 || seen.has(cursor)) throw new Error('Invalid log cursor');
      seen.add(cursor);
    }
    let page: LogSnapshot;
    try {
      page = await apiRequest<LogSnapshot>(base + (cursor ? `&cursor=${cursor}` : ''), { signal });
    } catch (error) {
      signal.throwIfAborted();
      // Only a live view may discard the entire expired snapshot and start over once.
      if (restartExpired && cursor != null && (error as { status?: number } | null)?.status === 409) {
        return readSnapshot(run, attempt, stream, tail, signal);
      }
      throw error;
    }
    signal.throwIfAborted();
    if (typeof page?.content !== 'string' || !Number.isSafeInteger(page.offset) || page.offset < 0
      || !Number.isSafeInteger(page.unstable ?? 0) || (page.unstable ?? 0) < 0
      || (!page.content && page.next != null)) throw new Error('Invalid log page');
    if (end !== undefined && end !== page.offset) throw new Error('Log snapshot changed');
    end = page.offset;
    parts.push(page.content);
    if (page.next == null) {
      const content = parts.join('');
      if ((page.unstable ?? 0) > content.length) throw new Error('Incomplete log snapshot');
      return { ...page, content };
    }
    cursor = page.next;
  }
}

export function readDiagnosis(run: string, signal: AbortSignal) {
  return apiRequest<Diagnosis>(`/runs/${run}/diagnosis`, { signal });
}
