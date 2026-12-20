import { useCallback, useContext, useLayoutEffect, useMemo, useRef } from 'react';
import { RunEventSessionContext } from '@shared/auth/RunEventSessionContext';
import type { RunReadSection } from './runEventFeed';
import { useRunEventFeed } from './useRunEventFeed';

export type RunSectionRefreshReason = 'initial' | 'poll' | 'event' | 'manual';

export interface RunSectionRefreshOptions {
  runId?: string | null;
  section: RunReadSection;
  /** Gate, attempt, filter or other identity of the REST resource within the Run. */
  resourceKey?: string | number | null;
  enabled?: boolean;
  repeat?: boolean;
  intervalMs: number | (() => number);
  pauseWhenHidden?: boolean;
  /** Clear authorized read state, while retaining local drafts, when authorization trust is lost. */
  onInvalidate?: () => void;
}

interface ManualRefresh {
  promise: Promise<void>;
  resolve: () => void;
}

function manualRefresh(): ManualRefresh {
  let resolve!: () => void;
  const promise = new Promise<void>((complete) => { resolve = complete; });
  return { promise, resolve };
}

/**
 * Reads a section through its existing REST endpoint. The caller must honor the signal
 * when committing data (including if the underlying API ignores cancellation).
 * A complete authoritative snapshot stops polling; an observed newer revision during a
 * request is queued until that request completes. Without a trusted snapshot we poll at
 * the caller's existing interval. A manual refresh queues a read even during an older
 * request, and its returned promise settles only after that read or cancellation.
 */
export function useRunSectionRefresh(
  fetcher: (signal: AbortSignal, reason: RunSectionRefreshReason) => Promise<void>,
  options: RunSectionRefreshOptions,
): () => Promise<void> {
  const { runId, section, resourceKey, enabled = true, repeat = true, intervalMs,
    pauseWhenHidden = true, onInvalidate } = options;
  const session = useContext(RunEventSessionContext);
  const stream = useRunEventFeed(enabled && runId ? { runIds: [runId] } : null);
  const projection = stream.ready ? stream.runs.find((run) => run.runId === runId) : undefined;
  const revision = runId && stream.sectionReadyRunIds?.includes(runId)
    ? projection?.sectionRevisions?.[section] : undefined;
  const missing = Boolean(enabled && runId && stream.ready && !projection);
  const invalidated = stream.invalidated === true;
  const eventDriven = revision != null;

  const latest = useRef({ fetcher, intervalMs, revision, repeat, onInvalidate });
  latest.current = { fetcher, intervalMs, revision, repeat, onInvalidate };

  // Scope invalidation (including a snapshot that no longer grants access) clears read
  // state once. Selection/resource changes cancel requests but need not destroy drafts.
  const trusted = useRef({ session, scopeKey: stream.scopeKey, invalidated: false, missing: false });
  useLayoutEffect(() => {
    const previous = trusted.current;
    const scopeChanged = previous.scopeKey !== stream.scopeKey;
    if (previous.session !== session || (invalidated && (!previous.invalidated || scopeChanged))
        || (missing && (!previous.missing || scopeChanged))) {
      latest.current.onInvalidate?.();
    }
    trusted.current = { session, scopeKey: stream.scopeKey, invalidated, missing };
  }, [session, stream.scopeKey, invalidated, missing]);

  const context = useMemo(() => ({ enabled, runId, section, resourceKey, session, eventDriven,
    invalidated, missing, pauseWhenHidden, scopeKey: stream.scopeKey }),
  [enabled, runId, section, resourceKey, session, eventDriven, invalidated, missing, pauseWhenHidden, stream.scopeKey]);
  const contextRef = useRef(context);
  contextRef.current = context;
  const controlRef = useRef<{ refresh: () => Promise<void>; reconcile: () => void } | null>(null);

  useLayoutEffect(() => {
    if (!context.enabled || context.missing) return;

    let controller: AbortController | null = null;
    let timer: ReturnType<typeof setTimeout> | null = null;
    let stopped = false;
    let started = false;
    let lastRevision: number | undefined;
    let failed = false;
    let pendingManual: ManualRefresh | null = null;
    let activeManual: ManualRefresh | null = null;

    const isCurrent = () => !stopped && contextRef.current === context;
    const isHidden = () => context.pauseWhenHidden && document.hidden;
    const clearTimer = () => {
      if (timer !== null) clearTimeout(timer);
      timer = null;
    };
    const delay = () => typeof latest.current.intervalMs === 'function'
      ? latest.current.intervalMs() : latest.current.intervalMs;

    const tick = async (reason: RunSectionRefreshReason) => {
      if (!isCurrent() || controller) return;
      if (reason !== 'manual' && (isHidden() || (reason === 'poll' && !latest.current.repeat))) return;
      clearTimer();
      const request = new AbortController();
      controller = request;
      started = true;
      lastRevision = latest.current.revision;
      let success = false;
      if (reason === 'manual') {
        activeManual = pendingManual;
        pendingManual = null;
      }
      try {
        await latest.current.fetcher(request.signal, reason);
        success = true;
      } catch {
        // The resource owns its error presentation.
      } finally {
        if (controller === request) {
          controller = null;
          failed = !success;
          activeManual?.resolve();
          activeManual = null;
          reconcile();
        }
      }
    };

    const schedule = (reason: RunSectionRefreshReason, wait: number) => {
      if (!isCurrent() || timer !== null || controller) return;
      timer = setTimeout(() => {
        timer = null;
        void tick(reason);
      }, wait);
    };

    function reconcile() {
      if (!isCurrent() || controller) return;
      if (pendingManual) {
        clearTimer();
        void tick('manual');
      } else if (isHidden()) {
        clearTimer();
      } else if (!started) {
        schedule('initial', 0);
      } else if (context.eventDriven) {
        if (latest.current.revision !== lastRevision) {
          clearTimer();
          schedule('event', 0);
        } else if (failed) {
          schedule('event', delay());
        }
      } else if (latest.current.repeat) {
        schedule('poll', delay());
      } else {
        clearTimer();
      }
    }

    const visibilityChanged = () => {
      if (isHidden()) {
        clearTimer();
        if (controller && !activeManual) {
          controller.abort();
          controller = null;
          started = false;
        }
      }
      reconcile();
    };

    const control = {
      refresh: () => {
        if (!isCurrent()) return Promise.resolve();
        pendingManual ??= manualRefresh();
        const promise = pendingManual.promise;
        reconcile();
        return promise;
      },
      reconcile,
    };
    controlRef.current = control;
    document.addEventListener('visibilitychange', visibilityChanged);
    reconcile();

    return () => {
      stopped = true;
      clearTimer();
      controller?.abort();
      pendingManual?.resolve();
      activeManual?.resolve();
      document.removeEventListener('visibilitychange', visibilityChanged);
      if (controlRef.current === control) controlRef.current = null;
    };
  }, [context]);

  useLayoutEffect(() => controlRef.current?.reconcile(), [revision, repeat]);
  return useCallback(() => controlRef.current?.refresh() ?? Promise.resolve(), []);
}
