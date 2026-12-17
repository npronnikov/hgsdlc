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
  runModel?: string | null;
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
  [key: string]: unknown;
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
  recommendedFlow?: string | null;
  id: string;
  decision: 'RECOMMEND' | 'NOT_RECOMMEND' | 'ACCEPT' | 'REJECT' | 'DEFER';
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
  runModel?: string | null;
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
  runVerdicts?: Record<string, {
    systemRecommendation: 'RECOMMEND' | 'NOT_RECOMMEND' | 'INCONCLUSIVE' | null;
    userDecision: 'RECOMMEND' | 'NOT_RECOMMEND' | 'DEFER' | null;
  }>;
}

export interface BenchmarkRegistryRow {
  id: string;
  projectId: string;
  updatedAt: string;
  referenceFlow: string;
  challengerFlow: string | null;
  gateMode: DraftPayload['gateMode'] | null;
  basketCaseCount: number;
  runCount: number;
  completedRunCount: number;
  runCaseCount: number;
  assistanceRequiredRunCount: number;
  latestHealthCheck: string | null;
  lastRunStatus: string | null;
  hasRunningRun: boolean;
}

export interface BenchmarkRegistry {
  projects: Array<{ id: string; name: string }>;
  benchmarks: BenchmarkRegistryRow[];
}
