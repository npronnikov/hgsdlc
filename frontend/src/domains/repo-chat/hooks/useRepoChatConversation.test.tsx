/**
 * Ход агента не зависит от страницы: открытие чата с идущим ходом подключается к нему,
 * уход со страницы только отключает стрим (без отмены хода), обрыв без терминала —
 * переподключение.
 */

import { act, renderHook, waitFor } from '@testing-library/react';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import type { RepoChat, RepoChatStreamEvent } from '../model';
import { ApiRequestError } from '@shared/index';
import { reattachDelayMs, useRepoChatConversation } from './useRepoChatConversation';
import { patchFileName, useRepoChatChanges } from './useRepoChatChanges';

const api = vi.hoisted(() => ({
  fetchRepoChat: vi.fn(),
  fetchRepoChatChanges: vi.fn(),
  fetchRepoChatDiff: vi.fn(),
  fetchRepoChatMessages: vi.fn(),
  streamRepoChatMessage: vi.fn(),
  attachRepoChatTurn: vi.fn(),
  cancelRepoChatTurn: vi.fn(),
}));

vi.mock('../api', () => api);

type Emit = (event: RepoChatStreamEvent) => void;

function chat(overrides: Partial<RepoChat> = {}): RepoChat {
  return {
    id: 'c1', project_id: 'p1', repository_alias: 'main', base_branch: 'main', base_head_sha: 'abc',
    status: 'ready', error_message: null, title: 't', created_at: null, updated_at: null, turn_active: false, awaiting_answer: false,
    ...overrides,
  };
}

