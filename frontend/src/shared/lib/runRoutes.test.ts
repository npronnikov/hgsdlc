import { describe, expect, it } from 'vitest';
import * as routes from './runRoutes';

describe('gate routes', () => {
  it('links selected approval phases and preserves the human input route', () => {
    expect(routes.getGateDetailPath({ run_id: 'run 1', gate_id: 'g1', gate_kind: 'human_approval' }))
      .toBe('/gate-approval?runId=run+1&gateId=g1&gateKind=human_approval');
    expect(routes.getGateDetailPath({ run_id: 'r1', gate_id: 'g2', gate_kind: 'human_input' }))
      .toBe('/gate-input?runId=r1&gateId=g2&gateKind=human_input');
  });
  it('selects run surfaces using capabilities only', () => {
    expect(routes.getRunDetailPath({ roles: ['PRODUCT_OWNER'], permissions: { run_console: true, product_launch: true } }, 'r1')).toBe('/run-console?runId=r1');
    expect(routes.getRunDetailPath({ roles: ['UNRECOGNIZED'], permissions: { run_console: false, product_launch: true } }, 'r1')).toBe('/product-pipeline?runId=r1');
    expect(routes.getRunDetailPath({ roles: ['PRODUCT_OWNER'] }, 'r1')).toBe('/run-console?runId=r1');
  });
});
