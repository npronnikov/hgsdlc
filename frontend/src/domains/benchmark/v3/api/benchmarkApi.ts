import { apiRequest, withIdempotencyKey } from '@shared/index';

const root = '/benchmark/v3';

export interface SourceRun {
  runId: string;
  featureRequest: string;
  finishedAt: string;
  flow: string;
  aliases: string[];
  protectedRun: boolean;
}

export interface BasketCase {
  id: string;
  sourceRunId: string;
  featureRequest: string;
  healthStatus: string;
  healthReason: string | null;
  checkedAt: string;
}

export interface Basket {
  id: string;
  projectId: string;
  referenceFlow: string;
  aliases: string[];
  resourceVersion: number;
  cases: BasketCase[];
}

export interface BenchmarkCase {
  id: string;
  ordinal: number;
  sourceRunUuid: string;
  candidateRunUuid: string | null;
  sourceRunAvailable: boolean;
  candidateRunAvailable: boolean;
  featureRequest: string;
  status: string;
  candidateStatus: string | null;
  candidateNodeId: string | null;
  judgeStatus: string | null;
  availabilityStatus: string;
  healthReason: string | null;
  healthCheckedAt: string | null;
  errorCode: string | null;
  errorMessage: string | null;
}

export interface BenchmarkRun {
  id: string;
  benchmarkId: string;
  benchmarkVersion: number;
  projectId: string;
  basketId: string | null;
  referenceFlow: string;
  challengerFlow: string;
  comparisonMode: 'SELF_FLOW' | 'OTHER_FLOW';
  gateMode: 'AUTOMATIC' | 'MANUAL';
  status: string;
  configHash: string | null;
  createdAt: string;
  startedAt: string | null;
  finishedAt: string | null;
  resourceVersion: number;
  env: Record<string, string>;
  envKeys: string[];
  repositoryAliases: string[];
  externalGateBindings: Record<string, string>;
  cases: BenchmarkCase[];
}

export interface Evaluation {
  id: string;
  caseId: string;
  attempt: number;
  status: string;
  schemaHash: string;
  reference: ReferenceMetrics | null;
  challenger: Score | null;
  errors: string[];
  createdAt: string;
}

export interface JudgeLogChunk {
  content: string;
  offset: number;
  size: number;
  running: boolean;
}

export interface Score {
  completeness: number;
  correctness: number;
  test_coverage: number;
  critical_vulnerabilities: number;
  critical_errors: number;
  verdict: 'PASS' | 'FAIL';
  summary: string;
  findings: string[];
}

export type ReferenceMetrics = Pick<Score, 'completeness' | 'correctness' | 'test_coverage'
  | 'critical_vulnerabilities' | 'critical_errors'>;

export interface AggregateMetrics {
  completeness: number | null;
  correctness: number | null;
  test_coverage: number | null;
  critical_vulnerabilities: number | null;
  critical_errors: number | null;
}

export interface Aggregate extends AggregateMetrics {
  pass: number;
  fail: number;
}

export interface ComparisonSummary {
  total_cases: number;
  comparable_cases: number;
  coverage: number;
  schema_hash: string;
  evaluation_ids: string[];
  reference: AggregateMetrics;
  challenger: Aggregate;
  excluded_cases: Array<{ case_id: string; status: string }>;
}

export interface Recommendation {
  id: string;
  snapshotId: string;
  flow: string | null;
  reason: string;
  createdAt: string;
}

export interface Decision {
  id: string;
  decision: 'ACCEPT' | 'REJECT' | 'DEFER';
  comment: string | null;
  actor: string;
  at: string;
}

export interface Report {
  run: BenchmarkRun;
  summary: ComparisonSummary | null;
  recommendation: Recommendation | null;
  decisions: Decision[];
  evaluations: Evaluation[];
  judge: { name: string; model: string; instruction: string; additionalInstruction: string;
    skills: string[]; subagents: string[]; schemaJson: string; additionalSchemaJson: string; schemaHash: string } | null;
}

export interface JudgeDefaults {
  language: 'ru' | 'en';
  instruction: string;
  schemaJson: string;
}

export function getJudgeDefaults(language: string): Promise<JudgeDefaults> {
  return apiRequest<JudgeDefaults>(`${root}/judge-defaults?language=${encodeURIComponent(language)}`);
}

export interface CaseDetail {
  data: BenchmarkCase;
  evidenceManifest: Record<string, unknown> | null;
  processMetrics: Record<string, unknown> | null;
  tokenUsage: {
    reference: BenchmarkTokenUsage | null;
    challenger: BenchmarkTokenUsage | null;
  };
  evidenceRoot: string | null;
  evaluations: Evaluation[];
}

export interface BenchmarkTokenUsage {
  known: boolean;
  missing_node_executions: number;
  total_tokens: number;
  input_tokens: number;
  output_tokens: number;
  cached_input_tokens: number;
  cache_creation_input_tokens: number;
  cache_read_input_tokens: number;
  reasoning_output_tokens: number;
}

export interface DraftPayload {
  basketId: string;
  challengerFlow: string;
  gateMode: 'AUTOMATIC' | 'MANUAL';
  judgeName: string;
  judgeModel: string;
  language: 'ru' | 'en';
  additionalInstruction: string;
  skills: string[];
  subagents: string[];
  additionalSchemaJson?: string;
  env: Record<string, string>;
  externalGateBindings: Record<string, string>;
}

export interface BenchmarkDefinition {
  id: string;
  projectId: string;
  basket: Basket;
  config: DraftPayload;
  resourceVersion: number;
  createdAt: string;
  updatedAt: string;
  runs: BenchmarkRun[];
  envKeys: string[];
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
