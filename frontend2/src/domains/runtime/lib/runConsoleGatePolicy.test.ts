import { describe, it, expect } from 'vitest';

import { shouldShowRunConsoleGate } from './runConsoleGatePolicy';

describe('run console gate policy', () => {
  it('hides gate panel for benchmark runs', () => {
    expect(
      shouldShowRunConsoleGate({
        flow_canonical_name: 'benchmark:123:a',
        current_gate: { gate_id: 'gate-1' },
      }),
    ).toBe(false);
  });

  it('shows gate panel for non-benchmark runs with current gate', () => {
    expect(
      shouldShowRunConsoleGate({
        flow_canonical_name: 'flow.alpha@1.0',
        current_gate: { gate_id: 'gate-1' },
      }),
    ).toBe(true);
  });

  it('hides gate panel when current gate is absent', () => {
    expect(
      shouldShowRunConsoleGate({
        flow_canonical_name: 'flow.alpha@1.0',
        current_gate: null,
      }),
    ).toBe(false);
  });
});
