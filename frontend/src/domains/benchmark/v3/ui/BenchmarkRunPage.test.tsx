import { fireEvent, render, screen } from '@testing-library/react';
import { MemoryRouter, Route, Routes } from 'react-router-dom';
import type { ReactNode } from 'react';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import i18n from '@shared/i18n/index';
import { getBenchmarkCase, getBenchmarkReport, getJudgeLog, type Report } from '../api/benchmarkApi';
import { BenchmarkRunPage } from './BenchmarkRunPage';

vi.mock('@app/shell', () => ({ HeaderActionsPortal: ({ children }: { children: ReactNode }) => <>{children}</> }));
vi.mock('../api/benchmarkApi', () => ({
  getBenchmarkReport: vi.fn(), getBenchmarkCase: vi.fn(), getJudgeLog: vi.fn(), recordDecision: vi.fn(),
  retryFinalJudge: vi.fn(), cancelBenchmarkCase: vi.fn(),
}));

const runId = '12345678-0000-4000-8000-000000000001';
const report: Report = {
  run: {
    id: runId, benchmarkId: '00000000-0000-4000-8000-000000000005', benchmarkVersion: 0,
    projectId: '00000000-0000-4000-8000-000000000002', basketId: null,
    referenceFlow: 'reference@1', challengerFlow: 'challenger@2', comparisonMode: 'OTHER_FLOW',
    gateMode: 'AUTOMATIC', status: 'RUNNING', configHash: 'hash',
    createdAt: '2026-11-09T09:00:00Z', startedAt: '2026-11-09T09:01:00Z', finishedAt: null,
    resourceVersion: 1,
    env: {},
    envKeys: [],
    repositoryAliases: [],
    externalGateBindings: {},
    cases: [{ id: '00000000-0000-4000-8000-000000000003', ordinal: 1,
      sourceRunUuid: '00000000-0000-4000-8000-000000000004', candidateRunUuid: null,
      sourceRunAvailable: true, candidateRunAvailable: false,
      featureRequest: 'Fix access control', status: 'RUNNING', candidateStatus: 'RUNNING',
      candidateNodeId: 'implement',
      judgeStatus: null, availabilityStatus: 'HEALTHY', healthReason: null,
      healthCheckedAt: '2026-11-09T09:01:00Z', errorCode: null, errorMessage: null }],
  },
  summary: null, recommendation: null, decisions: [], evaluations: [], judge: null,
};

