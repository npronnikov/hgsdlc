import { describe, expect, it, vi } from 'vitest';
import { streamAssistantChat } from '@shared/index';
import { streamRepoChatMessage } from './repoChatApi';

vi.mock('@shared/index', () => ({ API_PREFIX: '/api', streamAssistantChat: vi.fn() }));

describe('streamRepoChatMessage', () => {
  it('delivers the request before disconnecting a chat that was closed immediately', async () => {
    let finish!: (value: boolean) => void;
    vi.mocked(streamAssistantChat).mockImplementation(() => new Promise((resolve) => { finish = resolve; }));
    const page = new AbortController();
    const sent = streamRepoChatMessage('first', { message: 'task', mode: 'edit' }, page.signal, vi.fn());
    const request = vi.mocked(streamAssistantChat).mock.lastCall?.[0];
    if (!request) throw new Error('Missing stream request');

    page.abort();
    expect(request.signal.aborted).toBe(false);
    request.onAccepted?.();
    expect(request.signal.aborted).toBe(true);
    finish(false);
    await sent;
  });
});
