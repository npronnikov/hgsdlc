import { afterEach, describe, expect, it, vi } from 'vitest';
import { fireEvent, render, screen } from '@testing-library/react';
import { MemoryRouter, Route, Routes, useLocation } from 'react-router-dom';
import type { ReactNode } from 'react';
import { GatesInboxPage } from './GatesInboxPage';

vi.mock('@app/shell', () => ({ HeaderActionsPortal: ({ children }: { children: ReactNode }) => children }));
vi.mock('../hooks', () => ({ useGatesInbox: () => ({ loading: false, reload: vi.fn(), gates: [
  { gate_id: 'g1', run_id: 'r1', node_id: 'initial', gate_kind: 'human_approval', status: 'awaiting_assignee_decision' },
  { gate_id: 'g2', run_id: 'r1', node_id: 'review', gate_kind: 'human_approval', status: 'review_in_progress' },
  { gate_id: 'g3', run_id: 'r1', node_id: 'final', gate_kind: 'human_approval', status: 'awaiting_final_assignee_decision' },
  { gate_id: 'g4', run_id: 'r1', node_id: 'input', gate_kind: 'human_input', status: 'awaiting_input' },
] }) }));

function Location() {
  const location = useLocation();
  return <div data-testid="location">{location.pathname}{location.search}</div>;
}
afterEach(() => { document.body.innerHTML = ''; });
describe('role review inbox', () => {
  it('counts all approval decision phases and routes the selected gate', () => {
    const { container } = render(
      <MemoryRouter future={{ v7_startTransition: true, v7_relativeSplatPath: true }}>
        <Routes>
          <Route path="/" element={<GatesInboxPage />} />
          <Route path="*" element={<div />} />
        </Routes>
        <Location />
      </MemoryRouter>,
    );
    const values = Array.from(container.querySelectorAll('.gates-inbox-summary-value')).map(n => n.textContent);
    expect(values).toEqual(['4', '3', '1', '3', '1']);
    fireEvent.click(screen.getByText('review'));
    expect(screen.getByTestId('location').textContent).toBe('/gate-approval?runId=r1&gateId=g2&gateKind=human_approval&returnTo=gates-inbox');
  });
});

it('exposes the gate link and opens the row background without losing inbox filters', () => {
  const open = vi.spyOn(window, 'open').mockReturnValue(null);
  render(<MemoryRouter initialEntries={['/gates-inbox?kind=human_input']}><GatesInboxPage /><Location /></MemoryRouter>);
  expect(screen.getByRole('link', { name: /input/ })).toHaveAttribute('href', '/gate-input?runId=r1&gateId=g4&gateKind=human_input');
  fireEvent.click(screen.getByTestId('gates-inbox-row'), { ctrlKey: true });
  expect(open).toHaveBeenCalledWith('/gate-input?runId=r1&gateId=g4&gateKind=human_input', '_blank', 'noopener');
  expect(screen.getByTestId('location').textContent).toBe('/gates-inbox?kind=human_input');
  open.mockRestore();
});
