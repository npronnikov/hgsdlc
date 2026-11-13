import { describe, expect, it } from 'vitest';
import type { BenchmarkTokenUsage } from './benchmarkTypes';
import { tokenDifference } from './benchmarkCaseComparison';

function usage(total: number, overrides: Partial<BenchmarkTokenUsage> = {}): BenchmarkTokenUsage {
  return { known: true, missing_node_executions: 0, total_tokens: total, input_tokens: total, output_tokens: 0,
    cached_input_tokens: 0, cache_creation_input_tokens: 0, cache_read_input_tokens: 0,
    reasoning_output_tokens: 0, ...overrides };
}

describe('benchmark case token comparison', () => {
  it('uses the reference as the percentage baseline and preserves the direction of the difference', () => {
    expect(tokenDifference(usage(100), usage(125))).toEqual({ tokens: 25, percent: 25 });
    expect(tokenDifference(usage(125), usage(100))).toEqual({ tokens: -25, percent: -20 });
  });

  it('does not interpret incomplete or unknown totals as a savings or increase', () => {
    expect(tokenDifference(null, usage(50))).toBeNull();
    expect(tokenDifference(usage(100, { known: false }), usage(50))).toBeNull();
    expect(tokenDifference(usage(100), usage(50, { missing_node_executions: 1 }))).toBeNull();
    expect(tokenDifference(usage(100, { missing_node_executions: 1 }), usage(50))).toBeNull();
    expect(tokenDifference(usage(100), usage(Number.NaN))).toBeNull();
  });

  it('retains an absolute difference with a zero baseline without inventing a percentage', () => {
    expect(tokenDifference(usage(0), usage(25))).toEqual({ tokens: 25, percent: null });
    expect(tokenDifference(usage(0), usage(0))).toEqual({ tokens: 0, percent: null });
  });
});
