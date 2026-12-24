import { fireEvent, render, screen } from '@testing-library/react';
import { MemoryRouter, Route, Routes, useLocation } from 'react-router-dom';
import { beforeEach, expect, it, vi } from 'vitest';
import { HumanGatePage } from './HumanGatePage';

const productPermission = vi.hoisted(() => ({ value: true }));
vi.mock('@shared/index', async () => ({
  ...await vi.importActual<typeof import('@shared/index')>('@shared/index'),
  useAuth: () => ({ user: { permissions: { product_launch: productPermission.value, run_console: true } } }),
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

beforeEach(() => { productPermission.value = true; });

it('returns from a resolved review to Product Pipeline for the reviewed run', () => {
  open('product-pipeline', true);
  expect(screen.getByText('/product-pipeline?runId=r1')).toBeInTheDocument();
});

it('returns to Gates Inbox from its visual review link', () => {
  open('gates-inbox', true);
  expect(screen.getByText('/gates-inbox')).toBeInTheDocument();
});

it.each([undefined, '//example.invalid'])('keeps the existing Run Console return for %s', (returnTo) => {
  open(returnTo);
  expect(screen.getByText('/run-console?runId=r1')).toBeInTheDocument();
});

it('does not navigate to Product Pipeline without its permission', () => {
  productPermission.value = false;
  open('product-pipeline');
  expect(screen.getByText('/run-console?runId=r1')).toBeInTheDocument();
});
