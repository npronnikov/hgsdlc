import { apiRequest, withIdempotencyKey } from '@shared/index';
import type {
  SourceRun, Basket, BenchmarkRun, JudgeLogChunk, Decision, Report, JudgeDefaults, CaseDetail, BenchmarkTokenUsage,
  DraftPayload, BenchmarkDefinition,
} from '../model/benchmarkTypes';

export type {
  SourceRun, BasketCase, Basket, BenchmarkCase, BenchmarkRun, Evaluation, JudgeLogChunk, Score, ReferenceMetrics,
  AggregateMetrics, Aggregate, ComparisonSummary, Recommendation, Decision, Report, JudgeDefaults, CaseDetail,
  BenchmarkTokenUsage, DraftPayload, BenchmarkDefinition,
} from '../model/benchmarkTypes';

const root = '/benchmark/v3';

export function getJudgeDefaults(language: string): Promise<JudgeDefaults> {
  return apiRequest<JudgeDefaults>(`${root}/judge-defaults?language=${encodeURIComponent(language)}`);
}

export function deleteBenchmark(id: string): Promise<void> {
  return apiRequest<void>(`${root}/benchmarks/${encodeURIComponent(id)}`, { method: 'DELETE' });
}

export function deleteBenchmarkRun(id: string): Promise<void> {
  return apiRequest<void>(`${root}/runs/${encodeURIComponent(id)}`, { method: 'DELETE' });
}

export function listSources(projectId: string, referenceFlow: string, aliases: string[]): Promise<SourceRun[]> {
  const q = new URLSearchParams({ referenceFlow, repositoryAliases: aliases.join(',') });
  return apiRequest<SourceRun[]>(`${root}/projects/${encodeURIComponent(projectId)}/sources?${q}`);
}

export function createBasket(projectId: string, referenceFlow: string, aliases: string[]): Promise<Basket> {
  return apiRequest<Basket>(`${root}/baskets`, {
    method: 'POST', headers: withIdempotencyKey(),
    body: JSON.stringify({ projectId, referenceFlow, repositoryAliases: aliases }),
  });
}

export function getBasket(id: string): Promise<Basket> {
  return apiRequest<Basket>(`${root}/baskets/${encodeURIComponent(id)}`);
}

export function copyBasket(id: string): Promise<Basket> {
  return apiRequest<Basket>(`${root}/baskets/${encodeURIComponent(id)}/copy`, {
    method: 'POST', headers: withIdempotencyKey(),
  });
}

export function addBasketCase(id: string, sourceRunId: string): Promise<Basket> {
  return apiRequest<Basket>(`${root}/baskets/${encodeURIComponent(id)}/cases`, {
    method: 'POST', headers: withIdempotencyKey(), body: JSON.stringify({ sourceRunId }),
  });
}

export function removeBasketCase(id: string, caseId: string): Promise<Basket> {
  return apiRequest<Basket>(`${root}/baskets/${encodeURIComponent(id)}/cases/${encodeURIComponent(caseId)}`, { method: 'DELETE' });
}

export function listBenchmarkRuns(projectId: string): Promise<BenchmarkRun[]> {
  return apiRequest<BenchmarkRun[]>(`${root}/runs?projectId=${encodeURIComponent(projectId)}`);
}

export function getBenchmarkRun(id: string): Promise<BenchmarkRun> {
  return apiRequest<BenchmarkRun>(`${root}/runs/${encodeURIComponent(id)}`);
}

export function listBenchmarks(projectId: string): Promise<BenchmarkDefinition[]> {
  return apiRequest<BenchmarkDefinition[]>(`${root}/benchmarks?projectId=${encodeURIComponent(projectId)}`);
}

export function getBenchmark(id: string): Promise<BenchmarkDefinition> {
  return apiRequest<BenchmarkDefinition>(`${root}/benchmarks/${encodeURIComponent(id)}`);
}

export function createBenchmark(payload: DraftPayload): Promise<BenchmarkDefinition> {
  return apiRequest<BenchmarkDefinition>(`${root}/benchmarks`, {
    method: 'POST', headers: withIdempotencyKey(), body: JSON.stringify(payload),
  });
}

export function updateBenchmark(id: string, resourceVersion: number, config: DraftPayload): Promise<BenchmarkDefinition> {
  return apiRequest<BenchmarkDefinition>(`${root}/benchmarks/${encodeURIComponent(id)}`, {
    method: 'PUT', body: JSON.stringify({ resourceVersion, config }),
  });
}

export function launchBenchmark(id: string, resourceVersion: number, basketVersion: number): Promise<BenchmarkRun> {
  return apiRequest<BenchmarkRun>(`${root}/benchmarks/${encodeURIComponent(id)}/runs`, {
    method: 'POST', headers: withIdempotencyKey(), body: JSON.stringify({ resourceVersion, basketVersion }),
  });
}

export function cancelBenchmarkCase(id: string, caseId: string): Promise<BenchmarkRun> {
  return apiRequest<BenchmarkRun>(`${root}/runs/${encodeURIComponent(id)}/cases/${encodeURIComponent(caseId)}/cancel`, {
    method: 'POST', headers: withIdempotencyKey(),
  });
}

export function getBenchmarkReport(id: string): Promise<Report> {
  return apiRequest<Report>(`${root}/runs/${encodeURIComponent(id)}/report`);
}

export async function getBenchmarkCase(id: string, caseId: string): Promise<CaseDetail> {
  const detail = await apiRequest<CaseDetail>(`${root}/runs/${encodeURIComponent(id)}/cases/${encodeURIComponent(caseId)}`);
  if (detail.tokenUsage) return detail;

  // Older running servers do not include token usage in the case response yet.
  const runUsage = (runId: string | null, available: boolean): Promise<BenchmarkTokenUsage | null> => (
    runId && available
      ? apiRequest<{ token_usage?: BenchmarkTokenUsage | null }>(`/runs/${encodeURIComponent(runId)}`)
        .then((run) => run.token_usage ?? null)
      : Promise.resolve(null)
  );
  const [reference, challenger] = await Promise.allSettled([
    runUsage(detail.data.sourceRunUuid, detail.data.sourceRunAvailable),
    runUsage(detail.data.candidateRunUuid, detail.data.candidateRunAvailable),
  ]);
  return { ...detail, tokenUsage: {
    reference: reference.status === 'fulfilled' ? reference.value : null,
    challenger: challenger.status === 'fulfilled' ? challenger.value : null,
  } };
}

export function getJudgeLog(id: string, caseId: string, evaluationId: string,
  source: 'stdout' | 'stderr', offset: number): Promise<JudgeLogChunk> {
  return apiRequest<JudgeLogChunk>(`${root}/runs/${encodeURIComponent(id)}/cases/${encodeURIComponent(caseId)}`
    + `/evaluations/${encodeURIComponent(evaluationId)}/log?source=${source}&offset=${offset}`);
}

export function retryFinalJudge(id: string, caseId: string): Promise<Report> {
  return apiRequest<Report>(`${root}/runs/${encodeURIComponent(id)}/cases/${encodeURIComponent(caseId)}/judge/retry`, {
    method: 'POST', headers: withIdempotencyKey(),
  });
}

export function recordDecision(id: string, recommendationId: string, decision: Decision['decision'], comment: string): Promise<Decision> {
  return apiRequest<Decision>(`${root}/runs/${encodeURIComponent(id)}/recommendations/${encodeURIComponent(recommendationId)}/decisions`, {
    method: 'POST', headers: withIdempotencyKey(), body: JSON.stringify({ decision, comment }),
  });
}