describe('useRepoChatConversation', () => {
  beforeEach(() => {
    Object.values(api).forEach((fn) => fn.mockReset());
    api.fetchRepoChatMessages.mockResolvedValue([]);
    api.cancelRepoChatTurn.mockResolvedValue(undefined);
  });

  it('attaches to a turn that is already running when the chat opens', async () => {
    api.fetchRepoChat.mockResolvedValueOnce(chat({ turn_active: true })).mockResolvedValue(chat());
    let emit: Emit = () => undefined;
    let finish: (value: boolean) => void = () => undefined;
    api.attachRepoChatTurn.mockImplementation((_id: string, _signal: AbortSignal, onEvent: Emit) => {
      emit = onEvent;
      return new Promise<boolean>((resolve) => { finish = resolve; });
    });

    const { result } = renderHook(() => useRepoChatConversation('c1'));

    await waitFor(() => expect(api.attachRepoChatTurn).toHaveBeenCalledTimes(1));
    expect(result.current.streaming).toBe(true);
    act(() => emit({ type: 'message', text: 'накопленный ответ' }));
    expect(result.current.liveTurn?.text).toBe('накопленный ответ');

    act(() => {
      emit({ type: 'done', stop_reason: 'end_turn' });
      finish(true);
    });
    await waitFor(() => expect(result.current.streaming).toBe(false));
    expect(result.current.turnRevision).toBe(1);
  });

  it('recovers the running reply after a temporary attach failure on reload', async () => {
    api.fetchRepoChat.mockResolvedValue(chat({ turn_active: true }));
    api.attachRepoChatTurn
      .mockRejectedValueOnce(new ApiRequestError('busy', 'CAPACITY_UNAVAILABLE', [], 503))
      .mockImplementation((_id: string, _signal: AbortSignal, emit: Emit) => {
        emit({ type: 'message', text: 'Уже выполнено' });
        return new Promise<boolean>(() => undefined);
      });
    const { result } = renderHook(() => useRepoChatConversation('c1'));
    await waitFor(() => expect(result.current.liveTurn?.text).toBe('Уже выполнено'));
    expect(result.current.streaming).toBe(true);
    expect(api.streamRepoChatMessage).not.toHaveBeenCalled();
  });

  it('keeps the partial reply visible until the attached stream replays it', async () => {
    api.fetchRepoChat.mockResolvedValue(chat({ turn_active: true }));
    let replay!: Emit;
    api.attachRepoChatTurn.mockImplementationOnce(async (_id: string, _signal: AbortSignal, emit: Emit) => {
      emit({ type: 'message', text: 'Часть ответа' });
      return false;
    }).mockImplementation((_id: string, _signal: AbortSignal, emit: Emit) => {
      replay = emit;
      emit({ type: 'ping' });
      return new Promise<boolean>(() => undefined);
    });

    const { result } = renderHook(() => useRepoChatConversation('c1'));
    await waitFor(() => expect(replay).toBeDefined());
    expect(result.current.liveTurn?.text).toBe('Часть ответа');
    act(() => replay({ type: 'message', text: 'Часть ответа и продолжение' }));
    expect(result.current.liveTurn?.text).toBe('Часть ответа и продолжение');
  });

  it('keeps the composer busy until the completed turn history arrives', async () => {
    api.fetchRepoChat.mockResolvedValue(chat());
    const { result } = renderHook(() => useRepoChatConversation('c1'));
    await waitFor(() => expect(result.current.chat).not.toBeNull());
    let finishHistory!: (rows: never[]) => void;
    api.fetchRepoChatMessages.mockImplementationOnce(() => new Promise((resolve) => { finishHistory = resolve; }));
    api.streamRepoChatMessage.mockImplementation((_id, _payload, _signal, emit: Emit) => {
      emit({ type: 'done', stop_reason: 'end_turn' });
      return Promise.resolve(true);
    });
    act(() => { void result.current.send('first', 'edit'); });
    await waitFor(() => expect(finishHistory).toBeDefined());
    expect(result.current.streaming).toBe(true);
    expect(await result.current.send('second', 'edit')).toBe(false);
    act(() => finishHistory([]));
    await waitFor(() => expect(result.current.streaming).toBe(false));
  });

  it('leaving the page disconnects the stream without cancelling the turn', async () => {
    api.fetchRepoChat.mockResolvedValue(chat());
    let streamSignal: AbortSignal | null = null;
    api.streamRepoChatMessage.mockImplementation((_id: string, _payload: unknown, signal: AbortSignal) => {
      streamSignal = signal;
      return new Promise<boolean>(() => undefined);
    });
    const { result, unmount } = renderHook(() => useRepoChatConversation('c1'));
    await waitFor(() => expect(result.current.chat).not.toBeNull());

    act(() => {
      void result.current.send('долгая задача', 'edit');
    });
    await waitFor(() => expect(api.streamRepoChatMessage).toHaveBeenCalled());
    unmount();

    expect(streamSignal!.aborted).toBe(true);
    expect(api.cancelRepoChatTurn).not.toHaveBeenCalled();
  });

  it('re-attaches when the stream drops without a terminal event', async () => {
    api.fetchRepoChat.mockResolvedValue(chat());
    api.streamRepoChatMessage.mockImplementation((_id: string, _p: unknown, _s: AbortSignal, onEvent: Emit) => {
      onEvent({ type: 'message', text: 'часть' });
      return Promise.resolve(false);
    });
    api.attachRepoChatTurn.mockImplementation((_id: string, _s: AbortSignal, onEvent: Emit) => {
      onEvent({ type: 'message', text: 'часть' });
      onEvent({ type: 'done', stop_reason: 'end_turn' });
      return Promise.resolve(true);
    });
    const { result } = renderHook(() => useRepoChatConversation('c1'));
    await waitFor(() => expect(result.current.chat).not.toBeNull());

    await act(async () => {
      await result.current.send('вопрос', 'plan');
    });

    expect(api.attachRepoChatTurn).toHaveBeenCalledTimes(1);
    expect(result.current.streaming).toBe(false);
    expect(result.current.turnRevision).toBe(1);
  });

  it('reports a turn that failed to start so the composer can keep the text', async () => {
    api.fetchRepoChat.mockResolvedValue(chat());
    api.streamRepoChatMessage.mockRejectedValue(
      new ApiRequestError('REPO_CHAT_BUSY: a turn is already in progress', 'REPO_CHAT_BUSY', [], 409));

    const { result } = renderHook(() => useRepoChatConversation('c1'));
    await waitFor(() => expect(result.current.chat?.status).toBe('ready'));

    let started: boolean | undefined;
    await act(async () => {
      started = await result.current.send('Поправь README', 'plan');
    });

    expect(started).toBe(false);
    expect(api.attachRepoChatTurn).not.toHaveBeenCalled();
    expect(result.current.pendingUserMessage).toBeNull();
    expect(result.current.streaming).toBe(false);
  });

  it('re-attaches when the network fails in the middle of the stream', async () => {
    api.fetchRepoChat.mockResolvedValue(chat());
    api.streamRepoChatMessage.mockImplementation((_id: string, _p: unknown, _s: AbortSignal, onEvent: Emit) => {
      onEvent({ type: 'message', text: 'часть' });
      return Promise.reject(new TypeError('network error'));
    });
    api.attachRepoChatTurn
      .mockRejectedValueOnce(new TypeError('Failed to fetch'))
      .mockImplementation((_id: string, _s: AbortSignal, onEvent: Emit) => {
        onEvent({ type: 'message', text: 'часть и конец' });
        onEvent({ type: 'done', stop_reason: 'end_turn' });
        return Promise.resolve(true);
      });
    const { result } = renderHook(() => useRepoChatConversation('c1'));
    await waitFor(() => expect(result.current.chat).not.toBeNull());

    let started: boolean | undefined;
    await act(async () => {
      started = await result.current.send('вопрос', 'edit');
    });

    expect(started).toBe(true);
    expect(api.attachRepoChatTurn).toHaveBeenCalledTimes(2);
    expect(result.current.streaming).toBe(false);
    expect(result.current.turnRevision).toBe(1);
  });

  it('treats a request lost before the server saw it as not started', async () => {
    api.fetchRepoChat.mockResolvedValue(chat());
    api.streamRepoChatMessage.mockRejectedValue(new TypeError('Failed to fetch'));
    api.attachRepoChatTurn.mockImplementation((_id: string, _s: AbortSignal, onEvent: Emit) => {
      onEvent({ type: 'done', stop_reason: 'no_active_turn' });
      return Promise.resolve(true);
    });
    const { result } = renderHook(() => useRepoChatConversation('c1'));
    await waitFor(() => expect(result.current.chat).not.toBeNull());

    let started: boolean | undefined;
    await act(async () => {
      started = await result.current.send('вопрос', 'edit');
    });

    expect(started).toBe(false);
    expect(api.attachRepoChatTurn).toHaveBeenCalledTimes(1);
  });

  it('shows the reply when the initial turn finishes between preparation polls', async () => {
    api.fetchRepoChat.mockResolvedValueOnce(chat({ status: 'preparing', turn_active: true }))
      .mockResolvedValue(chat());
    const question = { id: 'm1', content: 'first task' };
    const reply = { id: 'm2', content: 'completed' };
    api.fetchRepoChatMessages.mockResolvedValueOnce([question]).mockResolvedValue([question, reply]);

    const { result } = renderHook(() => useRepoChatConversation('c1'));
    await waitFor(() => expect(result.current.messages).toEqual([question]));
    await waitFor(() => expect(result.current.messages).toEqual([question, reply]), { timeout: 5000 });
    expect(api.attachRepoChatTurn).not.toHaveBeenCalled();
  });

  it('reloads history after a transient failure in a ready chat', async () => {
    api.fetchRepoChat.mockResolvedValue(chat());
    const messages = [{ id: 'm1', content: 'previous message' }];
    api.fetchRepoChatMessages.mockRejectedValueOnce(new Error('offline')).mockResolvedValue(messages);
    const { result } = renderHook(() => useRepoChatConversation('c1'));
    await waitFor(() => expect(result.current.messages).toEqual(messages), { timeout: 5000 });
  }, 10000);

  it('keeps polling after a transient error and reports not found only for a missing chat', async () => {
    api.fetchRepoChat.mockRejectedValueOnce(new Error('network down')).mockResolvedValue(chat());
    const { result, unmount } = renderHook(() => useRepoChatConversation('c1'));

    await waitFor(() => expect(api.fetchRepoChat).toHaveBeenCalledTimes(1));
    expect(result.current.notFound).toBe(false);
    await waitFor(() => expect(result.current.chat?.status).toBe('ready'), { timeout: 5000 });
    expect(result.current.notFound).toBe(false);
    unmount();

    api.fetchRepoChat.mockReset();
    api.fetchRepoChat.mockRejectedValue(new ApiRequestError('Chat not found', 'NOT_FOUND', [], 404));
    const missing = renderHook(() => useRepoChatConversation('c2'));
    await waitFor(() => expect(missing.result.current.notFound).toBe(true));
  }, 10000);
});

