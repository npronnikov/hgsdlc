import { afterEach, beforeEach, describe, it, expect, vi } from 'vitest';
import { parseSseFrame, streamAssistantEvents, streamSseEvents, type AssistantSseEvent } from './sse';
import { TOKEN_KEY, UNAUTHORIZED_EVENT } from './request';
import { isOidcSession, tryRefreshOidcSession } from '@shared/auth/oidc';

vi.mock('@shared/auth/oidc', () => ({
  isOidcSession: vi.fn(),
  tryRefreshOidcSession: vi.fn(),
}));

describe('parseSseFrame (SSE wire parser)', () => {
  it('parses a named event frame', () => {
    expect(parseSseFrame('event: proposal\ndata: {"id":"p-1"}')).toEqual({
      event: 'proposal',
      data: '{"id":"p-1"}',
    });
  });

  it('defaults the event name to message (SSE spec)', () => {
    expect(parseSseFrame('data: hello')).toEqual({ event: 'message', data: 'hello' });
  });

  it('ignores comment lines (heartbeat/connected)', () => {
    expect(parseSseFrame(': ping')).toBeNull();
    expect(parseSseFrame(': connected\ndata: x')?.data).toBe('x');
  });

  it('joins multiple data lines with newline', () => {
    expect(parseSseFrame('event: e\ndata: a\ndata: b')).toEqual({ event: 'e', data: 'a\nb' });
  });

  it('strips a single leading space after the colon and tolerates CRLF', () => {
    expect(parseSseFrame('event:proposal\r\ndata:{"a":1}')).toEqual({
      event: 'proposal',
      data: '{"a":1}',
    });
  });

  it('frame without any data line is null', () => {
    expect(parseSseFrame('event: proposal')).toBeNull();
    expect(parseSseFrame('')).toBeNull();
  });
});

function sseResponse(): Response {
  const encoder = new TextEncoder();
  const stream = new ReadableStream<Uint8Array>({
    start(controller): void {
      controller.enqueue(encoder.encode('event: proposal\ndata: {"id":1}\n\n'));
      controller.close();
    },
  });
  return new Response(stream, { headers: { 'content-type': 'text/event-stream' } });
}

describe('streamSseEvents Run compatibility', () => {
  afterEach(() => vi.unstubAllGlobals());

  it('accepts a disabled 204 without a protocol error', async () => {
    vi.stubGlobal('fetch', vi.fn(async () => new Response(null, { status: 204 })));
    const onEvent = vi.fn();
    await expect(streamSseEvents({ path: '/events/runs', signal: new AbortController().signal,
      allowDisabled: true, onEvent })).resolves.toBe('disabled');
    expect(onEvent).not.toHaveBeenCalled();
  });

  it('parses split frames but discards an unterminated final frame', async () => {
    const encoder = new TextEncoder();
    const response = new Response(new ReadableStream<Uint8Array>({
      start(controller) {
        controller.enqueue(encoder.encode('event: run.updated\r\ndata: {"revision":'));
        controller.enqueue(encoder.encode('2}\r\n\r\nevent: run.updated\ndata: {"revision":3'));
        controller.close();
      },
    }), { headers: { 'content-type': 'text/event-stream' } });
    vi.stubGlobal('fetch', vi.fn(async () => response));
    const onEvent = vi.fn();
    await expect(streamSseEvents({ path: '/events/runs', signal: new AbortController().signal, onEvent })).resolves.toBe('closed');
    expect(onEvent).toHaveBeenCalledTimes(1);
    expect(onEvent).toHaveBeenCalledWith({ event: 'run.updated', data: '{"revision":2}' });
  });
});

describe('streamAssistantEvents (session)', () => {
  const events: AssistantSseEvent[] = [];

  beforeEach(() => {
    events.length = 0;
    localStorage.setItem(TOKEN_KEY, 'stale');
    vi.mocked(isOidcSession).mockReturnValue(true);
  });

  afterEach(() => {
    vi.unstubAllGlobals();
    vi.restoreAllMocks();
    localStorage.clear();
  });

  const subscribe = (): Promise<unknown> => streamAssistantEvents({
    path: '/assistant/events',
    signal: new AbortController().signal,
    onEvent: (event) => events.push(event),
  }).then(
    () => 'ended',
    (error: unknown) => error as Error,
  );

  // While the tab was hidden the access token expired; the pending-list request
  // made just before the subscription renewed it, but the stream was already
  // sent with the old one — its late 401 must not end the renewed session.
  it('retries with the renewed token instead of ending the session on a stale 401', async () => {
    const unauthorized = vi.fn();
    window.addEventListener(UNAUTHORIZED_EVENT, unauthorized);
    const fetchMock = vi.fn(async (_url: unknown, init: RequestInit): Promise<Response> => {
      if ((init.headers as Record<string, string>).Authorization === 'Bearer fresh') return sseResponse();
      localStorage.setItem(TOKEN_KEY, 'fresh');
      return new Response('Unauthorized', { status: 401 });
    });
    vi.stubGlobal('fetch', fetchMock);
    vi.mocked(tryRefreshOidcSession).mockResolvedValue('fresh');

    const outcome = await subscribe();

    expect(outcome).toBe('ended');
    expect(fetchMock).toHaveBeenCalledTimes(2);
    expect(events).toHaveLength(1);
    expect(unauthorized).not.toHaveBeenCalled();
    expect(localStorage.getItem(TOKEN_KEY)).toBe('fresh');
  });

  it('ends the session when the token cannot be renewed', async () => {
    const unauthorized = vi.fn();
    window.addEventListener(UNAUTHORIZED_EVENT, unauthorized);
    vi.stubGlobal('fetch', vi.fn(async () => new Response('Unauthorized', { status: 401 })));
    vi.mocked(tryRefreshOidcSession).mockResolvedValue(null);

    const outcome = await subscribe();

    expect((outcome as Error).message).toMatch(/^401/);
    expect(unauthorized).toHaveBeenCalledTimes(1);
    expect(localStorage.getItem(TOKEN_KEY)).toBeNull();
  });

  it('does not refresh outside an OIDC session', async () => {
    vi.mocked(isOidcSession).mockReturnValue(false);
    const fetchMock = vi.fn(async () => new Response('Unauthorized', { status: 401 }));
    vi.stubGlobal('fetch', fetchMock);

    await subscribe();

    expect(tryRefreshOidcSession).not.toHaveBeenCalled();
    expect(fetchMock).toHaveBeenCalledTimes(1);
  });
});
