import assert from 'node:assert/strict';
import { describe, it } from 'node:test';

import { resolveBenchmarkRunInstruction } from './benchmarkRunInfo.js';

describe('benchmark run info', () => {
  it('prefers current runtime run feature request', () => {
    assert.equal(
      resolveBenchmarkRunInstruction({
        graphRuntimeRun: { feature_request: 'Rerun instruction' },
        benchCase: { instruction: 'Case instruction' },
        instruction: 'Draft instruction',
      }),
      'Rerun instruction',
    );
  });

  it('falls back to benchmark case instruction', () => {
    assert.equal(
      resolveBenchmarkRunInstruction({
        graphRuntimeRun: { feature_request: '' },
        benchCase: { instruction: 'Case instruction' },
        instruction: 'Draft instruction',
      }),
      'Case instruction',
    );
  });

  it('falls back to current draft instruction when runtime and case instructions are absent', () => {
    assert.equal(
      resolveBenchmarkRunInstruction({
        graphRuntimeRun: null,
        benchCase: null,
        instruction: 'Draft instruction',
      }),
      'Draft instruction',
    );
  });
});
