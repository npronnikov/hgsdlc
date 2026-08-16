// F16 reconcile: the (re)connect rehydrate treats the owner-wide PENDING list as
// authoritative — a record decided in another tab while the socket was down must
// disappear (its Accept/Decline would 409), while a frame racing the fetch and
// locally decided records must survive.
import { describe, it, expect, vi, beforeEach } from 'vitest';
import { renderHook, waitFor } from '@testing-library/react';
import { streamAssistantEvents, type AssistantSseEvent } from '@shared/index';
import { fetchPendingProposals } from '../api';
import {
  getAssistantProposals,
  resetAssistantProposals,
  upsertAssistantProposal,
  type AssistantProposal,
} from '../model';
import { useAssistantProposalEvents } from './useAssistantProposalEvents';

vi.mock('@shared/index', async (importOriginal) => {
  const actual = await importOriginal<typeof import('@shared/index')>();
  return { ...actual, streamAssistantEvents: vi.fn() };
});

vi.mock('../api', () => ({ fetchPendingProposals: vi.fn() }));

const streamMock = vi.mocked(streamAssistantEvents);
const fetchMock = vi.mocked(fetchPendingProposals);

let onEvent: ((event: AssistantSseEvent) => void) | undefined;

let seq = 0;

function proposal(id: string, status: AssistantProposal['status'] = 'PENDING'): AssistantProposal {
  seq += 1;
  return {
    id,
    conversationId: 'conv-1',
    type: 'flow_edit',
    title: `Edit ${id}`,
    description: null,
    payload: { flowId: 'flow-a', yaml: `yaml-${id}` },
    status,
    createdAt: `2026-01-01T00:00:${String(seq).padStart(2, '0')}Z`,
  };
}

beforeEach(() => {
  resetAssistantProposals();
  onEvent = undefined;
  // Never-resolving stream: the loop stays in its first iteration (no reconnect timer).
  streamMock.mockImplementation(({ onEvent: cb }) => {
    onEvent = cb;
    return new Promise<void>(() => undefined);
  });
});

describe('useAssistantProposalEvents (rehydrate reconcile)', () => {
  it('drops a local PENDING record the pending list no longer returns, keeps decided ones', async () => {
    upsertAssistantProposal(proposal('p-stale'));
    upsertAssistantProposal(proposal('p-done', 'DECLINED'));
    fetchMock.mockResolvedValue([proposal('p-live')]);

    renderHook(() => useAssistantProposalEvents());

    await waitFor(() => {
      const ids = getAssistantProposals().map((p) => p.id);
      expect(ids).toContain('p-live');
      expect(ids).not.toContain('p-stale');
    });
    expect(getAssistantProposals().map((p) => p.id)).toContain('p-done');
  });

  it('keeps a proposal frame arriving while the rehydrate fetch is in flight', async () => {
    let resolveFetch!: (items: AssistantProposal[]) => void;
    fetchMock.mockImplementation(
      () => new Promise((resolve) => {
        resolveFetch = resolve;
      }),
    );

    renderHook(() => useAssistantProposalEvents());
    await waitFor(() => expect(onEvent).toBeDefined());
    onEvent!({
      event: 'proposal',
      data: JSON.stringify({
        id: 'p-fresh',
        conversation_id: 'conv-1',
        type: 'flow_edit',
        title: 'Fresh edit',
        status: 'PENDING',
        payload: { flowId: 'flow-a', yaml: 'yaml-fresh' },
      }),
    });
    resolveFetch([]);

    await waitFor(() => {
      const fresh = getAssistantProposals().find((p) => p.id === 'p-fresh');
      expect(fresh?.status).toBe('PENDING');
    });
  });
});
