import { describe, it, expect, vi, beforeEach, afterEach, type MockInstance } from 'vitest';
import { act, renderHook, waitFor } from '@testing-library/react';
import { streamAssistantEvents, unauthorizedError, type AssistantSseEvent } from '@shared/index';
import {
  fetchPendingProposals, fetchProposals, createConversation, deleteConversation, fetchAssistantChatModelCatalog,
  fetchAssistantChatModels, fetchConversationMessages, listConversations, streamAssistantMessage, askGate,
  fetchGateChat, fetchGateChatModels,
} from '../api';
import {
  getAssistantProposals, resetAssistantProposals, upsertAssistantProposal, type AssistantProposal,
  derivePageContext, setFlowDebugDraftState, setFlowDebugLiveState,
} from '../model';
import { resetChatModelsCache } from '../model/chatModelsCache';
import { useAssistantProposalEvents } from './useAssistantProposalEvents';
import { useAssistantChat } from './useAssistantChat';
import type { AssistantPage } from './useAssistantPage';

vi.mock('../api', async (importOriginal) => ({
  ...(await importOriginal<typeof import('../api')>()),
  fetchPendingProposals: vi.fn(),
  fetchProposals: vi.fn(),
  listConversations: vi.fn(),
  createConversation: vi.fn(),
  deleteConversation: vi.fn(),
  fetchConversationMessages: vi.fn(),
  fetchAssistantChatModelCatalog: vi.fn(),
  fetchAssistantChatModels: vi.fn(),
  streamAssistantMessage: vi.fn(),
  askGate: vi.fn(),
  fetchGateChat: vi.fn(),
  fetchGateChatModels: vi.fn(),
}));

// '@shared/index': реальными остаются message/TESTIDS/…, перегружается только
// SSE-стрим (useAssistantProposalEvents).
vi.mock('@shared/index', async (importOriginal) => {
  const actual = await importOriginal<typeof import('@shared/index')>();
  return { ...actual, streamAssistantEvents: vi.fn() };
});

