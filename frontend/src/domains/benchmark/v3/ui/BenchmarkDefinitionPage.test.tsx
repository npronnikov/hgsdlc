import { fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { MemoryRouter, Route, Routes } from 'react-router-dom';
import type { ReactNode } from 'react';
import { beforeEach, expect, it, vi } from 'vitest';
import i18n from '@shared/i18n/index';
import { deleteBenchmark, deleteBenchmarkRun, getBenchmark, launchBenchmark, type BenchmarkDefinition, type BenchmarkRun } from '../api/benchmarkApi';
import { BenchmarkDefinitionPage } from './BenchmarkDefinitionPage';

vi.mock('@app/shell', () => ({ HeaderActionsPortal: ({ children }: { children: ReactNode }) => <>{children}</> }));
vi.mock('../api/benchmarkApi', () => ({ getBenchmark: vi.fn(), launchBenchmark: vi.fn(),
  deleteBenchmark: vi.fn(), deleteBenchmarkRun: vi.fn() }));

const benchmark: BenchmarkDefinition = {
  id: 'benchmark-id', projectId: 'project-id', resourceVersion: 3, envKeys: [],
  createdAt: '2026-11-09T09:00:00Z', updatedAt: '2026-11-09T09:00:00Z', runs: [],
  basket: { id: 'basket-id', projectId: 'project-id', referenceFlow: 'reference@1',
    aliases: ['code'], resourceVersion: 2, cases: [{ id: 'case-id', sourceRunId: 'source-id',
      featureRequest: 'Feature', healthStatus: 'HEALTHY', healthReason: null,
      checkedAt: '2026-11-09T09:00:00Z' }] },
  config: { basketId: 'basket-id', challengerFlow: 'challenger@1', gateMode: 'AUTOMATIC',
    judgeName: 'Judge', judgeModel: 'model', language: 'en', additionalInstruction: '',
    skills: [], subagents: [], env: {}, externalGateBindings: {} },
};

beforeEach(async () => {
  await i18n.changeLanguage('en');
  vi.mocked(getBenchmark).mockReset().mockResolvedValue(benchmark);
  vi.mocked(launchBenchmark).mockReset().mockResolvedValue({ id: 'run-id' } as BenchmarkRun);
  vi.mocked(deleteBenchmark).mockReset().mockResolvedValue(undefined);
  vi.mocked(deleteBenchmarkRun).mockReset().mockResolvedValue(undefined);
});

it('deletes the benchmark after confirmation and returns to the registry', async () => {
  render(<MemoryRouter initialEntries={['/benchmark/benchmark-id']}><Routes>
    <Route path="/benchmark/:benchmarkId" element={<BenchmarkDefinitionPage />} />
    <Route path="/benchmark" element={<div>Registry</div>} />
  </Routes></MemoryRouter>);

  expect(await screen.findByText('Benchmark BM-BENCHMAR')).toBeInTheDocument();
  fireEvent.click(screen.getByRole('button', { name: 'Actions' }));
  fireEvent.click(await screen.findByRole('menuitem', { name: 'Delete benchmark' }));
  expect(screen.getByText(/basket and source\/candidate workflow runs will remain/i)).toBeInTheDocument();
  fireEvent.click(within(screen.getByRole('dialog')).getByRole('button', { name: 'Delete benchmark' }));

  await waitFor(() => expect(deleteBenchmark).toHaveBeenCalledWith('benchmark-id'));
  expect(await screen.findByText('Registry')).toBeInTheDocument();
});

it('deletes one completed run and reloads the benchmark', async () => {
  const run = { id: 'run-id', status: 'COMPLETED', cases: [] } as unknown as BenchmarkRun;
  vi.mocked(getBenchmark).mockResolvedValueOnce({ ...benchmark, runs: [run] }).mockResolvedValueOnce(benchmark);
  render(<MemoryRouter initialEntries={['/benchmark/benchmark-id']}><Routes>
    <Route path="/benchmark/:benchmarkId" element={<BenchmarkDefinitionPage />} />
  </Routes></MemoryRouter>);

  expect(await screen.findByText('BM-RUN-ID')).toBeInTheDocument();
  fireEvent.click(screen.getByRole('button', { name: 'Delete run' }));
  fireEvent.click(within(screen.getByRole('dialog')).getByRole('button', { name: 'Delete run' }));

  await waitFor(() => expect(deleteBenchmarkRun).toHaveBeenCalledWith('run-id'));
  expect(await screen.findByText('No runs yet')).toBeInTheDocument();
});

it('groups configuration and cases above runs, and launches from the actions menu', async () => {
  const { container } = render(<MemoryRouter initialEntries={['/benchmark/benchmark-id']}><Routes>
    <Route path="/benchmark/:benchmarkId" element={<BenchmarkDefinitionPage />} />
    <Route path="/benchmark/runs/:runId" element={<div>Run details</div>} />
  </Routes></MemoryRouter>);

  expect(await screen.findByText('Benchmark BM-BENCHMAR')).toBeInTheDocument();
  expect(Array.from(container.querySelectorAll('.bm-definition-grid > .ant-card .ant-card-head-title'))
    .map((heading) => heading.textContent)).toEqual(['Benchmark BM-BENCHMAR', 'Basket and cases']);
  expect(container.querySelectorAll('.bm-definition-grid > .ant-card')).toHaveLength(2);
  expect(screen.getByRole('button', { name: 'Actions' }).querySelector('.anticon-holder')).toBeInTheDocument();
  fireEvent.click(screen.getByRole('button', { name: 'Actions' }));
  expect(await screen.findByRole('menuitem', { name: 'Edit settings' })).toBeInTheDocument();
  fireEvent.click(await screen.findByRole('menuitem', { name: 'Launch' }));
  await waitFor(() => expect(launchBenchmark).toHaveBeenCalledWith('benchmark-id', 3, 2));
  expect(await screen.findByText('Run details')).toBeInTheDocument();
});
