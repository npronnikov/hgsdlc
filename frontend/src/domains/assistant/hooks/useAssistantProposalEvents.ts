import { useEffect, useState } from 'react';
import { streamAssistantEvents, type AssistantSseEvent } from '@shared/index';
import { fetchAssistantCapabilities, fetchPendingProposals } from '../api';
import {
  dismissAssistantProposal,
  dispatchAssistantEvent,
  getAssistantProposals,
  upsertAssistantProposal,
} from '../model';
import { isAbort } from './assistantThreadStore';

export function useAssistantProposalCapability(): boolean {
  const [enabled, setEnabled] = useState(false);
  useEffect(() => {
    const controller = new AbortController();
    let retry: ReturnType<typeof setTimeout>;
    const load = (): void => {
      fetchAssistantCapabilities(controller.signal)
        .then(({ proposals_enabled }) => {
          if (!controller.signal.aborted) setEnabled(proposals_enabled);
        })
        .catch((error: unknown) => {
          if (controller.signal.aborted || isAbort(error) || ((error as Error)?.message ?? '').startsWith('401')) return;
          retry = setTimeout(load, RECONNECT_DELAY_MS);
        });
    };
    load();
    return () => {
      controller.abort();
      clearTimeout(retry);
    };
  }, []);
  return enabled;
}

// Server never ends the SSE stream on purpose (heartbeat keeps it alive), so a
// clean return means the socket dropped — resubscribe after a short delay.
const RECONNECT_DELAY_MS = 5000;

// Per-user SSE subscription (FEAT-1): frames are dispatched by name through the
// typed registry in model/assistantEvents (`proposal` → store cards + Flow Editor
// preview, `proposal_decided` → decision sync). Mounted once in AssistantOverlay —
// alive while logged in.
export function useAssistantProposalEvents(enabled = true): void {
  useEffect(() => {
    if (!enabled) return;
    const controller = new AbortController();
    let stopped = false;

    const handleFrame = ({ event, data }: AssistantSseEvent): void => {
      let parsed: unknown;
      try {
        parsed = JSON.parse(data);
      } catch {
        return;
      }
      dispatchAssistantEvent(event, parsed);
    };

    const run = async (): Promise<void> => {
      while (!stopped) {
        // The bus has no replay: a frame published while disconnected is gone for
        // good, so rehydrate the owner's PENDING proposals on every (re)connect
        // (F16). The list is authoritative — a local PENDING record absent from it
        // was decided elsewhere during the gap (its Accept/Decline would 409).
        const beforeFetch = new Set(getAssistantProposals().map((p) => p.id));
        fetchPendingProposals(controller.signal)
          .then((items) => {
            const live = new Set(items.map((p) => p.id));
            items.forEach(upsertAssistantProposal);
            // The beforeFetch guard keeps a frame arriving mid-flight from being
            // dismissed against a snapshot taken before its proposal existed.
            getAssistantProposals()
              .filter((p) => p.status === 'PENDING' && beforeFetch.has(p.id) && !live.has(p.id))
              .forEach((p) => dismissAssistantProposal(p.id));
          })
          .catch(() => undefined);
        try {
          await streamAssistantEvents({
            path: '/assistant/events',
            signal: controller.signal,
            onEvent: handleFrame,
          });
        } catch (e) {
          if (stopped || isAbort(e)) return;
          // 401 already fired UNAUTHORIZED_EVENT (AuthProvider redirects) — stop retrying.
          if (((e as Error)?.message ?? '').startsWith('401')) return;
        }
        if (stopped) return;
        await new Promise((resolve) => setTimeout(resolve, RECONNECT_DELAY_MS));
      }
    };
    void run();

    return () => {
      stopped = true;
      controller.abort();
    };
  }, [enabled]);
}
