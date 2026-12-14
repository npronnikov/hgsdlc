import { cleanup, render, screen } from '@testing-library/react';
import { afterEach, expect, it, vi } from 'vitest';
import { i18n } from '@shared/i18n';
import { WorkerTabs } from './WorkerTabs';

afterEach(cleanup);

it('keeps the Worker Solo tab and shows the occupied ACP slots by consumer', async () => {
  await i18n.changeLanguage('en');
  const solo = { worker_id: 'worker_solo', incarnation_id: 'i1', online: true, state: 'READY' as const };
  render(<WorkerTabs
    selection={{
      workers: [solo], selectedWorker: solo, selectWorker: vi.fn(), workerSelectionRequired: true,
      workerDirectoryLoaded: true, workerDiscoveryFailed: false,
    }}
    acpStatus={{
      live_processes: 2, max_live_processes: 4,
      pool: { occupied: 3, run_slots: 2, assistant_slots: 1, assistant_limit: 2,
        benchmark_slots: 0, benchmark_limit: 1, model_probe_slots: 0 },
    }}
  />);

  expect(screen.getByRole('tab', { name: 'Worker Solo' })).toBeInTheDocument();
  expect(screen.getByText('ACP pool')).toBeInTheDocument();
  expect(screen.getByText('Occupied: 3 of 4')).toBeInTheDocument();
  const slots = screen.getByRole('meter', { name: 'ACP pool' });
  expect(slots.children).toHaveLength(4);
  expect(slots.querySelectorAll('[data-occupied="true"]')).toHaveLength(3);
  expect(screen.getByText('Benchmarks: 0 of 1')).toBeInTheDocument();
});
