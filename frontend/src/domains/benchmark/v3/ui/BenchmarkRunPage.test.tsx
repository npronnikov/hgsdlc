import { render, screen } from '@testing-library/react';
import { MemoryRouter, Route, Routes } from 'react-router-dom';
import type { ReactNode } from 'react';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import i18n from '@shared/i18n/index';
import { getBenchmarkReport, type Report } from '../api/benchmarkApi';
import { BenchmarkRunPage } from './BenchmarkRunPage';

vi.mock('@app/shell', () => ({ HeaderActionsPortal: ({ children }: { children: ReactNode }) => <>{children}</> }));
vi.mock('../api/benchmarkApi', () => ({
  getBenchmarkReport: vi.fn(), getBenchmarkCase: vi.fn(), recordDecision: vi.fn(),
  retryFinalJudge: vi.fn(), startBenchmarkRun: vi.fn(), cancelBenchmarkCase: vi.fn(),
}));

const runId = '12345678-0000-4000-8000-000000000001';
const report: Report = {
  run: {
    id: runId, projectId: '00000000-0000-4000-8000-000000000002', basketId: null,
    referenceFlow: 'reference@1', challengerFlow: 'challenger@2', comparisonMode: 'OTHER_FLOW',
    gateMode: 'AUTOMATIC', status: 'RUNNING', configHash: 'hash',
    createdAt: '2026-11-09T09:00:00Z', startedAt: '2026-11-09T09:01:00Z', finishedAt: null,
    resourceVersion: 1,
    cases: [{ id: '00000000-0000-4000-8000-000000000003', ordinal: 1,
      sourceRunUuid: '00000000-0000-4000-8000-000000000004', candidateRunUuid: null,
      sourceRunAvailable: true, candidateRunAvailable: false,
      featureRequest: 'Fix access control', status: 'RUNNING', candidateStatus: 'RUNNING',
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
    render(<MemoryRouter initialEntries={[`/benchmark/${runId}`]}><Routes>
      <Route path="/benchmark/:runId" element={<BenchmarkRunPage />} />
    </Routes></MemoryRouter>);

    expect(await screen.findByText(`reference@1 → challenger@2 · ${comparison} · ${gate}`)).toBeInTheDocument();
    expect(screen.getByText('0 / 1')).toBeInTheDocument();
    expect(screen.getByText(gateLabel)).toBeInTheDocument();
    expect(screen.getAllByText(judgeLabel).length).toBeGreaterThan(0);
    expect(document.querySelector('.bm-results-card table')).toBeNull();
    expect(screen.queryByText('Stage Judges')).toBeNull();
    expect(vi.mocked(getBenchmarkReport)).toHaveBeenCalledWith(runId);
  });
});
