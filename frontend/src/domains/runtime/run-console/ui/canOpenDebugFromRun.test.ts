import { describe, expect, it } from 'vitest';

import type { Role } from '@shared/auth/AuthContext';
import { canOpenDebugFromRun } from './RunListView';

describe('canOpenDebugFromRun', () => {
  it.each<[string, { debug_mode?: boolean; flow_canonical_name?: string | null }, Role[], boolean]>([
    ['debug row + platform operator', { debug_mode: true, flow_canonical_name: 'f@1.0' }, ['FLOW_CONFIGURATOR'], true],
    ['debug row + admin', { debug_mode: true, flow_canonical_name: 'f@1.0' }, ['ADMIN'], true],
    ['debug row + team member goes to run-detail', { debug_mode: true, flow_canonical_name: 'f@1.0' }, ['TEAM_MEMBER'], false],
    ['debug row + product owner goes to run-detail', { debug_mode: true, flow_canonical_name: 'f@1.0' }, ['PRODUCT_OWNER'], false],
    ['non-debug row', { debug_mode: false, flow_canonical_name: 'f@1.0' }, ['ADMIN'], false],
    ['debug row without canonical name', { debug_mode: true, flow_canonical_name: null }, ['ADMIN'], false],
  ])('%s', (_, record, roles, expected) => {
    expect(canOpenDebugFromRun(record, { roles })).toBe(expected);
  });
});