describe('useAssistantProposalEvents.test', () => {
// F16 reconcile: the (re)connect rehydrate treats the owner-wide PENDING list as
// authoritative — a record decided in another tab while the socket was down must
// disappear (its Accept/Decline would 409), while a frame racing the fetch and
// locally decided records must survive.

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
  beforeEach(() => {
    fetchMock.mockReset();
    vi.mocked(fetchProposals).mockReset();
  });

  it('keeps proposals disconnected in chat-only mode', () => {
    streamMock.mockClear();

    renderHook(() => useAssistantProposalEvents(false));

    expect(streamMock).not.toHaveBeenCalled();
    expect(fetchMock).not.toHaveBeenCalled();
  });

  // A proposal missing from the PENDING list was decided elsewhere — typically in
  // another tab while this one was hidden and held no stream. Its decision frame is
  // gone, so the final status is looked up: the Flow Editor reverts a declined
  // preview only on that status, dropping the record would leave the edit applied.
  it('applies the decision made elsewhere instead of dropping the record', async () => {
    const stale = proposal('p-stale');
    upsertAssistantProposal(stale);
    upsertAssistantProposal(proposal('p-done', 'DECLINED'));
    fetchMock.mockResolvedValue([proposal('p-live')]);
    vi.mocked(fetchProposals).mockResolvedValue([{ ...stale, status: 'DECLINED' }]);

    renderHook(() => useAssistantProposalEvents());

    await waitFor(() => {
      const byId = Object.fromEntries(getAssistantProposals().map((p) => [p.id, p.status]));
      expect(byId).toEqual({ 'p-stale': 'DECLINED', 'p-done': 'DECLINED', 'p-live': 'PENDING' });
    });
  });

  it('treats a proposal whose conversation is gone as declined', async () => {
    upsertAssistantProposal(proposal('p-orphan'));
    fetchMock.mockResolvedValue([]);
    vi.mocked(fetchProposals).mockResolvedValue([]);

    renderHook(() => useAssistantProposalEvents());

    await waitFor(() => expect(getAssistantProposals().find((p) => p.id === 'p-orphan')?.status).toBe('DECLINED'));
  });

  it('looks the status up once per conversation', async () => {
    upsertAssistantProposal(proposal('p-1'));
    upsertAssistantProposal(proposal('p-2'));
    fetchMock.mockResolvedValue([]);
    vi.mocked(fetchProposals).mockResolvedValue([
      { ...proposal('p-1'), status: 'ACCEPTED' },
      { ...proposal('p-2'), status: 'DECLINED' },
    ]);

    renderHook(() => useAssistantProposalEvents());

    await waitFor(() => {
      const byId = Object.fromEntries(getAssistantProposals().map((p) => [p.id, p.status]));
      expect(byId).toEqual({ 'p-1': 'ACCEPTED', 'p-2': 'DECLINED' });
    });
    expect(fetchProposals).toHaveBeenCalledTimes(1);
  });

  it('leaves the record pending while its status cannot be looked up', async () => {
    upsertAssistantProposal(proposal('p-unreachable'));
    fetchMock.mockResolvedValue([]);
    vi.mocked(fetchProposals).mockRejectedValue(new Error('network'));

    renderHook(() => useAssistantProposalEvents());

    await waitFor(() => expect(fetchProposals).toHaveBeenCalledTimes(1));
    expect(getAssistantProposals().find((p) => p.id === 'p-unreachable')?.status).toBe('PENDING');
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
// A browser allows six HTTP/1.1 connections per host, and the stream never ends on
// its own: a hidden tab must not hold one. The mock stream closes on abort like the
// real transport does.
describe('useAssistantProposalEvents (visible tab only)', () => {
  let hidden = false;
  let visibility: MockInstance<() => boolean>;
  const mounted: Array<() => void> = [];

  beforeEach(() => {
    hidden = false;
    streamMock.mockClear();
    fetchMock.mockClear();
    visibility = vi.spyOn(document, 'hidden', 'get').mockImplementation(() => hidden);
    streamMock.mockImplementation(({ signal }) => new Promise<void>((_resolve, reject) => {
      signal.addEventListener('abort', () => reject(new DOMException('Aborted', 'AbortError')));
    }));
  });

  afterEach(() => {
    mounted.splice(0).forEach((unmount) => unmount());
    visibility.mockRestore();
  });

  const mount = (): void => {
    mounted.push(renderHook(() => useAssistantProposalEvents()).unmount);
  };

  const setVisibility = (value: boolean): void => {
    act(() => {
      hidden = value;
      document.dispatchEvent(new Event('visibilitychange'));
    });
  };

  it('does not open the stream while the tab is hidden', async () => {
    hidden = true;

    mount();
    await act(() => Promise.resolve());

    expect(streamMock).not.toHaveBeenCalled();
    setVisibility(false);
    await waitFor(() => expect(streamMock).toHaveBeenCalledTimes(1));
  });

  it('closes the stream when the tab is hidden and reconnects with a fresh signal', async () => {
    mount();
    await waitFor(() => expect(streamMock).toHaveBeenCalledTimes(1));
    const first = streamMock.mock.calls[0]?.[0].signal;

    setVisibility(true);

    await waitFor(() => expect(first?.aborted).toBe(true));
    expect(streamMock).toHaveBeenCalledTimes(1);

    setVisibility(false);

    await waitFor(() => expect(streamMock).toHaveBeenCalledTimes(2));
    const second = streamMock.mock.calls[1]?.[0].signal;
    expect(second?.aborted).toBe(false);
    expect(second).not.toBe(first);
    // the pending list is authoritative: it is re-read on every (re)connect
    expect(fetchMock).toHaveBeenCalledTimes(2);
  });

  it('reconnects when the tab is shown again before the closed socket lets the loop out', async () => {
    let closeSocket!: (error: unknown) => void;
    streamMock.mockImplementation(() => new Promise<void>((_resolve, reject) => {
      closeSocket = reject;
    }));
    mount();
    await waitFor(() => expect(streamMock).toHaveBeenCalledTimes(1));

    setVisibility(true);
    setVisibility(false);
    expect(streamMock).toHaveBeenCalledTimes(1);

    await act(() => closeSocket(new DOMException('Aborted', 'AbortError')));
    await waitFor(() => expect(streamMock).toHaveBeenCalledTimes(2));
  });

  it('does not come back after a 401 when the tab is toggled', async () => {
    streamMock.mockRejectedValue(unauthorizedError('Unauthorized'));
    mount();
    await waitFor(() => expect(streamMock).toHaveBeenCalledTimes(1));

    setVisibility(true);
    setVisibility(false);
    await act(() => Promise.resolve());

    expect(streamMock).toHaveBeenCalledTimes(1);
  });
});
});

describe('personal page chat', () => {
  const page: AssistantPage = {
    key: 'run:A', owner: 'alice', gateId: null, title: 'Run A', onConversation: vi.fn(),
    context: derivePageContext('/flow-debug', '?runId=A&flowId=flow'),
  };
  const existing = {
    id: 'c', title: 'existing', kind: 'ASSISTANT' as const, context_key: page.key, created_at: '', updated_at: '',
  };
  const open = async (target: AssistantPage = page) => {
    const view = renderHook(({ visible }) => useAssistantChat(target, visible), { initialProps: { visible: true } });
    await waitFor(() => expect(view.result.current.ready).toBe(true));
    return view;
  };
  beforeEach(() => {
    vi.resetAllMocks();
    sessionStorage.clear();
    resetChatModelsCache();
    vi.mocked(listConversations).mockResolvedValue({ items: [existing], nextCursor: null });
    vi.mocked(createConversation).mockResolvedValue(existing);
    vi.mocked(fetchConversationMessages).mockResolvedValue({
      items: [{ id: 'm', role: 'user', text: 'past' }], nextCursor: 'before',
    });
    vi.mocked(fetchAssistantChatModelCatalog).mockResolvedValue({
      current_model_id: 'default', available_models: [{ model_id: 'default' }],
    });
    vi.mocked(fetchAssistantChatModels).mockResolvedValue({ current_model_id: 'active' });
    vi.mocked(fetchGateChatModels).mockResolvedValue({ current_model_id: 'gate-model' });
    vi.mocked(fetchGateChat).mockResolvedValue({ id: 'gate-chat', readOnly: false, messages: [], nextCursor: null });
    vi.mocked(streamAssistantMessage).mockImplementation(async (_id, _ctx, _signal, emit) => {
      emit({ type: 'message', text: 'reply' });
      emit({ type: 'done' });
      return true;
    });
  });
  afterEach(() => {
    setFlowDebugDraftState(null);
    setFlowDebugLiveState(null);
  });

  it('creates only once at first send, keeps the pending model and adopts the agent model after completion', async () => {
    vi.mocked(listConversations).mockResolvedValue({ items: [], nextCursor: null });
    const { result } = await open();
    expect(listConversations).toHaveBeenCalledWith({ contextKey: 'run:A', signal: expect.any(AbortSignal) });
    expect(createConversation).not.toHaveBeenCalled();
    expect(result.current.model).toBe('default');
    act(() => result.current.setModel('chosen'));
    await act(async () => { await Promise.all([result.current.send('hello'), result.current.send('duplicate')]); });
    expect(createConversation).toHaveBeenCalledTimes(1);
    expect(createConversation).toHaveBeenCalledWith('run:A', expect.any(AbortSignal));
    expect(streamAssistantMessage).toHaveBeenCalledTimes(1);
    expect(vi.mocked(streamAssistantMessage).mock.calls[0]![1].model).toBe('chosen');
    expect(result.current.messages.map(row => row.text)).toEqual(['hello', 'reply']);
    expect(result.current.model).toBe('active');
  });

  it('takes the current debug selection and complete live YAML with each long Unicode message', async () => {
    const { result } = await open();
    const text = 'проверка '.repeat(9000);
    for (const id of ['first', 'second', 'first']) {
      setFlowDebugLiveState({ flowId: 'flow', flowCanonicalName: 'flow@1', runId: 'A', selectedNodeId: id,
        selectedNodeExecutionId: 'e', draftDirty: true, tab: 'edit' });
      setFlowDebugDraftState({ canonicalName: 'flow@1', yaml: text + id });
      await act(async () => { await result.current.send(text); });
      const sent = vi.mocked(streamAssistantMessage).mock.calls.at(-1)![1];
      expect(sent.message).toBe(text);
      expect(sent.changes[0]).toMatchObject({ currentYaml: text + id, selectedNodeId: id });
      expect(JSON.stringify(sent)).not.toContain('past');
    }
  });

  it('keeps the cursor during a turn, requests one page at a time and prepends without duplicates', async () => {
    const { result } = await open();
    await act(async () => { await result.current.send('question'); });
    vi.mocked(fetchConversationMessages).mockResolvedValueOnce({ items: [
      { id: 'old', role: 'user', text: 'earlier' }, { id: 'm', role: 'user', text: 'past' },
    ], nextCursor: null });
    await act(async () => { await Promise.all([result.current.loadMore(), result.current.loadMore()]); });
    expect(fetchConversationMessages).toHaveBeenCalledTimes(2);
    expect(fetchConversationMessages).toHaveBeenLastCalledWith('c', expect.objectContaining({ cursor: 'before', limit: 20 }));
    expect(result.current.messages.map(row => row.text)).toEqual(['earlier', 'past', 'question', 'reply']);
    expect(result.current.nextCursor).toBeNull();
  });

  it('keeps the exact draft when lazy creation fails', async () => {
    vi.mocked(listConversations).mockResolvedValue({ items: [], nextCursor: null });
    vi.mocked(createConversation).mockRejectedValue(new Error('unavailable'));
    const { result } = await open();
    await act(async () => { await result.current.send('  hello  '); });
    expect(result.current.error).toContain('unavailable');
    expect(result.current.draft).toBe('  hello  ');
    expect(streamAssistantMessage).not.toHaveBeenCalled();
  });

  it('discards a late lazy creation after navigation', async () => {
    let finish!: (row: typeof existing) => void;
    vi.mocked(listConversations).mockResolvedValue({ items: [], nextCursor: null });
    vi.mocked(createConversation).mockImplementation(() => new Promise(resolve => { finish = resolve; }));
    const { result, unmount } = await open();
    let pending!: Promise<void>;
    act(() => { pending = result.current.send('first'); });
    unmount();
    finish(existing);
    await pending;
    expect(streamAssistantMessage).not.toHaveBeenCalled();
  });

  it('stops immediately, reloads the committed history and ignores late chunks', async () => {
    let late!: () => void;
    vi.mocked(streamAssistantMessage).mockImplementationOnce(async (_id, _context, signal, emit) => {
      emit({ type: 'message', text: 'partial' });
      return new Promise(resolve => {
        late = () => {
          expect(signal.aborted).toBe(true);
          emit({ type: 'message', text: 'late' });
          resolve(true);
        };
      });
    });
    const { result } = await open();
    let pending!: Promise<void>;
    act(() => { pending = result.current.send('question'); });
    expect(result.current.isTyping).toBe(true);
    act(() => result.current.stop());
    await waitFor(() => expect(result.current.ready).toBe(true));
    expect(result.current.isTyping).toBe(false);
    await act(async () => { late(); await pending; });
    expect(result.current.messages.map(row => row.text)).toEqual(['past']);
  });

  it.each(['ACP_ASSISTANT_SESSION_UNAVAILABLE', 'ACP_ASSISTANT_CHECKPOINT_FAILED', 'network'])(
    'restores text and model without replaying on %s', async code => {
      vi.mocked(streamAssistantMessage).mockImplementationOnce(async (_id, _context, _signal, emit) => {
        if (code === 'network') return false;
        emit({ type: 'error', code });
        return true;
      });
      const { result } = await open();
      act(() => result.current.setModel('chosen'));
      await act(async () => { await result.current.send('  keep me\n'); });
      expect(result.current.error).toBeTruthy();
      expect(result.current.draft).toBe('  keep me\n');
      expect(result.current.messages.map(row => row.text)).toEqual(['past']);
      expect(result.current.model).toBe('chosen');
      expect(streamAssistantMessage).toHaveBeenCalledTimes(1);
    },
  );

  it('rechecks access before reopening, and hides stored messages and drafts if permissions changed', async () => {
    const { result, rerender } = await open();
    act(() => result.current.setDraft('private'));
    rerender({ visible: false });
    vi.mocked(listConversations).mockRejectedValueOnce(Object.assign(new Error('no'), { status: 403 }));
    rerender({ visible: true });
    expect(result.current.ready).toBe(false);
    await waitFor(() => expect(result.current.error).toBeTruthy());
    expect(result.current.ready).toBe(false);
    expect(result.current.messages).toEqual([]);
  });

  it('rejects stale reset, keeps the model and forgets the draft on matching reset', async () => {
    const { result } = await open();
    act(() => {
      result.current.setDraft('discard');
      result.current.setModel('selected');
    });
    await act(async () => { await result.current.clear('other'); });
    expect(deleteConversation).not.toHaveBeenCalled();
    vi.mocked(listConversations).mockResolvedValue({ items: [{ ...existing, id: 'replacement' }], nextCursor: null });
    vi.mocked(fetchConversationMessages).mockResolvedValue({ items: [], nextCursor: null });
    await act(async () => { await result.current.clear('c'); });
    expect(deleteConversation).toHaveBeenCalledWith('c', null, expect.any(AbortSignal));
    expect(result.current.id).toBe('replacement');
    expect(result.current.draft).toBe('');
    expect(result.current.messages).toHaveLength(0);
    expect(result.current.model).toBe('selected');
  });

  it('passes only the personal chat ID, question, model and selected diff to Gate', async () => {
    const { result } = await open({ ...page, gateId: 'g', key: 'gate:g' });
    vi.mocked(askGate).mockResolvedValue('answer');
    act(() => result.current.setSelectedDiff('+file'));
    await act(async () => { await result.current.send('question'); });
    expect(listConversations).not.toHaveBeenCalled();
    expect(askGate).toHaveBeenCalledWith('g', {
      question: 'question', model: 'gate-model', conversation_id: 'gate-chat', selected_diff: '+file',
    }, expect.any(AbortSignal));
    expect(result.current.messages.map(row => row.text)).toEqual(['question', 'answer']);
    expect(result.current.selectedDiff).toBe('');
  });

  it('prevents sending, clearing and model discovery in a closed Gate', async () => {
    vi.mocked(fetchGateChat).mockResolvedValue({ id: 'c', messages: [], nextCursor: null, readOnly: true });
    const { result } = await open({ ...page, gateId: 'g', key: 'gate:g' });
    await act(async () => { await result.current.send('question'); await result.current.clear('c'); });
    expect(askGate).not.toHaveBeenCalled();
    expect(deleteConversation).not.toHaveBeenCalled();
    expect(fetchGateChatModels).not.toHaveBeenCalled();
  });

  it('resolves a failed first Gate turn without replaying or discarding the question or its diff', async () => {
    vi.mocked(fetchGateChat).mockResolvedValueOnce({ id: null, messages: [], nextCursor: null, readOnly: false });
    vi.mocked(askGate).mockRejectedValue(Object.assign(new Error('uncertain'), { code: 'ACP_ASSISTANT_CHECKPOINT_FAILED' }));
    const { result } = await open({ ...page, gateId: 'g', key: 'gate:g' });
    act(() => result.current.setSelectedDiff('+file'));
    await act(async () => { await result.current.send('question'); });
    expect(result.current.id).toBe('gate-chat');
    expect(result.current.error).toBeTruthy();
    expect(result.current.draft).toBe('question');
    expect(result.current.selectedDiff).toBe('+file');
    expect(askGate).toHaveBeenCalledTimes(1);
  });
});
