import type { AuthUser, PermissionKey } from '@shared/auth/types';

export type MaybeUser = AuthUser | null | undefined;
export type PermissionHaver = { permissions?: unknown; roles?: string[] } | null | undefined;

/** Only an explicit boolean true in the server projection grants an action. */
export function hasPermission(user: PermissionHaver, key: PermissionKey): boolean {
  const permissions = user?.permissions;
  return permissions !== null && typeof permissions === 'object' && !Array.isArray(permissions)
    && Object.prototype.hasOwnProperty.call(permissions, key)
    && (permissions as Record<string, unknown>)[key] === true;
}

export function canManageCatalog(user: PermissionHaver): boolean {
  return hasPermission(user, 'catalog_edit');
}

export function canViewPublicationQueue(user: PermissionHaver): boolean {
  return hasPermission(user, 'publication_view');
}

export function canEditSettings(user: PermissionHaver): boolean {
  return hasPermission(user, 'settings_edit');
}

export function canManageUsers(user: PermissionHaver): boolean {
  return hasPermission(user, 'users_manage');
}

export function canUseProductLaunch(user: PermissionHaver): boolean {
  return hasPermission(user, 'product_launch');
}

export function canUseRunList(user: PermissionHaver): boolean {
  return hasPermission(user, 'run_list');
}

export function canUseRunConsole(user: PermissionHaver): boolean {
  return hasPermission(user, 'run_console');
}

export function canUseBenchmark(user: PermissionHaver): boolean {
  return hasPermission(user, 'benchmark');
}

export function canCreateProject(user: PermissionHaver): boolean {
  return hasPermission(user, 'project_create');
}

export function canEditProjectSettings(user: PermissionHaver): boolean {
  return hasPermission(user, 'project_settings_edit');
}

export function canEditCatalog(user: PermissionHaver): boolean {
  return hasPermission(user, 'catalog_edit');
}

export function canViewCatalog(user: PermissionHaver): boolean {
  return hasPermission(user, 'catalog_view');
}

export function canEditMcpSettings(user: PermissionHaver): boolean {
  return hasPermission(user, 'mcp_settings_edit');
}

/**
 * Вкладка External Gates в настройках: глобальным операторам (ADMIN,
 * FLOW_CONFIGURATOR) и PRODUCT_OWNER (своя команда, без фильтра). Командные
 * настройки гейтов не выражаются permission-ключами — роль читается напрямую.
 */
export function canOpenTeamSettings(user: PermissionHaver): boolean {
  return (user?.roles ?? []).some(
    (role) => role === 'ADMIN' || role === 'FLOW_CONFIGURATOR' || role === 'PRODUCT_OWNER',
  );
}

export function isAdmin(user: PermissionHaver): boolean {
  return (user?.roles ?? []).includes('ADMIN');
}

export function canAssignProjectTeam(user: PermissionHaver): boolean {
  return hasPermission(user, 'project_team_assign');
}

export function canViewCrossTeam(user: PermissionHaver): boolean {
  return hasPermission(user, 'cross_team_view');
}

export function canDebugFlow(user: PermissionHaver): boolean {
  return hasPermission(user, 'flow_debug');
}
