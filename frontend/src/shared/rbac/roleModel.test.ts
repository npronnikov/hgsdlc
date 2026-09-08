import { describe, expect, it } from 'vitest';
import type { Role } from '@shared/auth/AuthContext';
import {
  canCreateProject,
  canEditCatalog,
  canEditProjectSettings,
  canEditSettings,
  canUseBenchmark,
  canUseProductLaunch,
  canUseRunConsole,
  canUseRunList,
  canViewCatalog,
  projectSettingsDenialRoles,
  BENCHMARK_ROLES,
  CATALOG_EDITOR_ROLES,
  CATALOG_VIEWER_ROLES,
  PRODUCT_LAUNCH_ROLES,
  RUN_CONSOLE_ROLES,
  RUN_LIST_ROLES,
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

describe('capability role lists stay in sync with predicates', () => {
  // Списки используются guard'ами для сообщения об отказе и routes.tsx для RequireAnyRole.
  // Если предикат разъедется со списком, пользователь увидит неверный перечень ролей.
  const ALL_ROLES: Role[] = ['ADMIN', 'FLOW_CONFIGURATOR', 'PRODUCT_OWNER', 'TEAM_MEMBER'];

  it.each<[string, Role[], (u: { roles: Role[] }) => boolean]>([
    ['CATALOG_EDITOR_ROLES', CATALOG_EDITOR_ROLES, canEditCatalog],
    ['CATALOG_VIEWER_ROLES', CATALOG_VIEWER_ROLES, canViewCatalog],
    ['BENCHMARK_ROLES', BENCHMARK_ROLES, canUseBenchmark],
    ['PRODUCT_LAUNCH_ROLES', PRODUCT_LAUNCH_ROLES, canUseProductLaunch],
    ['RUN_CONSOLE_ROLES', RUN_CONSOLE_ROLES, canUseRunConsole],
    ['RUN_LIST_ROLES', RUN_LIST_ROLES, canUseRunList],
  ])('%s matches its predicate for every single role', (_, roles, predicate) => {
    ALL_ROLES.forEach((role) => {
      expect(predicate({ roles: [role] })).toBe(roles.includes(role));
    });
  });
});

describe('projectSettingsDenialRoles', () => {
  it('names the roles that would grant access', () => {
    expect(projectSettingsDenialRoles({ roles: ['PRODUCT_OWNER' as Role] })).toEqual([]);
  });

  it('does not name TEAM_MEMBER to a product owner who already has it', () => {
    // canEditProjectSettings исключает PRODUCT_OWNER целиком, даже с TEAM_MEMBER:
    // показывать роль, которая у пользователя уже есть, — дезинформация.
    const po: { roles: Role[] } = { roles: ['PRODUCT_OWNER', 'TEAM_MEMBER'] };
    expect(canEditProjectSettings(po)).toBe(false);
    expect(projectSettingsDenialRoles(po)).toEqual([]);
  });
});

