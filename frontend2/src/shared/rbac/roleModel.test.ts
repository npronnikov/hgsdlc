import { describe, expect, it } from 'vitest';
import type { Role } from '@shared/auth/AuthContext';
import {
  canCreateProject,
  canEditSettings,
  canUseRunList,
} from './roleModel';

const roles = (r: Role[]): { roles: Role[] } => ({ roles: r });

describe('canCreateProject', () => {
  it('allows team members to create projects', () => {
    expect(canCreateProject(roles(['TEAM_MEMBER']))).toBe(true);
  });
});

describe('canUseRunList', () => {
  it('allows product owners to open the runs list', () => {
    expect(canUseRunList(roles(['PRODUCT_OWNER']))).toBe(true);
  });
});

describe('canEditSettings', () => {
  it('allows flow configurators to edit settings', () => {
    expect(canEditSettings(roles(['FLOW_CONFIGURATOR']))).toBe(true);
  });
});
