import { describe, it, expect } from 'vitest';
import { parseSseFrame } from './sse';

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
