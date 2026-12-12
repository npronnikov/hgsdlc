import { act, renderHook, waitFor } from '@testing-library/react';
import { afterEach, beforeEach, expect, it, vi } from 'vitest';
import { apiRequest, apiRequestBlob, streamAssistantChat } from '../api/request';
import { streamAssistantEvents } from '../api/sse';
import { API_PREFIX, TOKEN_KEY } from './connection';
import { checkServer } from './useConnection';
import { useNotificationSettings } from './notifications';

const { permission, transport } = vi.hoisted(() => ({ permission: vi.fn(), transport: vi.fn() }));
vi.mock('@shared/platform/host', () => ({
  host: {
    defaultServer: 'http://127.0.0.1:8080',
    fetch: transport,
    notifications: { permission },
  },
}));

beforeEach(() => {
  localStorage.clear();
  vi.stubGlobal('fetch', vi.fn(() => { throw new Error('unexpected browser request'); }));
});

afterEach(() => {
  vi.unstubAllGlobals();
  vi.resetAllMocks();
});

it('uses the local API, probes cloud without credentials and scopes the session', async () => {
  expect(API_PREFIX).toBe('http://127.0.0.1:8080/api');
  localStorage.setItem('authToken', 'unrelated');
  localStorage.setItem(TOKEN_KEY, 'current');
  transport.mockResolvedValueOnce(Response.json({ enabled: false }))
    .mockResolvedValueOnce(Response.json({ status: 'ok', data: { result: 1 } }));
  await checkServer('https://cloud.example/hg');
  expect(transport).toHaveBeenCalledWith('https://cloud.example/hg/api/auth/config', expect.objectContaining({
    credentials: 'omit', redirect: 'error', headers: { Accept: 'application/json', 'Content-Type': 'application/json' },
  }));
  await expect(apiRequest('/example')).resolves.toEqual({ result: 1 });
  expect(transport).toHaveBeenLastCalledWith(API_PREFIX + '/example', expect.objectContaining({
    headers: expect.objectContaining({ Authorization: 'Bearer current' }),
  }));
});

it('uses the same host transport for blobs, SSE and NDJSON', async () => {
  transport.mockResolvedValueOnce(new Response('file'))
    .mockResolvedValueOnce(new Response('event: update\ndata: 123\n\n', { headers: { 'Content-Type': 'text/event-stream' } }))
    .mockResolvedValueOnce(new Response('{"type":"done"}\n', { headers: { 'Content-Type': 'application/x-ndjson' } }));
  expect((await apiRequestBlob('/file')).size).toBe(4);
  const signal = new AbortController().signal;
  const onEvent = vi.fn();
  await streamAssistantEvents({ path: '/events', signal, onEvent });
  expect(onEvent).toHaveBeenCalledWith({ event: 'update', data: '123' });
  await streamAssistantChat({ url: API_PREFIX + '/chat', signal, body: {}, onEvent });
  expect(onEvent).toHaveBeenCalledWith({ type: 'done' });
  expect(transport.mock.calls.map(call => call[0])).toEqual(['/file', '/events', '/chat'].map(p => API_PREFIX + p));
});

it('requires explicit opt-in per account and honors OS denial', async () => {
  permission.mockResolvedValue('granted');
  const { result, rerender } = renderHook(user => useNotificationSettings(user), { initialProps: 'alice' });
  await act(async () => {});
  expect(result.current.permission).toBe('default');
  expect(permission).not.toHaveBeenCalledWith(true);
  await act(async () => result.current.toggle());
  expect(result.current.permission).toBe('granted');
  rerender('bob');
  expect(result.current.permission).toBe('default');
  permission.mockResolvedValue('denied');
  window.dispatchEvent(new Event('focus'));
  await waitFor(() => expect(result.current.permission).toBe('denied'));
});
