import { fireEvent, render, screen } from '@testing-library/react';
import { afterEach, expect, it, vi } from 'vitest';
import { useAssistantSplit } from './useAssistantSplit';

function Split({ username }: { username: string }) {
  const { root, separator, chatWidth } = useAssistantSplit(username);
  return <div ref={root}>
    <div role="separator" {...separator} />
    <output>{chatWidth}</output>
  </div>;
}

afterEach(() => {
  vi.restoreAllMocks();
  localStorage.clear();
});

it('restores the shared width per user and ignores invalid or obsolete settings', () => {
  vi.spyOn(HTMLElement.prototype, 'clientWidth', 'get').mockReturnValue(1414);
  localStorage.setItem('hgsdlc.assistant.layout.a', JSON.stringify({ ratio: 0.6, hidden: false }));
  localStorage.setItem('hgsdlc.assistant.layout.b', JSON.stringify({ ratio: -1 }));
  localStorage.setItem('hgsdlc.simple-run.layout.b', JSON.stringify({ ratio: 0.5, hidden: false }));
  const { rerender } = render(<Split username="a" />);
  expect(screen.getByText('560')).toBeInTheDocument();
  fireEvent.keyDown(screen.getByRole('separator'), { key: 'ArrowLeft' });
  rerender(<Split username="b" />);
  expect(screen.getByText('420')).toBeInTheDocument();
  rerender(<Split username="a" />);
  expect(screen.getByText('584')).toBeInTheDocument();
});

it('can resize and reset the sidebar when storage is disabled', () => {
  vi.spyOn(HTMLElement.prototype, 'clientWidth', 'get').mockReturnValue(1414);
  vi.spyOn(Storage.prototype, 'getItem').mockImplementation(() => { throw new Error('denied'); });
  vi.spyOn(Storage.prototype, 'setItem').mockImplementation(() => { throw new Error('denied'); });
  render(<Split username="a" />);
  const divider = screen.getByRole('separator');
  fireEvent.keyDown(divider, { key: 'Home' });
  expect(screen.getByText('800')).toBeInTheDocument();
  fireEvent.keyDown(divider, { key: 'End' });
  expect(screen.getByText('320')).toBeInTheDocument();
  fireEvent.keyDown(divider, { key: 'Enter' });
  expect(screen.getByText('420')).toBeInTheDocument();
});
