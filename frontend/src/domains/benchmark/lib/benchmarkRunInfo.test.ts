import { describe, it, expect } from 'vitest';

import { resolveBenchmarkRunInstruction } from './benchmarkRunInfo';

describe('benchmark run info', () => {
  it('prefers current runtime run feature request', () => {
    expect(
      resolveBenchmarkRunInstruction({
        graphRuntimeRun: { feature_request: 'Rerun instruction' },
        benchCase: { instruction: 'Case instruction' },
        instruction: 'Draft instruction',
      }),
    ).toBe('Rerun instruction');
  });

  it('falls back to benchmark case instruction', () => {
    expect(
      resolveBenchmarkRunInstruction({
        graphRuntimeRun: { feature_request: '' },
        benchCase: { instruction: 'Case instruction' },
        instruction: 'Draft instruction',
      }),
    ).toBe('Case instruction');
  });

  it('falls back to current draft instruction when runtime and case instructions are absent', () => {
    expect(
      resolveBenchmarkRunInstruction({
        graphRuntimeRun: null,
        benchCase: null,
        instruction: 'Draft instruction',
      }),
    ).toBe('Draft instruction');
  });
});
