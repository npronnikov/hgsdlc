import { describe, expect, it } from 'vitest';
import type { Aggregate, Evaluation, ReferenceMetrics, Report, Score } from '../api/benchmarkApi';
import { getBenchmarkRecommendation } from './benchmarkRecommendation';

const referenceFlow = 'reference@1';
const challengerFlow = 'challenger@2';

function score(verdict: 'PASS' | 'FAIL', points: number): Score {
  return { completeness: points, correctness: points, test_coverage: points,
    critical_vulnerabilities: 0, critical_errors: 0, verdict, summary: '', findings: [] };
}

function metrics(points: number): ReferenceMetrics {
  return { completeness: points, correctness: points, test_coverage: points,
    critical_vulnerabilities: 0, critical_errors: 0 };
}

function aggregate(verdict: 'PASS' | 'FAIL', points: number): Aggregate {
  return { completeness: points, correctness: points, test_coverage: points,
    critical_vulnerabilities: 0, critical_errors: 0,
    pass: verdict === 'PASS' ? 1 : 0, fail: verdict === 'FAIL' ? 1 : 0 };
}

function report(challengerVerdict: 'PASS' | 'FAIL', referencePoints = 70,
  challengerPoints = 70, total = 1): Report {
  const evaluation: Evaluation = { id: 'evaluation-1', caseId: 'case-1', attempt: 1, status: 'VALID',
    schemaHash: 'schema', reference: metrics(referencePoints),
    challenger: score(challengerVerdict, challengerPoints), errors: [], createdAt: '2026-11-09T09:00:00Z' };
  return {
    run: { referenceFlow, challengerFlow } as Report['run'],
    summary: { total_cases: total, comparable_cases: 1, coverage: 1 / total, schema_hash: 'schema',
      evaluation_ids: [evaluation.id], reference: metrics(referencePoints),
      challenger: aggregate(challengerVerdict, challengerPoints), excluded_cases: [] },
    recommendation: { id: 'recommendation-1', snapshotId: 'snapshot-1', flow: challengerFlow,
      reason: 'Challenger leads on valid comparable Final Judge results', createdAt: '2026-11-09T09:00:00Z' },
    decisions: [], evaluations: [evaluation], judge: null,
  };
}

describe('benchmark recommendation', () => {
  it('rejects an old challenger recommendation when its verdict is FAIL', () => {
    expect(getBenchmarkRecommendation(report('FAIL'))).toEqual({
      kind: 'challengerFailed', tone: 'danger', flow: referenceFlow,
    });
  });

  it('recommends only a fully evaluated passing challenger', () => {
    expect(getBenchmarkRecommendation(report('PASS', 70, 80))).toEqual({
      kind: 'challengerLeads', tone: 'success', flow: challengerFlow,
    });
    expect(getBenchmarkRecommendation(report('PASS', 70, 80, 2))).toEqual({
      kind: 'partial', tone: 'warning', flow: null,
    });
  });

  it('reports a tie when both outcomes have equal measured metrics', () => {
    expect(getBenchmarkRecommendation(report('PASS', 70, 70))).toEqual({
      kind: 'tie', tone: 'neutral', flow: null,
    });
  });
});
