import { fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { MemoryRouter, Route, Routes } from 'react-router-dom';
import type { ReactNode } from 'react';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import i18n from '@shared/i18n/index';
import { deleteBenchmarkRun, getBenchmarkCase, getBenchmarkReport, getJudgeLog, retryFinalJudge, type Report } from '../api/benchmarkApi';
import { BenchmarkRunPage } from './BenchmarkRunPage';
import { BenchmarkCasePage } from './BenchmarkCasePage';

vi.mock('@shared/theme/ThemeContext', () => ({ useThemeMode: () => ({ isDark: false }) }));
vi.mock('@shared/ui/MonacoEditor', () => ({
  MonacoEditor: ({ value, options }: { value: string; options: { readOnly?: boolean; ariaLabel?: string } }) =>
    <textarea aria-label={options.ariaLabel} value={value} readOnly={options.readOnly} />,
}));

vi.mock('@app/shell', () => ({ HeaderActionsPortal: ({ children }: { children: ReactNode }) => <>{children}</> }));
vi.mock('../api/benchmarkApi', () => ({
  getBenchmarkReport: vi.fn(), getBenchmarkCase: vi.fn(), getJudgeLog: vi.fn(), recordDecision: vi.fn(),
  retryFinalJudge: vi.fn(), cancelBenchmarkCase: vi.fn(),
  deleteBenchmarkRun: vi.fn(),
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

  it.each(['CANCELLED', 'COMPLETED'])('shows the archive cause after %s', async (status) => {
    await i18n.changeLanguage('en');
    const finished = structuredClone(report);
    finished.run.status = status;
    Object.assign(finished.run.cases[0]!, {
      status: 'CANCELLED', candidateStatus: null, candidateNodeId: null,
      errorCode: 'PROJECT_ARCHIVED', errorMessage: 'persisted archive cause',
    });
    vi.mocked(getBenchmarkReport).mockResolvedValue(finished);
    render(<MemoryRouter initialEntries={[`/benchmark/runs/${runId}`]}><Routes>
      <Route path="/benchmark/runs/:runId" element={<BenchmarkRunPage />} />
    </Routes></MemoryRouter>);

    expect(await screen.findByRole('alert')).toHaveTextContent(
      'Cases without a candidate Run were cancelled because the project was archived.',
    );
    expect(screen.getByRole('cell', { name: 'Project was archived' })).toBeInTheDocument();
  });

  it('deletes a completed run and returns to its benchmark', async () => {
    await i18n.changeLanguage('en');
    vi.mocked(deleteBenchmarkRun).mockReset().mockResolvedValue(undefined);
    vi.mocked(getBenchmarkReport).mockResolvedValue({ ...report, run: { ...report.run, status: 'COMPLETED' } });
    render(<MemoryRouter initialEntries={[`/benchmark/runs/${runId}`]}><Routes>
      <Route path="/benchmark/runs/:runId" element={<BenchmarkRunPage />} />
      <Route path="/benchmark/:benchmarkId" element={<div>Benchmark details</div>} />
    </Routes></MemoryRouter>);

    fireEvent.click(await screen.findByRole('button', { name: 'Actions' }));
    fireEvent.click(await screen.findByRole('menuitem', { name: 'Delete run' }));
    fireEvent.click(within(screen.getByRole('dialog')).getByRole('button', { name: 'Delete run' }));

    await waitFor(() => expect(deleteBenchmarkRun).toHaveBeenCalledWith(runId));
    expect(await screen.findByText('Benchmark details')).toBeInTheDocument();
  });

  it.each([
    ['en', 'Different Flows', 'Automatic', 'Gate mode', 'Judge'],
    ['ru', 'Разные сценарии', 'Автоматически', 'Режим согласования', 'Судья'],
  ])('shows live progress in %s without inventing a Judge score', async (locale, comparison, gate, gateLabel, judgeLabel) => {
    await i18n.changeLanguage(locale);
    render(<MemoryRouter initialEntries={[`/benchmark/runs/${runId}`]}><Routes>
      <Route path="/benchmark/runs/:runId" element={<BenchmarkRunPage />} />
    </Routes></MemoryRouter>);

    expect(await screen.findByText('implement')).toBeInTheDocument();
    const actionsButton = screen.getByRole('button', { name: i18n.t('common.actions') });
    expect(actionsButton.querySelector('.anticon-holder')).toBeInTheDocument();
    fireEvent.click(actionsButton);
    const callsBeforeRefresh = vi.mocked(getBenchmarkReport).mock.calls.length;
    fireEvent.click(await screen.findByRole('menuitem', { name: i18n.t('benchRebuild.refresh') }));
    await waitFor(() => expect(vi.mocked(getBenchmarkReport)).toHaveBeenCalledTimes(callsBeforeRefresh + 1));
    expect(screen.queryByText(i18n.t('benchRebuild.frozenConfig'))).not.toBeInTheDocument();
    expect(screen.queryByText(`reference@1 → challenger@2 · ${comparison} · ${gate}`)).not.toBeInTheDocument();
    expect(screen.getByText('implement')).toBeInTheDocument();
    expect(screen.getAllByText(judgeLabel).length).toBeGreaterThan(0);
    fireEvent.click(screen.getByRole('tab', { name: i18n.t('benchRebuild.overall') }));
    expect(document.querySelector('.bm-results-card table')).toBeNull();
    expect(screen.queryByText('Stage Judges')).toBeNull();
    fireEvent.click(screen.getByRole('button', { name: /^3 / }));
    expect(screen.getByText(gate)).toBeInTheDocument();
    expect(screen.getByText(gateLabel)).toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: /^1 / }));
    expect(screen.getByText(comparison)).toBeInTheDocument();
    expect(vi.mocked(getBenchmarkReport)).toHaveBeenCalledWith(runId, expect.any(AbortSignal));
  });

  it.each([false, true])('shows evidence errors in the same case table column (legacy=%s)', async (legacy) => {
    await i18n.changeLanguage('ru');
    const failed = structuredClone(report);
    failed.run.cases[0]!.status = 'EVIDENCE_FAILED';
    failed.run.cases[0]!.errorMessage = legacy ? null : 'Временная ошибка подготовки';
    failed.run.cases[0]!.healthReason = legacy ? 'Временная ошибка подготовки' : null;
    vi.mocked(getBenchmarkReport).mockResolvedValue(failed);
    render(<MemoryRouter initialEntries={[`/benchmark/runs/${runId}`]}><Routes>
      <Route path="/benchmark/runs/:runId" element={<BenchmarkRunPage />} />
    </Routes></MemoryRouter>);

    expect(await screen.findByRole('cell', { name: 'Временная ошибка подготовки' })).toBeInTheDocument();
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

    expect(await screen.findByText('implement')).toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: /Flow 1 vs Flow 2/ }));
    expect(screen.getByText('env.ticket_number')).toBeInTheDocument();
    expect(screen.getByText('api')).toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: /Basket and cases/ }));
    expect(screen.getByText('Fix access control')).toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: /Gates/ }));
    expect(screen.getByText('adapter-a')).toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: '4 Judge' }));
    expect(screen.getByText('Judge X')).toBeInTheDocument();
    expect(screen.getByText('Check tickets')).toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: /Review/ }));
    expect(screen.getAllByText('basket-1').length).toBeGreaterThan(0);
    fireEvent.click(screen.getByRole('button', { name: /Results/ }));
    expect(screen.getByText('implement')).toBeInTheDocument();
    expect(screen.queryByRole('textbox')).not.toBeInTheDocument();
  });

  it('shows a localized danger recommendation when a legacy winner failed the Judge verdict', async () => {
    await i18n.changeLanguage('ru');
    const completed = structuredClone(report);
    completed.run.status = 'COMPLETED';
    completed.run.cases[0]!.status = 'EVALUATED';
    completed.summary = { total_cases: 1, comparable_cases: 1, coverage: 1, schema_hash: 'schema',
      evaluation_ids: ['evaluation-1'], excluded_cases: [],
      reference: { completeness: 90, correctness: 90, test_coverage: 90, critical_vulnerabilities: 0,
        critical_errors: 0 },
      challenger: { completeness: 100, correctness: 100, test_coverage: 100, critical_vulnerabilities: 0,
        critical_errors: 0, pass: 0, fail: 1 } };
    completed.recommendation = { id: 'recommendation-1', snapshotId: 'snapshot-1', flow: 'challenger@2',
      reason: 'Challenger leads on valid comparable Final Judge results', createdAt: '2026-11-09T09:30:00Z' };
    vi.mocked(getBenchmarkReport).mockResolvedValue(completed);
    const { container } = render(<MemoryRouter initialEntries={[`/benchmark/runs/${runId}`]}><Routes>
      <Route path="/benchmark/runs/:runId" element={<BenchmarkRunPage />} />
    </Routes></MemoryRouter>);

    expect(await screen.findByText('Кандидат не рекомендован')).toBeInTheDocument();
    expect(container.querySelector('.bm-recommendation--danger')).toHaveTextContent('не прошёл 1 из 1');
    expect(screen.queryByText(/Challenger leads on valid comparable/)).not.toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: 'Действия' }));
    expect(await screen.findByRole('menuitem', { name: 'Решение пользователя' })).toBeInTheDocument();
  });

  it('shows a localized passing recommendation and allows recording the decision', async () => {
    await i18n.changeLanguage('ru');
    const completed = structuredClone(report);
    completed.run.status = 'COMPLETED';
    completed.run.cases[0]!.status = 'EVALUATED';
    completed.summary = { total_cases: 1, comparable_cases: 1, coverage: 1, schema_hash: 'schema',
      evaluation_ids: ['evaluation-1'], excluded_cases: [],
      reference: { completeness: 90, correctness: 90, test_coverage: 90, critical_vulnerabilities: 0,
        critical_errors: 0 },
      challenger: { completeness: 95, correctness: 95, test_coverage: 95, critical_vulnerabilities: 0,
        critical_errors: 0, pass: 1, fail: 0 } };
    completed.evaluations = [{ id: 'evaluation-1', caseId: completed.run.cases[0]!.id, attempt: 1,
      status: 'VALID', schemaHash: 'schema', createdAt: '2026-11-09T09:30:00Z', errors: [],
      reference: { completeness: 90, correctness: 90, test_coverage: 90, critical_vulnerabilities: 0,
        critical_errors: 0 },
      challenger: { completeness: 95, correctness: 95, test_coverage: 95, critical_vulnerabilities: 0,
        critical_errors: 0, verdict: 'PASS', summary: '', findings: [] } }];
    completed.recommendation = { id: 'recommendation-1', snapshotId: 'snapshot-1', flow: 'challenger@2',
      reason: 'Challenger leads on valid comparable Final Judge results', createdAt: '2026-11-09T09:30:00Z' };
    vi.mocked(getBenchmarkReport).mockResolvedValue(completed);
    const { container } = render(<MemoryRouter initialEntries={[`/benchmark/runs/${runId}`]}><Routes>
      <Route path="/benchmark/runs/:runId" element={<BenchmarkRunPage />} />
    </Routes></MemoryRouter>);

    expect(await screen.findByText('Рекомендовать кандидата')).toBeInTheDocument();
    expect(container.querySelector('.bm-recommendation--success')).toHaveTextContent('прошёл все кейсы');
    expect(screen.getByText('Принятый эталон')).toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: 'Действия' }));
    fireEvent.click(await screen.findByRole('menuitem', { name: 'Решение пользователя' }));
    expect(screen.getByRole('dialog')).toBeInTheDocument();
  });

  it('does not request a user decision without comparable results', async () => {
    await i18n.changeLanguage('ru');
    const completed = structuredClone(report);
    completed.run.status = 'COMPLETED';
    completed.summary = { total_cases: 1, comparable_cases: 0, coverage: 0, schema_hash: 'schema',
      evaluation_ids: [], excluded_cases: [],
      reference: { completeness: null, correctness: null, test_coverage: null, critical_vulnerabilities: null,
        critical_errors: null },
      challenger: { completeness: null, correctness: null, test_coverage: null, critical_vulnerabilities: null,
        critical_errors: null, pass: 0, fail: 0 } };
    vi.mocked(getBenchmarkReport).mockResolvedValue(completed);
    render(<MemoryRouter initialEntries={[`/benchmark/runs/${runId}`]}><Routes>
      <Route path="/benchmark/runs/:runId" element={<BenchmarkRunPage />} />
    </Routes></MemoryRouter>);

    expect(await screen.findByText('Недостаточно данных')).toBeInTheDocument();
    expect(screen.queryByText('Ожидается решение пользователя')).not.toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Решение пользователя' })).not.toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: 'Действия' }));
    expect(screen.queryByRole('menuitem', { name: 'Решение пользователя' })).not.toBeInTheDocument();
  });

  it('opens a case page with the saved Judge attempt log and rerun action', async () => {
    await i18n.changeLanguage('en');
    const completed = structuredClone(report);
    completed.run.status = 'COMPLETED';
    completed.run.cases[0]!.status = 'EVALUATED';
    completed.run.cases[0]!.judgeStatus = 'VALID';
    completed.run.cases[0]!.candidateRunUuid = '00000000-0000-4000-8000-000000000007';
    completed.run.cases[0]!.candidateRunAvailable = true;
    const evaluation = {
      id: '00000000-0000-4000-8000-000000000006', caseId: completed.run.cases[0]!.id,
      attempt: 1, status: 'VALID', schemaHash: 'hash',
      reference: { completeness: 70, correctness: 75, test_coverage: 30, critical_vulnerabilities: 0, critical_errors: 0 },
      challenger: { completeness: 70, correctness: 75, test_coverage: 30, critical_vulnerabilities: 0,
        critical_errors: 0, verdict: 'PASS' as const, summary: 'Same result', findings: [] },
      errors: [], createdAt: '2026-11-09T09:20:00Z',
    };
    completed.evaluations = [evaluation];
    vi.mocked(getBenchmarkReport).mockResolvedValue(completed);
    vi.mocked(getBenchmarkCase).mockResolvedValue({ data: completed.run.cases[0]!,
      evidenceManifest: { source_run_uuid: 'source-id' },
      processMetrics: { reference: { node_executions: 2, gate_instances: 1, rework_events: 0, takeover_events: 0 },
        challenger: { node_executions: 3, gate_instances: 2, rework_events: 1, takeover_events: 0 } },
      tokenUsage: {
        reference: { known: true, missing_node_executions: 0, total_tokens: 1234, input_tokens: 900,
          output_tokens: 334, cached_input_tokens: 100, cache_creation_input_tokens: 0,
          cache_read_input_tokens: 100, reasoning_output_tokens: 40 },
        challenger: { known: true, missing_node_executions: 1, total_tokens: 5678, input_tokens: 4000,
          output_tokens: 1678, cached_input_tokens: 300, cache_creation_input_tokens: 50,
          cache_read_input_tokens: 250, reasoning_output_tokens: 200 },
      },
      evidenceRoot: null, evaluations: [evaluation] });
    vi.mocked(getJudgeLog).mockImplementation(async (_id, _caseId, _evaluationId, source) => ({
      content: source === 'stdout' ? '{"type":"agent_thought_chunk","data":"Checking rationale. "}\n{"type":"tool_call","data":{"title":"Checking files","status":"running"}}\n' : '',
      offset: source === 'stdout' ? 137 : 0, size: source === 'stdout' ? 137 : 0, running: false,
    }));
    render(<MemoryRouter initialEntries={[`/benchmark/runs/${runId}/cases/${evaluation.caseId}`]}><Routes>
      <Route path="/benchmark/runs/:runId/cases/:caseId" element={<BenchmarkCasePage />} />
    </Routes></MemoryRouter>);

    expect(screen.queryByRole('link', { name: 'Back to benchmark run' })).not.toBeInTheDocument();
    expect(await screen.findByRole('heading', { name: 'Case 1' })).toBeInTheDocument();
    expect(screen.queryByText('Same result')).not.toBeInTheDocument();
    const reference = screen.getByRole('region', { name: 'Reference' });
    const candidate = screen.getByRole('region', { name: 'Challenger' });
    for (const column of [reference, candidate]) {
      expect(within(column).getByRole('group', { name: 'Completeness' })).toHaveTextContent('70');
      expect(within(column).getByRole('group', { name: 'Check coverage' })).toHaveTextContent('30');
    }
    const sourceLink = screen.getByRole('link', { name: '00000000-0000-4000-8000-000000000004' });
    expect(sourceLink.closest('aside')).toHaveAccessibleName('Case context');
    const fieldValue = (column: HTMLElement, label: string) => within(column).getByRole('rowheader', { name: label }).nextElementSibling;
    expect(fieldValue(reference, 'Rework events')).toHaveTextContent('0');
    expect(fieldValue(candidate, 'Rework events')).toHaveTextContent('1');
    expect(fieldValue(reference, 'Human takeovers')).toHaveTextContent('0');
    expect(fieldValue(candidate, 'Human takeovers')).toHaveTextContent('0');
    expect(fieldValue(reference, 'Total tokens')).toHaveTextContent('1,234');
    expect(fieldValue(candidate, 'Total tokens')).toHaveTextContent(/5,678\s*partial/);
    expect(fieldValue(candidate, 'Total tokens')).not.toHaveTextContent('%');
    expect(fieldValue(reference, 'Gate instances')).toHaveTextContent('1');
    expect(fieldValue(candidate, 'Gate instances')).toHaveTextContent('2');
    expect(reference).not.toHaveTextContent('Node executions');
    expect(reference).not.toHaveTextContent('Current node');
    expect(screen.queryByRole('heading', { name: 'Process metrics' })).not.toBeInTheDocument();
    expect(screen.queryByText('Tokens · input')).not.toBeInTheDocument();
    expect(screen.getByRole('link', { name: '00000000-0000-4000-8000-000000000007' })).toBeInTheDocument();
    fireEvent.click(screen.getByRole('tab', { name: 'Judge findings' }));
    expect(screen.getByRole('heading', { name: 'Candidate verdict' })).toBeInTheDocument();
    expect(screen.getByRole('tab', { name: 'Judge findings' })).toHaveAttribute('aria-selected', 'true');
    expect(screen.queryByText('source-id')).not.toBeInTheDocument();
    fireEvent.click(screen.getByRole('tab', { name: 'Evidence' }));
    expect(screen.getByText(/source-id/)).toBeInTheDocument();
    expect(screen.queryByRole('dialog')).not.toBeInTheDocument();
    fireEvent.click(screen.getByRole('tab', { name: 'Judge log' }));
    expect(await screen.findByDisplayValue(/Checking rationale/)).toHaveAttribute('readonly');
    expect(screen.getByRole('textbox', { name: 'Output' })).toHaveValue('Checking rationale. \n[tool] Checking files — running');
    expect(vi.mocked(getJudgeLog)).toHaveBeenCalledWith(runId, evaluation.caseId, evaluation.id, 'stdout', 0);
    fireEvent.click(screen.getByRole('button', { name: 'Actions' }));
    fireEvent.click(await screen.findByRole('menuitem', { name: i18n.t('benchRebuild.retryJudge') }));
    fireEvent.click(await screen.findByRole('button', { name: 'OK' }));
    await waitFor(() => expect(vi.mocked(retryFinalJudge)).toHaveBeenCalledWith(runId, evaluation.caseId));
  });
});
