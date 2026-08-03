import { describe, it, expect } from 'vitest';
import { detectGateContext } from './useAssistantMode';

describe('detectGateContext (pure)', () => {
  it('dedicated gate page with gateId -> gate mode, no fetch', () => {
    expect(detectGateContext('/human-gate', '?runId=r&gateId=g')).toEqual({
      mode: 'gate',
      gateId: 'g',
      runId: 'r',
      needsFetch: false,
    });
  });

  it('dedicated gate page without gateId -> stub', () => {
    expect(detectGateContext('/gate-approval', '?runId=r')).toEqual({
      mode: 'stub',
      gateId: null,
      runId: 'r',
      needsFetch: false,
    });
  });

  it('run-console tab with runId -> gate mode, gateId resolved via fetch', () => {
    expect(detectGateContext('/run-console', '?runId=r')).toEqual({
      mode: 'gate',
      gateId: null,
      runId: 'r',
      needsFetch: true,
    });
  });

  it('flow-debug tab with runId -> gate mode, needs fetch', () => {
    expect(detectGateContext('/flow-debug', '?runId=r')).toEqual({
      mode: 'gate',
      gateId: null,
      runId: 'r',
      needsFetch: true,
    });
  });

  it('gate tab without runId -> stub', () => {
    expect(detectGateContext('/run-console', '')).toEqual({
      mode: 'stub',
      gateId: null,
      runId: null,
      needsFetch: false,
    });
  });

  it('unrelated route -> stub', () => {
    expect(detectGateContext('/overview', '')).toEqual({
      mode: 'stub',
      gateId: null,
      runId: null,
      needsFetch: false,
    });
  });
});
