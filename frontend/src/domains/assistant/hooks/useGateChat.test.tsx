import { act, render } from '@testing-library/react';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { useCallback, useRef, useState, type MutableRefObject } from 'react';
import type { ChatModelsResponse } from '@domains/runtime/gate';
import type { ChatMessage } from '../model';
import type { AssistantMode } from './useAssistantMode';

vi.mock('../api', async (importOriginal) => ({
  ...(await importOriginal<typeof import('../api')>()),
  askGate: vi.fn(),
  fetchGateChat: vi.fn(),
  fetchGateChatModels: vi.fn(),
}));

import { askGate, fetchGateChat, fetchGateChatModels } from '../api';
import { subscribeGateAskSettled, useGateChat } from './useGateChat';
import type { UseGateChat } from './useGateChat';

interface Props {
  mode: AssistantMode;
  gateId: string | null;
}

interface Captured {
  hook: UseGateChat;
  abortRef: MutableRefObject<AbortController | null>;
}

// Прокидывает пропсы в хук и позволяет менять их поверх рендера.
function renderGateChat(initial: Props): { current: Props; out: Captured; rerender: () => void } {
  const current: Props = { ...initial };
  const out = {} as Captured;
  function Harness(props: Props): null {
    Object.assign(current, props);
    const [, setMessages] = useState<ChatMessage[]>([]);
    const [, setIsTypingState] = useState(false);
    const [, setErrorState] = useState<string | null>(null);
    const threadsRef = useRef<Map<string, ChatMessage[]>>(new Map());
    const abortRef = useRef<AbortController | null>(null);
    const activeThreadKeyRef = useRef<string>('');
    const setIsTyping = useCallback((v: boolean) => setIsTypingState(v), []);
    const setError = useCallback((e: string | null) => setErrorState(e), []);
    const hook = useGateChat({
      mode: props.mode,
      gateId: props.gateId,
      runId: 'r-1',
      resolving: false,
      isTyping: false,
      threadsRef,
      abortRef,
      activeThreadKeyRef,
      setMessages,
      setIsTyping,
      setError,
    });
    Object.assign(out, { hook, abortRef });
    return null;
  }
  const { rerender } = render(<Harness {...initial} />);
  return { current, out, rerender: () => rerender(<Harness {...(current as Props)} />) };
}

const models = (over: Partial<ChatModelsResponse> = {}): ChatModelsResponse => ({
  available_models: [],
  available_sessions: [],
  current_model_id: '',
  current_session_id: '',
  ...over,
});

beforeEach(() => {
  vi.clearAllMocks();
  vi.mocked(fetchGateChat).mockResolvedValue([]);
  vi.mocked(fetchGateChatModels).mockResolvedValue(models());
});

describe('useGateChat', () => {
  it('entering gate mode does not abort a foreign (chat) stream', async () => {
    const chatStream = new AbortController();
    const h = renderGateChat({ mode: 'chat', gateId: null });
    h.out.abortRef.current = chatStream;
    act(() => {
      Object.assign(h.current, { mode: 'gate', gateId: 'g-1' });
      h.rerender();
    });
    await act(async () => {});
    expect(chatStream.signal.aborted).toBe(false);
  });

  it('switching gate rows resets model/session to the new gate session defaults', async () => {
    vi.mocked(fetchGateChatModels)
      .mockResolvedValueOnce(models({ current_model_id: 'm1', current_session_id: 's1' }))
      .mockResolvedValueOnce(models({ current_model_id: 'm2', current_session_id: 's2' }));
    const h = renderGateChat({ mode: 'gate', gateId: 'g-1' });
    await act(async () => {});
    expect(h.out.hook.model).toBe('m1');

    act(() => {
      h.out.hook.setModel('m-user');
    });
    expect(h.out.hook.model).toBe('m-user');

    act(() => {
      Object.assign(h.current, { gateId: 'g-2' });
      h.rerender();
    });
    await act(async () => {});
    expect(h.out.hook.model).toBe('m2');
    expect(h.out.hook.session).toBe('s2');
  });

  it('notifies subscribers when a gate ask settles (success or failure)', async () => {
    vi.mocked(askGate)
      .mockResolvedValueOnce('answer')
      .mockRejectedValueOnce(new Error('boom'))
      .mockResolvedValueOnce('answer');
    const settled = vi.fn();
    const unsubscribe = subscribeGateAskSettled(settled);
    const h = renderGateChat({ mode: 'gate', gateId: 'g-1' });
    await act(async () => {});

    await act(async () => {
      await h.out.hook.send('question');
    });
    expect(settled).toHaveBeenCalledTimes(1);

    await act(async () => {
      await h.out.hook.send('question 2');
    });
    expect(settled).toHaveBeenCalledTimes(2);

    unsubscribe();
    await act(async () => {
      await h.out.hook.send('question 3');
    });
    expect(settled).toHaveBeenCalledTimes(2);
  });
});
