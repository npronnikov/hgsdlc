interface Score {
  completeness: number;
  correctness: number;
  test_coverage: number;
  critical_vulnerabilities: number;
  critical_errors: number;
}

interface RecommendationReport {
  run: { referenceFlow: string; challengerFlow: string };
  summary: { total_cases: number; comparable_cases: number; evaluation_ids: string[];
    reference: { fail: number }; challenger: { fail: number } } | null;
  evaluations: Array<{ id: string; status: string; reference: Score | null; challenger: Score | null }>;
}

export type RecommendationKind = 'noComparable' | 'unavailable' | 'partial' | 'bothFailed' | 'challengerFailed'
  | 'challengerPassed' | 'challengerLeads' | 'referenceLeads' | 'tie';

export interface RecommendationView {
  kind: RecommendationKind;
  tone: 'success' | 'warning' | 'danger' | 'neutral';
  flow: string | null;
}

function score(value: Score): number {
  return value.completeness + value.correctness + value.test_coverage
    - 100 * (value.critical_vulnerabilities + value.critical_errors);
}

export function getBenchmarkRecommendation(report: RecommendationReport): RecommendationView {
  const { summary, run } = report;
  if (!summary || summary.comparable_cases === 0) {
    return { kind: 'noComparable', tone: 'neutral', flow: null };
  }
  if (summary.challenger.fail > 0 && summary.reference.fail > 0) {
    return { kind: 'bothFailed', tone: 'danger', flow: null };
  }
  if (summary.challenger.fail > 0) {
    return { kind: 'challengerFailed', tone: 'danger',
      flow: summary.comparable_cases === summary.total_cases ? run.referenceFlow : null };
  }
  if (summary.comparable_cases < summary.total_cases) {
    return { kind: 'partial', tone: 'warning', flow: null };
  }
  if (summary.reference.fail > 0) {
    return { kind: 'challengerPassed', tone: 'success', flow: run.challengerFlow };
  }
  if (summary.evaluation_ids.length !== summary.comparable_cases) {
    return { kind: 'unavailable', tone: 'neutral', flow: null };
  }

  const evaluations = new Map(report.evaluations.map((item) => [item.id, item]));
  let wins = 0;
  let losses = 0;
  for (const id of summary.evaluation_ids) {
    const evaluation = evaluations.get(id);
    if (evaluation?.status !== 'VALID' || !evaluation.reference || !evaluation.challenger) {
      return { kind: 'unavailable', tone: 'neutral', flow: null };
    }
    const difference = score(evaluation.challenger) - score(evaluation.reference);
    if (difference > 0) wins++;
    if (difference < 0) losses++;
  }
  if (wins > losses) return { kind: 'challengerLeads', tone: 'success', flow: run.challengerFlow };
  if (losses > wins) return { kind: 'referenceLeads', tone: 'neutral', flow: run.referenceFlow };
  return { kind: 'tie', tone: 'neutral', flow: null };
}
