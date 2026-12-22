import { useContext, useEffect, useMemo, useState } from 'react';
import { RunEventSessionContext } from '@shared/auth/RunEventSessionContext';
import { EMPTY_RUN_FEED, runEventPath, subscribeRunFeed, type RunEventFilter, type RunFeedState } from './runEventFeed';

/** The feed only becomes authoritative for a scope after a complete initial snapshot. */
export function useRunEventFeed(filter: RunEventFilter | null, paused = false): RunFeedState & { scopeKey: string | null } {
  const session = useContext(RunEventSessionContext);
  const path = filter && session ? runEventPath(filter) : null;
  const key = path && session ? JSON.stringify([session, path]) : null;
  const detail = Boolean(filter?.runIds?.length);
  const [delivery, setDelivery] = useState<{ key: string; state: RunFeedState } | null>(null);
  useEffect(() => {
    if (paused || !session || !path || !key) {
      setDelivery(null);
      return;
    }
    return subscribeRunFeed(session, path, detail, (state) => setDelivery({ key, state }));
  }, [session, path, key, detail, paused]);
  const state = delivery?.key === key ? delivery.state : EMPTY_RUN_FEED;
  return useMemo(() => ({ ...state, scopeKey: key }), [state, key]);
}
