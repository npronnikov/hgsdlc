import { fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { MemoryRouter, Route, Routes } from 'react-router-dom';
import type { ReactNode } from 'react';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import i18n from '@shared/i18n/index';
import { getBenchmarkCase, getJudgeLog, retryFinalJudge, type CaseDetail, type Evaluation } from '../api/benchmarkApi';
import { buildBenchmarkChanges } from '@domains/assistant/model/benchmarkLiveState';
import { derivePageContext } from '@domains/assistant/model/pageContext';
import { BenchmarkCasePage } from './BenchmarkCasePage';

vi.mock('@shared/theme/ThemeContext', () => ({ useThemeMode: () => ({ isDark: false }) }));
vi.mock('@shared/ui/MonacoEditor', () => ({
  MonacoEditor: ({ value, options }: { value: string; options: { readOnly?: boolean; ariaLabel?: string } }) =>
    <textarea aria-label={options.ariaLabel} value={value} readOnly={options.readOnly} />,
}));

vi.mock('@app/shell', () => ({ HeaderActionsPortal: ({ children }: { children: ReactNode }) => <>{children}</> }));
vi.mock('../api/benchmarkApi', () => ({
  getBenchmarkCase: vi.fn(), getJudgeLog: vi.fn(), retryFinalJudge: vi.fn(), cancelBenchmarkCase: vi.fn(),
}));

const evaluation: Evaluation = {
  id: 'evaluation-1', caseId: 'case-id', attempt: 1, status: 'VALID', schemaHash: 'schema',
  reference: { completeness: 100, correctness: 100, test_coverage: 60, critical_vulnerabilities: 0, critical_errors: 0 },
  challenger: { completeness: 100, correctness: 100, test_coverage: 60, critical_vulnerabilities: 0, critical_errors: 0,
    verdict: 'PASS', summary: 'The outputs match.', findings: ['The error path is not tested.'] },
  errors: [], createdAt: '2026-11-11T08:00:00Z',
};
const base: CaseDetail = {
  data: { id: 'case-id', ordinal: 1, sourceRunUuid: 'source-run', candidateRunUuid: 'candidate-run',
    sourceRunAvailable: true, candidateRunAvailable: true, featureRequest: 'Fetch DEMO-101 and save the result.',
    status: 'EVALUATED', candidateStatus: 'COMPLETED', candidateNodeId: null, judgeStatus: 'VALID',
    availabilityStatus: 'HEALTHY', healthReason: null, healthCheckedAt: null, errorCode: null, errorMessage: null },
  evidenceManifest: { source_run_uuid: 'source-run' }, processMetrics: null, evidenceRoot: null,
  tokenUsage: { reference: null, challenger: null }, evaluations: [evaluation],
};

async function openCase(detail = base) {
  vi.mocked(getBenchmarkCase).mockResolvedValue(detail);
  render(<MemoryRouter initialEntries={['/benchmark/runs/run-id/cases/case-id']}><Routes>
    <Route path="/benchmark/runs/:runId/cases/:caseId" element={<BenchmarkCasePage />} />
  </Routes></MemoryRouter>);
  await screen.findByRole('heading', { name: i18n.t('benchRebuild.caseView.title', { caseNumber: 1 }) });
  await screen.findByRole('tabpanel', { name: i18n.t('benchRebuild.caseView.comparison') });
}

function cell(region: HTMLElement, name: string) {
  return within(region).getByRole('rowheader', { name }).nextElementSibling;
}

async function selectAttempt(label: string) {
  fireEvent.mouseDown(screen.getByRole('combobox', { name: 'Judge attempt' }));
  fireEvent.click(await screen.findByText(label, { selector: '.ant-select-item-option-content' }));
}

describe('BenchmarkCasePage workbench', () => {
  beforeEach(async () => {
    vi.resetAllMocks();
    await i18n.changeLanguage('en');
    vi.mocked(getJudgeLog).mockImplementation(async (_run, _case, evaluationId, source) => ({
      content: source === 'stdout' ? JSON.stringify({ type: 'agent_message_chunk', data: evaluationId + ' log' }) + '\n' : evaluationId + ' stderr',
      offset: 100, size: 100, running: false,
    }));
  });

  it.each([false, true])('shows an evidence failure and retries preparation using the shared action (legacy=%s)', async (legacy) => {
    await i18n.changeLanguage('ru');
    const detail = structuredClone(base);
    detail.data.status = 'EVIDENCE_FAILED';
    detail.data.judgeStatus = 'NOT_RUN';
    detail.data.availabilityStatus = 'UNAVAILABLE';
    detail.data.errorCode = legacy ? null : 'EVIDENCE_FAILED';
    detail.data.errorMessage = legacy ? null : 'Временная ошибка подготовки';
    detail.data.healthReason = 'Временная ошибка подготовки';
    detail.evaluations = [];
    await openCase(detail);
    // rc-tabs даёт панели aria-labelledby эффектом после первого монтирования: сразу после
    // появления заголовка страницы у панели ещё нет доступного имени
    const comparison = await screen.findByRole('tabpanel', { name: 'Сравнение' });
    const alert = within(comparison).getByRole('alert');
    expect(alert).toHaveTextContent(legacy ? 'Ошибка сбора материалов' : 'EVIDENCE_FAILED');
    expect(screen.getAllByRole('alert')).toHaveLength(1);
    expect(screen.queryByRole('region', { name: 'Эталон' })).not.toBeInTheDocument();
    expect(screen.queryByRole('region', { name: 'Кандидат' })).not.toBeInTheDocument();
    expect(within(comparison).queryByText('Оценка ещё не получена')).not.toBeInTheDocument();
    expect(alert).toHaveTextContent('Временная ошибка подготовки');
    fireEvent.click(screen.getByRole('button', { name: 'Действия' }));
    fireEvent.click(await screen.findByRole('menuitem', { name: 'Повторить оценку' }));
    expect(vi.mocked(retryFinalJudge)).not.toHaveBeenCalled();
    const pending = structuredClone(detail);
    pending.data.status = 'EVIDENCE_PENDING';
    pending.data.errorMessage = null;
    pending.data.healthReason = null;
    vi.mocked(getBenchmarkCase).mockResolvedValue(pending);
    fireEvent.click(within(await screen.findByRole('dialog')).getByRole('button', { name: 'OK' }));
    await waitFor(() => expect(retryFinalJudge).toHaveBeenCalledWith('run-id', 'case-id'));
    expect(retryFinalJudge).toHaveBeenCalledTimes(1);
    await waitFor(() => expect(screen.queryByText('Временная ошибка подготовки')).not.toBeInTheDocument());
    await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument());
    fireEvent.click(screen.getByRole('button', { name: 'Действия' }));
    expect(screen.queryByRole('menuitem', { name: 'Повторить оценку' })).not.toBeInTheDocument();
  });

  it.each(['EVIDENCE_PENDING', 'EVIDENCE_COLLECTING', 'JUDGING'])('hides score columns until the first evaluation is ready (%s)', async (status) => {
    const detail = structuredClone(base);
    detail.data.status = status;
    detail.data.judgeStatus = status === 'JUDGING' ? 'RUNNING' : 'NOT_RUN';
    detail.evaluations = [];
    await openCase(detail);

    expect(within(screen.getByRole('tabpanel', { name: 'Comparison' })).getByText(i18n.t('benchRebuild.noScoresYet'))).toBeInTheDocument();
    expect(screen.queryByRole('region', { name: 'Reference' })).not.toBeInTheDocument();
    expect(screen.queryByRole('region', { name: 'Challenger' })).not.toBeInTheDocument();
  });

  it('shows a current preparation failure instead of an older successful comparison', async () => {
    const detail = structuredClone(base);
    detail.data.status = 'EVIDENCE_FAILED';
    detail.data.errorMessage = 'Evidence is unavailable';
    await openCase(detail);

    expect(within(screen.getByRole('tabpanel', { name: 'Comparison' })).getByRole('alert')).toHaveTextContent('Evidence is unavailable');
    expect(screen.queryByRole('region', { name: 'Reference' })).not.toBeInTheDocument();
    expect(screen.queryByRole('region', { name: 'Challenger' })).not.toBeInTheDocument();
    fireEvent.click(screen.getByRole('tab', { name: 'Judge findings' }));
    expect(within(screen.getByRole('tabpanel', { name: 'Judge findings' })).getByRole('alert')).toHaveTextContent('Evidence is unavailable');
    expect(screen.queryByText('The outputs match.')).not.toBeInTheDocument();
  });

  it('publishes the displayed judge attempt and tab to the assistant', async () => {
    const detail = structuredClone(base);
    detail.evaluations.push({ ...evaluation, id: 'evaluation-2', attempt: 2, status: 'INVALID', challenger: null, errors: ['bad schema'] });
    await openCase(detail);
    const page = derivePageContext('/benchmark/runs/run-id/cases/case-id', '');
    expect(buildBenchmarkChanges(page)[0]?.benchmark?.evaluationId).toBe('evaluation-2');
    await selectAttempt('Attempt 1 · Valid');
    expect(buildBenchmarkChanges(page)[0]?.benchmark?.evaluationId).toBe('evaluation-1');
    fireEvent.click(screen.getByRole('tab', { name: 'Judge log' }));
    expect(buildBenchmarkChanges(page)[0]?.benchmark?.tab).toBe('log');
  });

  it('renders arbitrary additional fields below critical problems without treating false or zero as missing', async () => {
    const detail = structuredClone(base);
    Object.assign(detail.evaluations[0]!.challenger!, {
      ticket_id_matches: true, artifact_file_present: false, risk_total: 0, review_note: 'Needs a fallback.',
      measurements: { timeout: 30, ok: false }, checks: ['normal', 'failure'], missing_value: null,
    });
    await openCase(detail);
    const reference = screen.getByRole('region', { name: 'Reference' });
    const candidate = screen.getByRole('region', { name: 'Challenger' });
    expect(cell(candidate, 'ticket_id_matches')).toHaveTextContent('Yes');
    expect(cell(candidate, 'artifact_file_present')).toHaveTextContent('No');
    expect(cell(candidate, 'risk_total')).toHaveTextContent('0');
    expect(cell(candidate, 'review_note')).toHaveTextContent('Needs a fallback.');
    expect(cell(candidate, 'missing_value')).toHaveTextContent('No data');
    expect(cell(reference, 'ticket_id_matches')).toHaveTextContent('—');
    expect(within(reference).getAllByLabelText('Not applicable to the reference')).toHaveLength(7);
    const table = within(candidate).getByRole('table', { name: 'Critical problems and additional fields' });
    expect(within(table).getAllByRole('rowheader').map((row) => row.textContent)).toEqual([
      'Critical vulnerabilities', 'Critical errors', 'ticket_id_matches', 'artifact_file_present',
      'risk_total', 'review_note', 'measurements', 'checks', 'missing_value',
    ]);
    const structured = cell(candidate, 'measurements')!;
    fireEvent.click(within(structured as HTMLElement).getByText('View value'));
    expect(structured.querySelector('details')).toHaveAttribute('open');
    expect(structured).toHaveTextContent('"timeout": 30');
    expect(structured).toHaveTextContent('"ok": false');
    expect(within(candidate).queryByRole('rowheader', { name: 'summary' })).not.toBeInTheDocument();
    expect(within(candidate).queryByRole('rowheader', { name: 'verdict' })).not.toBeInTheDocument();
  });

  it('keeps context visible across tabs', async () => {
    await openCase();
    expect(screen.getByRole('tab', { name: 'Comparison' })).toHaveAttribute('aria-selected', 'true');
    expect(screen.queryByText('The outputs match.')).not.toBeInTheDocument();
    expect(screen.queryByRole('heading', { name: 'Judge conclusion' })).not.toBeInTheDocument();
    expect(screen.getByRole('heading', { name: 'Case 1' }).closest('header')).not.toContainElement(screen.getByRole('button', { name: 'Actions' }));
    expect(screen.getByRole('complementary', { name: 'Case context' })).toHaveTextContent(base.data.featureRequest);
    fireEvent.click(screen.getByRole('tab', { name: 'Judge findings' }));
    expect(screen.getByRole('tab', { name: 'Judge findings' })).toHaveAttribute('aria-selected', 'true');
    expect(screen.getByText('The error path is not tested.')).toBeInTheDocument();
    expect(screen.getByRole('complementary', { name: 'Case context' })).toBeVisible();
    fireEvent.click(screen.getByRole('tab', { name: 'Comparison' }));
    expect(screen.getByRole('region', { name: 'Challenger' })).toBeInTheDocument();
    expect(screen.getByRole('complementary', { name: 'Case context' })).toBeVisible();
    expect(screen.getByRole('link', { name: 'source-run' })).toHaveAttribute('href', '/run-console?runId=source-run');
    expect(screen.getByRole('link', { name: 'candidate-run' })).toBeInTheDocument();
  });

  it('does not display a stale passing score after a failed reevaluation and isolates logs by selected attempt', async () => {
    const detail = structuredClone(base);
    detail.data.status = 'EVALUATION_FAILED';
    detail.evaluations = [{ ...structuredClone(evaluation), id: 'evaluation-2', attempt: 2, status: 'INVALID',
      errors: ['Invalid Judge JSON'] }, structuredClone(evaluation)];
    await openCase(detail);
    expect(within(screen.getByRole('tabpanel', { name: 'Comparison' })).getByRole('alert')).toHaveTextContent('Invalid Judge JSON');
    expect(screen.queryByRole('region', { name: 'Reference' })).not.toBeInTheDocument();
    expect(screen.queryByRole('region', { name: 'Challenger' })).not.toBeInTheDocument();
    expect(screen.queryByText('The outputs match.')).not.toBeInTheDocument();
    fireEvent.click(screen.getByRole('tab', { name: 'Judge log' }));
    expect(await screen.findByDisplayValue('evaluation-2 log')).toHaveAttribute('readonly');
    await selectAttempt('Attempt 1 · Valid');
    expect(await screen.findByDisplayValue('evaluation-1 log')).toHaveAttribute('readonly');
    expect(screen.queryByDisplayValue('evaluation-2 log')).not.toBeInTheDocument();
    fireEvent.click(screen.getByRole('tab', { name: 'Errors' }));
    expect(await screen.findByDisplayValue('evaluation-1 stderr')).toHaveAttribute('readonly');
    expect(screen.queryByDisplayValue('evaluation-1 log')).not.toBeInTheDocument();
    expect(vi.mocked(getJudgeLog)).toHaveBeenCalledWith('run-id', 'case-id', 'evaluation-1', 'stdout', 0);
    expect(screen.getByText('Viewing attempt 1. The latest attempt is 2.')).toBeInTheDocument();
    fireEvent.click(screen.getByRole('tab', { name: 'Comparison' }));
    expect(within(screen.getByRole('region', { name: 'Challenger' }))
      .getByRole('group', { name: 'Completeness' })).toHaveTextContent('100');
  });

  it('labels the previous comparison while a new attempt is running and opens the current log', async () => {
    const detail = structuredClone(base);
    detail.data.status = 'JUDGING';
    detail.data.judgeStatus = 'RUNNING';
    detail.evaluations.push({ ...structuredClone(evaluation), id: 'evaluation-2', attempt: 2, status: 'RUNNING',
      reference: null, challenger: null });
    await openCase(detail);
    expect(screen.getByText(i18n.t('benchRebuild.previousComparison'))).toBeInTheDocument();
    expect(screen.getByText('Scores from attempt 1.')).toBeInTheDocument();
    expect(within(screen.getByRole('region', { name: 'Challenger' }))
      .getByRole('group', { name: 'Check coverage' })).toHaveTextContent('60');
    fireEvent.click(screen.getByRole('tab', { name: 'Judge log' }));
    expect(await screen.findByDisplayValue('evaluation-2 log')).toHaveAttribute('readonly');
    fireEvent.click(screen.getByRole('tab', { name: 'Comparison' }));
    fireEvent.click(screen.getByRole('tab', { name: 'Judge findings' }));
    expect(screen.queryByText('The outputs match.')).not.toBeInTheDocument();
    await selectAttempt('Attempt 1 · Valid');
    expect(screen.getByText('Viewing attempt 1. The latest attempt is 2.')).toBeInTheDocument();
    expect(screen.getByText('The error path is not tested.')).toBeInTheDocument();
  });

  it('shows assistance without empty score columns or linking an unavailable source', async () => {
    const detail = structuredClone(base);
    detail.data.status = 'ASSISTANCE_REQUIRED';
    detail.data.candidateStatus = 'WAITING_GATE';
    detail.data.sourceRunAvailable = false;
    detail.evaluations = [];
    await openCase(detail);
    expect(screen.queryByRole('link', { name: 'source-run' })).not.toBeInTheDocument();
    expect(screen.getByRole('link', { name: i18n.t('benchRebuild.openGate') })).toHaveAttribute('href', '/run-console?runId=candidate-run');
    fireEvent.click(screen.getByRole('button', { name: 'Actions' }));
    expect(await screen.findByRole('menuitem', { name: i18n.t('benchRebuild.cancelCase') })).toBeInTheDocument();
    expect(screen.queryByRole('menuitem', { name: i18n.t('benchRebuild.retryJudge') })).not.toBeInTheDocument();
    for (const side of ['Reference', 'Challenger']) {
      expect(screen.queryByRole('region', { name: side })).not.toBeInTheDocument();
    }
  });

  it('uses the agreed Russian coverage label and presents a FAIL verdict', async () => {
    await i18n.changeLanguage('ru');
    const detail = structuredClone(base);
    detail.evaluations[0]!.challenger!.verdict = 'FAIL';
    await openCase(detail);
    expect(screen.getAllByRole('group', { name: 'Покрытие проверками' })).toHaveLength(2);
    expect(screen.queryByText('Сценарии')).not.toBeInTheDocument();
    const candidate = screen.getByRole('region', { name: 'Кандидат' });
    expect(within(candidate).getByText('Не пройдено')).toBeInTheDocument();
    expect(screen.getByRole('region', { name: 'Эталон' })).not.toHaveTextContent('Не пройдено');
    await waitFor(() => expect(getBenchmarkCase).toHaveBeenCalledWith('run-id', 'case-id', expect.any(AbortSignal)));
  });
});
