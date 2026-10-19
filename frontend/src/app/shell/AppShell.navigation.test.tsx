import { describe, expect, it } from 'vitest';
import { buildNavItems } from './AppShell';

describe('AppShell navigation', () => {
  it('uses server capabilities for a client-unknown role', () => {
    const keys = buildNavItems({ roles: ['NEW_SERVER_ROLE'], permissions: { catalog_view: true, product_launch: true, run_list: true } }, (key) => key).map((item) => item.key);
    expect(keys).toContain('/flows');
    expect(keys).toContain('/run-console');
    expect(keys).toContain('/product-pipeline');
    expect(keys).not.toContain('/run-launch');
    expect(keys).not.toContain('/requests');
    expect(keys).not.toContain('/benchmark');
  });
  it('does not restore missing capabilities from familiar roles', () => {
    const keys = buildNavItems({ roles: ['ADMIN'] }, (key) => key).map((item) => item.key);
    expect(keys).toEqual(['/analytics', '/projects']);
  });
});