describe('repo chat helpers', () => {
  it('reattaches immediately first, then backs off up to a cap', () => {
    expect(reattachDelayMs(1)).toBe(0);
    expect(reattachDelayMs(2)).toBe(500);
    expect(reattachDelayMs(5)).toBe(2000);
    expect(reattachDelayMs(20)).toBe(5000);
  });

  it('names the patch like the server does', () => {
    expect(patchFileName('0123456789abcdef', 'backend')).toBe('backend-chat-01234567.patch');
    expect(patchFileName('0123456789abcdef', null)).toBe('repo-chat-01234567.patch');
  });
});

describe('useRepoChatChanges', () => {
  it('refreshes the selected diff and clears it when the next file fails to load', async () => {
    api.fetchRepoChatChanges.mockResolvedValue([{ path: 'a' }, { path: 'b' }]);
    api.fetchRepoChatDiff.mockResolvedValueOnce({ diff: 'first' })
      .mockResolvedValueOnce({ diff: 'updated' }).mockRejectedValueOnce(new Error('offline'));
    const { result } = renderHook(() => useRepoChatChanges('c1', true, 0));
    await waitFor(() => expect(result.current.changes).toHaveLength(2));
    act(() => result.current.select('a'));
    await waitFor(() => expect(result.current.diff).toBe('first'));
    act(() => result.current.reload());
    await waitFor(() => expect(result.current.diff).toBe('updated'));
    act(() => result.current.select('b'));
    await waitFor(() => expect(result.current.diffLoading).toBe(false));
    expect(result.current.diff).toBeNull();
  });
});
