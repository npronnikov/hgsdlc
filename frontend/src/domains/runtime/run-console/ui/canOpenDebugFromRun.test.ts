import { describe, expect, it } from 'vitest';
import { canOpenDebugFromRun } from './RunListView';

describe('canOpenDebugFromRun', () => {
  it('requires server capability and a debug run with a canonical flow', () => {
    const row = { debug_mode: true, flow_canonical_name: 'f@1.0' };
    expect(canOpenDebugFromRun(row, { roles: ['UNKNOWN'], permissions: { flow_debug: true } })).toBe(true);
    expect(canOpenDebugFromRun(row, { roles: ['ADMIN'], permissions: { flow_debug: false } })).toBe(false);
    expect(canOpenDebugFromRun(row, { roles: ['ADMIN'] })).toBe(false);
    expect(canOpenDebugFromRun({ ...row, debug_mode: false }, { permissions: { flow_debug: true } })).toBe(false);
    expect(canOpenDebugFromRun({ ...row, flow_canonical_name: null }, { permissions: { flow_debug: true } })).toBe(false);
  });
});
