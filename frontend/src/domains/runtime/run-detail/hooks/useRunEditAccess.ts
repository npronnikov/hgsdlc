import { useLayoutEffect, useState } from 'react';
import { loadGateReview } from '@domains/runtime/gate';
import { useRunPolling } from '@shared/lib/useRunPolling';

export function useRunEditAccess(runId: string | null | undefined, gateId: string | null | undefined, active: boolean) {
  const [allowed, setAllowed] = useState(false);
  useLayoutEffect(() => setAllowed(false), [runId, gateId, active]);
  useRunPolling(async signal => {
    if (!gateId) return;
    try {
      const review = await loadGateReview(gateId, signal);
      if (!signal.aborted) setAllowed(review.run_id === runId && review.gate_id === gateId
        && review.phase === 'TAKEOVER_IN_PROGRESS' && review.permissions.can_takeover === true);
    } catch {
      if (!signal.aborted) setAllowed(false);
    }
  }, [runId, gateId], { enabled: !!runId && !!gateId && active, intervalMs: 5000 });
  return active && allowed;
}
