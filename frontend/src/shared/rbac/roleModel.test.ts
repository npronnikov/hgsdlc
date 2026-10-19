import { describe, expect, it } from 'vitest';
import * as model from './roleModel';

describe('server capabilities', () => {
  it.each([
    ['canCreateProject', 'project_create'], ['canManageUsers', 'users_manage'],
    ['canUseBenchmark', 'benchmark'], ['canEditCatalog', 'catalog_edit'],
    ['canEditProjectSettings', 'project_settings_edit'], ['canEditSettings', 'settings_edit'],
    ['canUseProductLaunch', 'product_launch'], ['canUseRunConsole', 'run_console'],
    ['canUseRunList', 'run_list'], ['canViewCatalog', 'catalog_view'],
    ['canViewPublicationQueue', 'publication_view'], ['canEditMcpSettings', 'mcp_settings_edit'],
    ['canAssignProjectTeam', 'project_team_assign'], ['canViewCrossTeam', 'cross_team_view'],
    ['canDebugFlow', 'flow_debug'],
  ] as const)('%s follows %s independently of roles', (helper, key) => {
    expect(model[helper]({ roles: ['CLIENT_UNKNOWN_ROLE'], permissions: { [key]: true } })).toBe(true);
    expect(model[helper]({ roles: ['ADMIN'], permissions: { [key]: false } })).toBe(false);
    expect(model[helper]({ roles: ['ADMIN'] })).toBe(false);
  });
  it.each([undefined, null, [], 'true', true, 1, {}, { catalog_edit: 'true' }, { catalog_edit: 1 }, { catalog_edit: {} }])('fails closed for malformed metadata %j', (permissions) => {
    expect(model.hasPermission({ roles: ['ADMIN'], permissions }, 'catalog_edit')).toBe(false);
  });
  it('does not grant inherited permission values', () => {
    expect(model.hasPermission({ permissions: Object.create({ catalog_edit: true }) }, 'catalog_edit')).toBe(false);
  });
});
