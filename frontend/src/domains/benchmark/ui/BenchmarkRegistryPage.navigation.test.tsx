import { fireEvent, render, screen } from '@testing-library/react';
import { afterEach, expect, it, vi } from 'vitest';
import { MemoryRouter, useLocation } from 'react-router-dom';
import type { ReactNode } from 'react';
import { BenchmarkRegistryPage } from './BenchmarkRegistryPage';
vi.mock('@app/shell', () => ({ HeaderActionsPortal: ({ children }: { children: ReactNode }) => children }));
vi.mock('../hooks/useBenchmarkRegistry', () => ({ useBenchmarkRegistry: () => ({
  projects: [], projectId: null, setProjectId: vi.fn(), loading: false, error: null, load: vi.fn(),
  benchmarks: [{ id: 'benchmark-1', updatedAt: '2026-11-26', referenceFlow: 'reference@1', challengerFlow: 'challenger@1', gateMode: 'AUTOMATIC', basketCaseCount: 0, runCount: 0, completedRunCount: 0, runCaseCount: 0, assistanceRequiredRunCount: 0, latestHealthCheck: null, lastRunStatus: null, hasRunningRun: false }],
}) }));
function Location() { const l = useLocation(); return <output>{l.pathname}</output>; }
afterEach(() => vi.restoreAllMocks());
it('uses the same target for row backgrounds and links without double-opening nested links', () => {
  const open = vi.spyOn(window, 'open').mockReturnValue(null);
  render(<MemoryRouter initialEntries={['/benchmark']}><BenchmarkRegistryPage /><Location /></MemoryRouter>);
  expect(screen.getByRole('link', { name: /BM-BENCHMAR/ })).toHaveAttribute('href', '/benchmark/benchmark-1');
  expect(document.querySelector('a[href="/benchmark/new"]')).toBeInTheDocument();
  const background = screen.getByText('reference@1', { exact: false });
  fireEvent.click(background, { ctrlKey: true });
  expect(open).toHaveBeenCalledTimes(1);
  expect(screen.getByRole('status').textContent).toBe('/benchmark');
  fireEvent(screen.getByRole('link', { name: /BM-BENCHMAR/ }), new MouseEvent('auxclick', { bubbles: true, button: 1 }));
  expect(open).toHaveBeenCalledTimes(1);
  fireEvent.click(background);
  expect(screen.getByRole('status').textContent).toBe('/benchmark/benchmark-1');
});