describe('BenchmarkRunPage', () => {
  beforeEach(() => { vi.mocked(getBenchmarkReport).mockResolvedValue(report); });

  it.each([
    ['en', 'Different Flows', 'Automatic', 'Gate mode', 'Final Judge'],
    ['ru', 'Разные сценарии', 'Автоматически', 'Режим согласования', 'Итоговый судья'],
  ])('shows live progress in %s without inventing a Judge score', async (locale, comparison, gate, gateLabel, judgeLabel) => {
    await i18n.changeLanguage(locale);
    render(<MemoryRouter initialEntries={[`/benchmark/runs/${runId}`]}><Routes>
      <Route path="/benchmark/runs/:runId" element={<BenchmarkRunPage />} />
    </Routes></MemoryRouter>);

    expect(await screen.findByText('0 / 1')).toBeInTheDocument();
    expect(screen.queryByText(`reference@1 → challenger@2 · ${comparison} · ${gate}`)).not.toBeInTheDocument();
    expect(screen.getAllByText(comparison).length).toBeGreaterThan(0);
    expect(screen.getAllByText(gate).length).toBeGreaterThan(0);
    expect(screen.getByText('0 / 1')).toBeInTheDocument();
    expect(screen.getByText('implement')).toBeInTheDocument();
    expect(screen.getByText(gateLabel)).toBeInTheDocument();
    expect(screen.getAllByText(judgeLabel).length).toBeGreaterThan(0);
    expect(document.querySelector('.bm-results-card table')).toBeNull();
    expect(screen.queryByText('Stage Judges')).toBeNull();
    expect(vi.mocked(getBenchmarkReport)).toHaveBeenCalledWith(runId);
  });

  it('shows a candidate failure on the benchmark page', async () => {
    await i18n.changeLanguage('en');
    const failed = structuredClone(report);
    failed.run.cases[0]!.candidateStatus = 'FAILED';
    failed.run.cases[0]!.errorMessage = 'Missing env variables: ticket_number';
    vi.mocked(getBenchmarkReport).mockResolvedValue(failed);
    render(<MemoryRouter initialEntries={[`/benchmark/runs/${runId}`]}><Routes>
      <Route path="/benchmark/runs/:runId" element={<BenchmarkRunPage />} />
    </Routes></MemoryRouter>);

    expect(await screen.findByText('Missing env variables: ticket_number')).toBeInTheDocument();
  });

  it('opens every saved stage read-only on a completed benchmark', async () => {
    await i18n.changeLanguage('en');
    const completed = structuredClone(report);
    completed.run.status = 'COMPLETED';
    completed.run.basketId = 'basket-1';
    completed.run.finishedAt = '2026-11-09T09:30:00Z';
    completed.run.repositoryAliases = ['api'];
    completed.run.envKeys = ['ticket_number'];
    completed.run.externalGateBindings = { approval: 'adapter-a' };
    completed.judge = { name: 'Judge X', model: 'model-x', instruction: 'Full judge instruction',
      additionalInstruction: 'Check tickets', skills: ['review@1'], subagents: ['security@1'],
      schemaJson: '{}', additionalSchemaJson: '', schemaHash: 'schema-hash' };
    vi.mocked(getBenchmarkReport).mockResolvedValue(completed);
    render(<MemoryRouter initialEntries={[`/benchmark/runs/${runId}`]}><Routes>
      <Route path="/benchmark/runs/:runId" element={<BenchmarkRunPage />} />
    </Routes></MemoryRouter>);

    expect(await screen.findByText('0 / 1')).toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: /Flow 1 vs Flow 2/ }));
    expect(screen.getByText('env.ticket_number')).toBeInTheDocument();
    expect(screen.getByText('api')).toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: /Basket and cases/ }));
    expect(screen.getByText('Fix access control')).toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: /Gates/ }));
    expect(screen.getByText('adapter-a')).toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: /Final Judge/ }));
    expect(screen.getByText('Judge X')).toBeInTheDocument();
    expect(screen.getByText('Check tickets')).toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: /Review/ }));
    expect(screen.getAllByText('basket-1').length).toBeGreaterThan(0);
    fireEvent.click(screen.getByRole('button', { name: /Results/ }));
    expect(screen.getByText('0 / 1')).toBeInTheDocument();
    expect(screen.queryByRole('textbox')).not.toBeInTheDocument();
  });

  it('shows a saved Judge attempt log and offers a rerun for a valid verdict', async () => {
    await i18n.changeLanguage('en');
    const completed = structuredClone(report);
    completed.run.status = 'COMPLETED';
    completed.run.cases[0]!.status = 'EVALUATED';
    completed.run.cases[0]!.judgeStatus = 'VALID';
    const evaluation = {
      id: '00000000-0000-4000-8000-000000000006', caseId: completed.run.cases[0]!.id,
      attempt: 1, status: 'VALID', schemaHash: 'hash', reference: null, challenger: null,
      errors: [], createdAt: '2026-11-09T09:20:00Z',
    };
    completed.evaluations = [evaluation];
    vi.mocked(getBenchmarkReport).mockResolvedValue(completed);
    vi.mocked(getBenchmarkCase).mockResolvedValue({ data: completed.run.cases[0]!, evidenceManifest: null,
      processMetrics: null, evidenceRoot: null, evaluations: [evaluation] });
    vi.mocked(getJudgeLog).mockImplementation(async (_id, _caseId, _evaluationId, source) => ({
      content: source === 'stdout' ? '{"type":"tool_call","data":{"title":"Checking files","status":"running"}}\n' : '',
      offset: source === 'stdout' ? 78 : 0, size: source === 'stdout' ? 78 : 0, running: false,
    }));
    render(<MemoryRouter initialEntries={[`/benchmark/runs/${runId}`]}><Routes>
      <Route path="/benchmark/runs/:runId" element={<BenchmarkRunPage />} />
    </Routes></MemoryRouter>);

    fireEvent.click(await screen.findByRole('button', { name: '00000000' }));
    expect(await screen.findByRole('button', { name: 'Retry Final Judge' })).toBeInTheDocument();
    fireEvent.click(screen.getByText('Judge log'));
    expect(await screen.findByText(/Checking files — running/)).toBeInTheDocument();
    expect(vi.mocked(getJudgeLog)).toHaveBeenCalledWith(runId, evaluation.caseId, evaluation.id, 'stdout', 0);
  });
});
