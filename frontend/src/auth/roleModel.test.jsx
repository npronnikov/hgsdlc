import { describe, expect, it } from 'vitest';
import { canCreateProject, canEditSettings, canUseRunList } from './roleModel.js';

describe('canCreateProject', () => {
  it('allows team members to create projects', () => {
    expect(canCreateProject({ roles: ['TEAM_MEMBER'] })).toBe(true);
  });
});

describe('canUseRunList', () => {
  it('allows product owners to open the runs list', () => {
    expect(canUseRunList({ roles: ['PRODUCT_OWNER'] })).toBe(true);
  });
});

describe('canEditSettings', () => {
  it('allows flow configurators to edit settings', () => {
    expect(canEditSettings({ roles: ['FLOW_CONFIGURATOR'] })).toBe(true);
  });
});
