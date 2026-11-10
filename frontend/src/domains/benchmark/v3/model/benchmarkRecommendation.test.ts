import { describe, expect, it } from 'vitest';
import type { Aggregate, Evaluation, Report, Score } from '../api/benchmarkApi';
import { getBenchmarkRecommendation } from './benchmarkRecommendation';

const referenceFlow = 'reference@1';
const challengerFlow = 'challenger@2';

function score(verdict: 'PASS' | 'FAIL', points: number): Score {
  return { completeness: points, correctness: points, test_coverage: points,
    critical_vulnerabilities: 0, critical_errors: 0, verdict, summary: '', findings: [] };
}

function aggregate(verdict: 'PASS' | 'FAIL'): Aggregate {
  return { completeness: 90, correctness: 90, test_coverage: 90,
    critical_vulnerabilities: 0, critical_errors: 0,
    pass: verdict === 'PASS' ? 1 : 0, fail: verdict === 'FAIL' ? 1 : 0 };
}

function report(referenceVerdict: 'PASS' | 'FAIL', challengerVerdict: 'PASS' | 'FAIL',
  referencePoints = 90, challengerPoints = 100, total = 1): Report {
  const evaluation: Evaluation = { id: 'evaluation-1', caseId: 'case-1', attempt: 1, status: 'VALID',
    schemaHash: 'schema', reference: score(referenceVerdict, referencePoints),
    challenger: score(challengerVerdict, challengerPoints), errors: [], createdAt: '2026-11-09T09:00:00Z' };
  return {
    run: { referenceFlow, challengerFlow } as Report['run'],
    summary: { total_cases: total, comparable_cases: 1, coverage: 1 / total, schema_hash: 'schema',
      evaluation_ids: [evaluation.id], reference: aggregate(referenceVerdict),
      challenger: aggregate(challengerVerdict), excluded_cases: [] },
    recommendation: { id: 'recommendation-1', snapshotId: 'snapshot-1', flow: challengerFlow,
      reason: 'Challenger leads on valid comparable Final Judge results', createdAt: '2026-11-09T09:00:00Z' },
    decisions: [], evaluations: [evaluation], judge: null,
  };
}

describe('benchmark recommendation', () => {
  it('rejects an old challenger recommendation when its verdict is FAIL', () => {
    expect(getBenchmarkRecommendation(report('PASS', 'FAIL'))).toEqual({
      kind: 'challengerFailed', tone: 'danger', flow: referenceFlow,
    });
    expect(getBenchmarkRecommendation(report('FAIL', 'FAIL'))).toEqual({
      kind: 'bothFailed', tone: 'danger', flow: null,
    });
  });

  it('recommends only a fully evaluated passing challenger', () => {
    expect(getBenchmarkRecommendation(report('PASS', 'PASS'))).toEqual({
      kind: 'challengerLeads', tone: 'success', flow: challengerFlow,
    });
    expect(getBenchmarkRecommendation(report('FAIL', 'PASS', 100, 90))).toEqual({
      kind: 'challengerPassed', tone: 'success', flow: challengerFlow,
    });
    expect(getBenchmarkRecommendation(report('PASS', 'PASS', 90, 100, 2))).toEqual({
      kind: 'partial', tone: 'warning', flow: null,
    });
  });

  it('keeps the reference or reports a tie when both flows pass', () => {
    expect(getBenchmarkRecommendation(report('PASS', 'PASS', 100, 90))).toEqual({
      kind: 'referenceLeads', tone: 'neutral', flow: referenceFlow,
    });
    expect(getBenchmarkRecommendation(report('PASS', 'PASS', 90, 90))).toEqual({
      kind: 'tie', tone: 'neutral', flow: null,
    });
  });
});
