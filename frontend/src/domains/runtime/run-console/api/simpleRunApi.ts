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
  previous?: LogSnapshot): Promise<LogSnapshot> {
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
    const page = await apiRequest<LogSnapshot>(base + (cursor ? `&cursor=${cursor}` : ''), { signal });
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
