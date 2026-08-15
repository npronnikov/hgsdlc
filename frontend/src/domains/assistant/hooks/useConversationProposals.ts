import { useCallback, useEffect, useMemo, useState, useSyncExternalStore } from 'react';
import { useTranslation } from 'react-i18next';
import { message as antdMessage } from '@shared/index';
import { decideAssistantProposal, fetchProposals } from '../api';
import {
  getAssistantProposals,
  markAssistantProposalDecided,
  subscribeAssistantProposals,
  upsertAssistantProposal,
} from '../model';
import type { AssistantProposal } from '../model';
import { isAbort } from './assistantThreadStore';

// Chat-window side of FEAT-1: hydrates the active conversation's proposals
// (persisted PENDING ones survive reloads; live ones arrive over SSE) and
// exposes the Accept/Decline actions behind the in-thread cards.
export interface UseConversationProposals {
  /** PENDING proposals of the active conversation, oldest first. */
  pending: AssistantProposal[];
  /** Id of a proposal whose decide request is in flight (button spinner). */
  decidingId: string | null;
  decide: (id: string, action: 'accept' | 'decline') => Promise<boolean>;
}

export function useConversationProposals(conversationId: string | null): UseConversationProposals {
  const { t } = useTranslation();
  const all = useSyncExternalStore(subscribeAssistantProposals, getAssistantProposals);
  const [decidingId, setDecidingId] = useState<string | null>(null);

  // Hydrate the server-side list on thread switch; SSE covers everything after.
  useEffect(() => {
    if (!conversationId) return;
    const controller = new AbortController();
    let active = true;
    void fetchProposals(conversationId, controller.signal)
      .then((items) => {
        if (active) items.forEach(upsertAssistantProposal);
      })
      .catch((e) => {
        // Best-effort: live proposals still arrive via SSE.
        if (active && !isAbort(e)) {
          antdMessage.error(t('assistant.proposalLoadFailed'));
        }
      });
    return () => {
      active = false;
      controller.abort();
    };
  }, [conversationId, t]);

  const pending = useMemo(
    () => all.filter((p) => p.conversationId === conversationId && p.status === 'PENDING'),
    [all, conversationId],
  );

  const decide = useCallback(
    async (id: string, action: 'accept' | 'decline'): Promise<boolean> => {
      setDecidingId(id);
      try {
        const updated = await decideAssistantProposal(id, action);
        if (updated) {
          upsertAssistantProposal(updated);
        } else {
          markAssistantProposalDecided(id, action === 'accept' ? 'ACCEPTED' : 'DECLINED');
        }
        return true;
      } catch {
        antdMessage.error(t('assistant.proposalDecideFailed'));
        return false;
      } finally {
        setDecidingId(null);
      }
    },
    [t],
  );

  return { pending, decidingId, decide };
}
