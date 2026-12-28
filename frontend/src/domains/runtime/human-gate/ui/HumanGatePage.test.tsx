import { fireEvent, render, screen } from '@testing-library/react';
import { MemoryRouter, Route, Routes, useLocation } from 'react-router-dom';
import { beforeEach, expect, it, vi } from 'vitest';
import { HumanGatePage } from './HumanGatePage';

const listPermission = vi.hoisted(() => ({ value: true }));
vi.mock('@shared/index', async () => ({
  ...await vi.importActual<typeof import('@shared/index')>('@shared/index'),
  useAuth: () => ({ user: { permissions: { run_list: listPermission.value, run_console: false } } }),
}));
vi.mock('@domains/runtime/gate', () => ({
  GatePanel: ({ runId, gateId, onResolved, returnAfterApplied }: {
    runId: string; gateId: string; onResolved: () => void; returnAfterApplied?: boolean;
  }) => (
    <button onClick={onResolved} data-return-after-applied={String(returnAfterApplied)}>{runId}/{gateId}</button>
  ),
  GateClarificationPanel: () => null,
}));

function Destination() {
  const { pathname, search } = useLocation();
  return <div>{pathname}{search}</div>;
}

function open(returnTo?: string, returnAfterApplied = false) {
  const search = new URLSearchParams({ runId: 'r1', gateId: 'g1', gateKind: 'human_approval' });
  if (returnTo) search.set('returnTo', returnTo);
  render(<MemoryRouter initialEntries={[`/gate-approval?${search}`]}><Routes>
    <Route path="/gate-approval" element={<HumanGatePage />} />
    <Route path="*" element={<Destination />} />
  </Routes></MemoryRouter>);
  const gate = screen.getByRole('button', { name: 'r1/g1' });
  expect(gate).toHaveAttribute('data-return-after-applied', String(returnAfterApplied));
  fireEvent.click(gate);
}

beforeEach(() => { listPermission.value = true; });

it('returns from a resolved review to Run Console for the reviewed run', () => {
  open('run-console', true);
  expect(screen.getByText('/run-console?runId=r1')).toBeInTheDocument();
});

it('returns to Gates Inbox from its visual review link', () => {
  open('gates-inbox', true);
  expect(screen.getByText('/gates-inbox')).toBeInTheDocument();
});

it.each([undefined, '//example.invalid'])('keeps the existing Run Console return for %s', (returnTo) => {
  open(returnTo);
  expect(screen.getByText('/run-console?runId=r1')).toBeInTheDocument();
});

it('does not navigate to Run Console without its permission', () => {
  listPermission.value = false;
  open('run-console', true);
  expect(screen.getByText('/gates-inbox')).toBeInTheDocument();
});
