import assert from 'node:assert/strict';
import { describe, it } from 'node:test';

import { shouldShowRunConsoleGate } from './runConsoleGatePolicy.js';

describe('run console gate policy', () => {
  it('hides gate panel for benchmark runs', () => {
    assert.equal(
      shouldShowRunConsoleGate({
        flow_canonical_name: 'benchmark:123:a',
        current_gate: { gate_id: 'gate-1' },
      }),
      false,
    );
  });

  it('shows gate panel for non-benchmark runs with current gate', () => {
    assert.equal(
      shouldShowRunConsoleGate({
        flow_canonical_name: 'flow.alpha@1.0',
        current_gate: { gate_id: 'gate-1' },
      }),
      true,
    );
  });

  it('hides gate panel when current gate is absent', () => {
    assert.equal(
      shouldShowRunConsoleGate({
        flow_canonical_name: 'flow.alpha@1.0',
        current_gate: null,
      }),
      false,
    );
  });
});
