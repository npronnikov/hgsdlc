import { act, renderHook } from '@testing-library/react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

import { streamAssistantEvents } from '@shared/index';
import { useAppLogStream } from './useAppLogStream';

vi.mock('@shared/index', async () => {
  const actual = await vi.importActual<typeof import('@shared/index')>('@shared/index');
  return { ...actual, streamAssistantEvents: vi.fn() };
});

const streamMock = vi.mocked(streamAssistantEvents);

/** SSE-канал, живущий до конца теста: первый кадр уходит сразу, дальше — вручную. */
function liveStream(firstFrame?: { event: string; data: string }): {
  emit: (event: string, data: string) => void;
} {
  let emit: ((event: string, data: string) => void) | null = null;
  streamMock.mockImplementation(async ({ onEvent }) => {
    emit = (event, data) => onEvent({ event, data });
    if (firstFrame) onEvent(firstFrame);
    return new Promise<void>(() => {}); // сервер держит канал вечно (heartbeat)
  });
  return { emit: (event, data) => emit!(event, data) };
}

const flush = async (ms = 0): Promise<void> => {
  await act(async () => {
    await vi.advanceTimersByTimeAsync(ms);
  });
};

describe('useAppLogStream', () => {
  beforeEach(() => {
    vi.useFakeTimers();
    vi.clearAllMocks();
  });

  afterEach(() => {
    vi.useRealTimers();
  });

  it('shows disabled and stops reconnecting when the server emits a disabled frame', async () => {
    streamMock.mockImplementation(async ({ onEvent }) => {
      onEvent({ event: 'disabled', data: '{}' });
    });

    const { result } = renderHook(() => useAppLogStream());
    await flush(10_000);

    expect(result.current.status).toBe('disabled');
    expect(result.current.content).toBe('');
    expect(streamMock).toHaveBeenCalledTimes(1);
  });

  it('seeds the buffer from the snapshot frame, replaces it on snapshot/reset and appends log frames', async () => {
    const { emit } = liveStream({
      event: 'snapshot',
      data: JSON.stringify({ path: '/var/log/app.log', truncated: false, content: 'first\n' }),
    });

    const { result } = renderHook(() => useAppLogStream());
    await flush();

    expect(result.current.status).toBe('live');
    expect(result.current.content).toBe('first\n');

    act(() => emit('log', JSON.stringify({ content: 'more\n' })));
    act(() => emit('log', JSON.stringify({ content: 'lines\n' })));
    expect(result.current.content).toBe('first\nmore\nlines\n');

    act(() => emit('snapshot', JSON.stringify({ content: 'resynced\n' })));
    expect(result.current.content).toBe('resynced\n');

    act(() => emit('log', JSON.stringify({ content: 'after-resync\n' })));
    act(() => emit('reset', JSON.stringify({ content: 'after-rollover\n', reason: 'rollover' })));
    expect(result.current.content).toBe('after-rollover\n');
    expect(result.current.trimmedBytes).toBe(0);
  });

  it('trims the head of the buffer to the first newline past the cap', async () => {
    const CAP = 512 * 1024;
    const line = (ch: string): string => ch.repeat(63) + '\n'; // ровно 64 символа
    // 9000 строк × 64 = 576000 > CAP: при замене срезается 51776 символов (809 строк)
    const bigSnapshot = new Array(9000).fill(line('a')).join('');
    const { emit } = liveStream({ event: 'snapshot', data: JSON.stringify({ content: bigSnapshot }) });

    const { result } = renderHook(() => useAppLogStream());
    await flush();

    expect(result.current.trimmedBytes).toBe(51776);
    expect(result.current.content.length).toBe(CAP - 64);
    expect(result.current.content.startsWith('a')).toBe(true); // строка не разрезана
    expect(result.current.content.endsWith('\n')).toBe(true);

    // аппенд через кап: срезаются ещё 128 символов (2 строки) с головы
    act(() => emit('log', JSON.stringify({ content: line('b') + line('c') })));
    expect(result.current.trimmedBytes).toBe(51776 + 128);
    expect(result.current.content.length).toBe(CAP - 64);
    expect(result.current.content.endsWith(line('c'))).toBe(true);
  });

  it('switches workers, aborts the old stream and discards late frames', () => {
    const streams: Array<Parameters<typeof streamAssistantEvents>[0]> = [];
    streamMock.mockImplementation(async (request) => {
      streams.push(request);
      return new Promise<void>(() => {});
    });
    const { result, rerender } = renderHook(({ workerId }) => useAppLogStream(workerId), {
      initialProps: { workerId: 'worker-a' },
    });
    act(() => streams[0]?.onEvent({ event: 'snapshot', data: '{"content":"first"}' }));
    expect(result.current.content).toBe('first');

    rerender({ workerId: 'worker-b' });
    expect(streams[0]?.signal?.aborted).toBe(true);
    expect(streams[1]?.path).toBe('/app-logs/stream?worker_id=worker-b');
    expect(result.current.content).toBe('');
    act(() => streams[1]?.onEvent({ event: 'snapshot', data: '{"content":"second"}' }));
    act(() => streams[0]?.onEvent({ event: 'log', data: '{"content":"late"}' }));
    expect(result.current.content).toBe('second');
  });

  it('reconnects after the socket drops', async () => {
    streamMock.mockResolvedValue(); // чистый resolve = обрыв сокета

    const { result } = renderHook(() => useAppLogStream());
    await flush();
    expect(result.current.status).toBe('reconnecting');
    expect(streamMock).toHaveBeenCalledTimes(1);

    await flush(5000);
    expect(streamMock).toHaveBeenCalledTimes(2);
    expect(result.current.status).toBe('reconnecting');
  });

  it('reconnects while the stream keeps failing', async () => {
    streamMock.mockRejectedValue(new Error('backend down'));

    const { result } = renderHook(() => useAppLogStream());
    await flush();
    expect(result.current.status).toBe('reconnecting');

    await flush(5000);
    expect(streamMock).toHaveBeenCalledTimes(2);
  });

  it('stops retrying after a 401 (AuthProvider already redirects)', async () => {
    streamMock.mockRejectedValue(new Error('401-Unauthorized: user is not authorized'));

    renderHook(() => useAppLogStream());
    await flush(10_000);

    expect(streamMock).toHaveBeenCalledTimes(1);
  });

  it('shows disabled after a 403 instead of retrying', async () => {
    streamMock.mockRejectedValue(Object.assign(new Error('FORBIDDEN: nope'), { status: 403 }));

    const { result } = renderHook(() => useAppLogStream());
    await flush(10_000);

    expect(result.current.status).toBe('disabled');
    expect(streamMock).toHaveBeenCalledTimes(1);
  });
});
