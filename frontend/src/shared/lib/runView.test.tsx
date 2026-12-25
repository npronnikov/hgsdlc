import { act, renderHook } from '@testing-library/react';
import { MemoryRouter, useLocation, useNavigate } from 'react-router-dom';
import { afterEach, expect, it, vi } from 'vitest';
import { useRunViewPreference } from './runView';

afterEach(() => {
  vi.restoreAllMocks();
  localStorage.clear();
});

function openView(path = '/run-launch') {
  return renderHook((username: string) => ({
    ...useRunViewPreference(username), location: useLocation(), navigate: useNavigate(),
  }), {
    initialProps: 'a',
    wrapper: ({ children }) => <MemoryRouter initialEntries={[path]}>{children}</MemoryRouter>,
  });
}

it('forces Simple Mode when the account cannot use the classic view', () => {
  localStorage.setItem('hgsdlc.run-view.a', 'classic');
  const view = renderHook(() => useRunViewPreference('a', false), {
    wrapper: ({ children }) => <MemoryRouter initialEntries={['/run-console?runId=7&view=classic']}>
      {children}
    </MemoryRouter>,
  });
  expect(view.result.current.mode).toBe('simple');
  act(view.result.current.toggle);
  expect(view.result.current.mode).toBe('simple');
  expect(localStorage.getItem('hgsdlc.run-view.a')).toBe('classic');
});

it('opens simple first, restores choices per username and ignores invalid settings', () => {
  localStorage.setItem('hgsdlc.run-view.a', 'invalid');
  const view = openView();
  expect(view.result.current.mode).toBe('simple');
  act(view.result.current.toggle);
  view.rerender('b');
  expect(view.result.current.mode).toBe('simple');
  view.rerender('a');
  expect(view.result.current.mode).toBe('classic');
  view.unmount();
  const next = openView('/run-console?runId=1&view=unknown');
  expect(next.result.current.mode).toBe('classic');
  act(next.result.current.toggle);
  expect(openView().result.current.mode).toBe('simple');
});

it('respects explicit links without writing them back and keeps list filters', () => {
  const view = openView('/run-console?runId=7&view=classic&status=failed').result;
  expect(view.current.mode).toBe('classic');
  expect(localStorage.getItem('hgsdlc.run-view.a')).toBeNull();
  act(view.current.toggle);
  expect(view.current.location.search).toBe('?runId=7&view=simple&status=failed');
  act(() => view.current.navigate(-1));
  expect(view.current.mode).toBe('classic');
  act(() => view.current.navigate('/run-console?status=failed&view=classic'));
  expect(view.current.mode).toBe('simple');
  act(view.current.toggle);
  expect(view.current.location.search).toBe('?status=failed&view=classic');
  act(() => view.current.navigate('/run-console?runId=7&view=simple'));
  expect(view.current.mode).toBe('simple');
  act(() => view.current.navigate('/run-launch'));
  expect(view.current.mode).toBe('classic');
});

it('keeps the session choice across routes with storage blocked', () => {
  vi.spyOn(Storage.prototype, 'getItem').mockImplementation(() => { throw new Error('denied'); });
  vi.spyOn(Storage.prototype, 'setItem').mockImplementation(() => { throw new Error('denied'); });
  const view = openView().result;
  expect(view.current.mode).toBe('simple');
  act(view.current.toggle);
  act(() => view.current.navigate('/run-console?runId=1'));
  expect(view.current.mode).toBe('classic');
});
