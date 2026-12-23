import { act, renderHook } from '@testing-library/react';
import { afterEach, expect, it, vi } from 'vitest';
import { useSimpleSplit } from './useSimpleSplit';

afterEach(() => {
  vi.restoreAllMocks();
  localStorage.clear();
});

it('keeps chat visibility per account and falls back to a visible chat on invalid data', () => {
  localStorage.setItem('hgsdlc.simple-run.layout.b', JSON.stringify({ ratio: -1, hidden: true }));
  const { result, rerender } = renderHook((name: string) => useSimpleSplit(name), { initialProps: 'a' });
  expect(result.current.hidden).toBe(false);
  act(result.current.toggle);
  expect(result.current.hidden).toBe(true);
  rerender('b');
  expect(result.current.hidden).toBe(false);
  rerender('a');
  expect(result.current.hidden).toBe(true);
});

it('can hide and show the chat when storage is blocked', () => {
  vi.spyOn(Storage.prototype, 'getItem').mockImplementation(() => { throw new Error('denied'); });
  vi.spyOn(Storage.prototype, 'setItem').mockImplementation(() => { throw new Error('denied'); });
  const { result } = renderHook(() => useSimpleSplit('a'));
  act(result.current.toggle);
  expect(result.current.hidden).toBe(true);
  act(result.current.toggle);
  expect(result.current.hidden).toBe(false);
});
