import { beforeEach, describe, expect, it, vi } from 'vitest';
import { apiRequest } from '@shared/index';
import { getBenchmarkCase, type BenchmarkTokenUsage, type CaseDetail } from './benchmarkApi';

vi.mock('@shared/index', () => ({ apiRequest: vi.fn(), withIdempotencyKey: vi.fn() }));

const usage = (total: number): BenchmarkTokenUsage => ({
  known: true, missing_node_executions: 0, total_tokens: total, input_tokens: total - 1,
  output_tokens: 1, cached_input_tokens: 0, cache_creation_input_tokens: 0,
  cache_read_input_tokens: 0, reasoning_output_tokens: 0,
});

const caseDetail = {
  data: { sourceRunUuid: 'source-run', candidateRunUuid: 'candidate-run',
    sourceRunAvailable: true, candidateRunAvailable: true },
  processMetrics: null, evidenceManifest: null, evidenceRoot: null, evaluations: [],
} as unknown as CaseDetail;

describe('getBenchmarkCase token usage', () => {
  beforeEach(() => vi.mocked(apiRequest).mockReset());

  it('reads both Runs when the case response comes from an older server', async () => {
    vi.mocked(apiRequest).mockResolvedValueOnce(caseDetail)
      .mockResolvedValueOnce({ token_usage: usage(1234) })
      .mockResolvedValueOnce({ token_usage: usage(5678) });

    const result = await getBenchmarkCase('benchmark-run', 'case-id');

    expect(result.tokenUsage.reference?.total_tokens).toBe(1234);
    expect(result.tokenUsage.challenger?.total_tokens).toBe(5678);
    expect(vi.mocked(apiRequest).mock.calls.map(([path]) => path)).toEqual([
      '/benchmark/v3/runs/benchmark-run/cases/case-id', '/runs/source-run', '/runs/candidate-run',
    ]);
  });

  it('uses token usage included in the case response', async () => {
    const detail = { ...caseDetail, tokenUsage: { reference: usage(200), challenger: null } };
    vi.mocked(apiRequest).mockResolvedValue(detail);

    expect(await getBenchmarkCase('benchmark-run', 'case-id')).toBe(detail);
    expect(apiRequest).toHaveBeenCalledTimes(1);
  });
});
