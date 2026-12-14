import { useEffect, useState } from 'react';
import { streamAssistantEvents, type AssistantSseEvent } from '@shared/index';
import { fetchAssistantCapabilities, fetchPendingProposals, fetchProposals } from '../api';
import {
  dispatchAssistantEvent,
  getAssistantProposals,
  markAssistantProposalDecided,
  upsertAssistantProposal,
} from '../model';
import type { AssistantProposal } from '../model';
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

/**
 * A PENDING proposal missing from the list was decided elsewhere — e.g. in another
 * tab while this one was hidden. The decision frame itself is gone, so the final
 * status is looked up and applied as if the frame had arrived: the Flow Editor
 * reverts a declined preview only on that frame, and dropping the record instead
 * would leave the declined edit in the editor.
 */
async function applyDecisionsMadeElsewhere(gone: AssistantProposal[], signal: AbortSignal): Promise<void> {
  const byConversation = new Map<string, AssistantProposal[]>();
  for (const proposal of gone) {
    byConversation.set(proposal.conversationId, [...(byConversation.get(proposal.conversationId) ?? []), proposal]);
  }
  for (const [conversationId, proposals] of byConversation) {
    // A failed lookup leaves the records as they are; the next (re)connect tries again.
    const history = await fetchProposals(conversationId, signal).catch(() => null);
    if (history === null) continue;
    const statusOf = new Map(history.map((p) => [p.id, p.status]));
    for (const proposal of proposals) {
      // Not listed even with its conversation (conversation deleted): it can no longer be accepted.
      markAssistantProposalDecided(proposal.id, statusOf.get(proposal.id) ?? 'DECLINED');
    }
  }
}

// Per-user SSE subscription (FEAT-1): frames are dispatched by name through the
// typed registry in model/assistantEvents (`proposal` → store cards + Flow Editor
// preview, `proposal_decided` → decision sync). Mounted once in AssistantOverlay —
// alive while logged in, but only while the tab is visible: a browser allows six
// HTTP/1.1 connections per host, and with one open stream per tab six tabs took
// them all. A tab that becomes visible reconnects and re-reads pending proposals.
// `enabled` is false where proposals are switched off (Worker V2 chat-only mode):
// the stream is not subscribed to at all.
export function useAssistantProposalEvents(enabled = true): void {
  useEffect(() => {
    if (!enabled) return;
    let controller: AbortController | null = null;
    let stopped = false;
    let running = false;
    // After a 401 the session is over: AuthProvider redirects, reconnecting is pointless.
    let sessionOver = false;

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
      const own = new AbortController();
      controller = own;
      running = true;
      try {
        while (!stopped && !sessionOver && !document.hidden) {
          // The bus has no replay: a frame published while disconnected is gone for
          // good, so rehydrate the owner's PENDING proposals on every (re)connect
          // (F16). The list is authoritative — a local PENDING record absent from it
          // was decided elsewhere during the gap (its Accept/Decline would 409).
          const beforeFetch = new Set(getAssistantProposals().map((p) => p.id));
          fetchPendingProposals(own.signal)
            .then(async (items): Promise<void> => {
              const live = new Set(items.map((p) => p.id));
              items.forEach(upsertAssistantProposal);
              // The beforeFetch guard keeps a frame arriving mid-flight from being
              // resolved against a snapshot taken before its proposal existed.
              const gone = getAssistantProposals()
                .filter((p) => p.status === 'PENDING' && beforeFetch.has(p.id) && !live.has(p.id));
              await applyDecisionsMadeElsewhere(gone, own.signal);
            })
            .catch(() => undefined);
          try {
            await streamAssistantEvents({
              path: '/assistant/events',
              signal: own.signal,
              onEvent: handleFrame,
            });
          } catch (e) {
            if (stopped || isAbort(e)) return;
            // 401 already fired UNAUTHORIZED_EVENT (AuthProvider redirects) — stop retrying.
            if (((e as Error)?.message ?? '').startsWith('401')) {
              sessionOver = true;
              return;
            }
          }
          if (stopped || document.hidden) return;
          await new Promise((resolve) => setTimeout(resolve, RECONNECT_DELAY_MS));
        }
      } finally {
        running = false;
        // The tab may have been hidden and shown again before the closed socket
        // let the loop out: the visibility handler saw it as still running.
        if (!sessionOver && !stopped && !document.hidden) void run();
      }
    };

    const onVisibilityChange = (): void => {
      if (document.hidden) controller?.abort();
      else if (!running && !stopped && !sessionOver) void run();
    };

    if (!document.hidden) void run();
    document.addEventListener('visibilitychange', onVisibilityChange);

    return () => {
      stopped = true;
      controller?.abort();
      document.removeEventListener('visibilitychange', onVisibilityChange);
    };
  }, [enabled]);
}
