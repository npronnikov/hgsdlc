import { fireEvent, render, screen } from '@testing-library/react';
import { afterEach, expect, it, vi } from 'vitest';
import { MemoryRouter, useLocation } from 'react-router-dom';
import type { ReactNode } from 'react';
import { OverviewPage } from './OverviewPage';
vi.mock('@app/shell', () => ({ HeaderActionsPortal: ({ children }: { children: ReactNode }) => children }));
vi.mock('@shared/index', async () => ({ ...await vi.importActual('@shared/index'),
  useAuth: () => ({ user: { permissions: { run_console: true } } }),
  apiRequest: vi.fn().mockResolvedValue({ metrics: { active_runs: 2 }, health: { status: 'healthy' },
    recent_runs: [{ run_id: 'run-1', project: 'Project Alpha' }],
    gate_inbox: [{ title: 'Review Alpha', gate_id: 'gate-1', run_id: 'run-1', gate_kind: 'human_approval' }] }),
}));
function Location() { const l = useLocation(); return <output>{l.pathname}{l.search}</output>; }
afterEach(() => vi.restoreAllMocks());
it('exposes filtered metric, run and gate destinations while modifier clicks preserve the overview', async () => {
  const open = vi.spyOn(window, 'open').mockReturnValue(null);
  const { container } = render(<MemoryRouter initialEntries={['/overview']}><OverviewPage /><Location /></MemoryRouter>);
  expect(await screen.findByRole('link', { name: 'Project Alpha' })).toHaveAttribute('href', '/run-console?runId=run-1');
  expect(screen.getByRole('link', { name: 'Review Alpha' })).toHaveAttribute('href', '/gate-approval?runId=run-1&gateId=gate-1&gateKind=human_approval');
  expect(container.querySelector('.overview-metric-card a')).toHaveAttribute('href', '/run-console?status=active');
  fireEvent.click(container.querySelector('.overview-metric-card .metric-value')!, { ctrlKey: true });
  expect(open).toHaveBeenCalledWith('/run-console?status=active', '_blank', 'noopener');
  expect(screen.getByRole('status').textContent).toBe('/overview');
});
