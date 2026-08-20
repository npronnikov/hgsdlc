import { describe, it, expect } from 'vitest';
import { detectGateContext, isBenchmarkFlowName } from './useAssistantMode';

describe('detectGateContext (pure)', () => {
  it('dedicated gate page with gateId -> forced gate mode, no run fetches', () => {
    expect(detectGateContext('/human-gate', '?runId=r&gateId=g')).toEqual({
      kind: 'gate-page',
      gateId: 'g',
      runId: 'r',
    });
  });

  it('dedicated gate page without gateId -> chat', () => {
    expect(detectGateContext('/gate-approval', '?runId=r')).toEqual({
      kind: 'gate-page',
      gateId: null,
      runId: 'r',
    });
  });

  it('run-console with runId -> gate tab (selector + gate rows, no forced gate mode)', () => {
    expect(detectGateContext('/run-console', '?runId=r')).toEqual({
      kind: 'gate-tab',
      gateId: null,
      runId: 'r',
    });
  });

  it('flow-debug with runId -> gate tab', () => {
    expect(detectGateContext('/flow-debug', '?runId=r')).toEqual({
      kind: 'gate-tab',
      gateId: null,
      runId: 'r',
    });
  });

  it('gate tab without runId -> plain chat', () => {
    expect(detectGateContext('/run-console', '')).toEqual({
      kind: 'chat',
      gateId: null,
      runId: null,
    });
  });

  it('unrelated route -> chat', () => {
    expect(detectGateContext('/overview', '')).toEqual({
      kind: 'chat',
      gateId: null,
      runId: null,
    });
  });
});

describe('isBenchmarkFlowName (pure)', () => {
  it('only benchmark:* canonical names suppress gate-row auto-select', () => {
    expect(isBenchmarkFlowName('benchmark:case-1@1.0')).toBe(true);
    expect(isBenchmarkFlowName('idea-to-dev@1.0')).toBe(false);
    expect(isBenchmarkFlowName(null)).toBe(false);
    expect(isBenchmarkFlowName('')).toBe(false);
  });
});
