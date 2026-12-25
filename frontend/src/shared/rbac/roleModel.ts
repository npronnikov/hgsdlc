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

export function isAdmin(user: PermissionHaver): boolean {
  return (user?.roles ?? []).includes('ADMIN');
}

/** Аудитор: глобальная роль с доступом только к журналу действий пользователей. */
export function isAuditor(user: PermissionHaver): boolean {
  return (user?.roles ?? []).includes('AUDITOR');
}

/** Стартовая страница пользователя: аудитор попадает в журнал, остальные — в обзор. */
export function landingPath(user: PermissionHaver): string {
  return isAuditor(user) ? '/user-activity' : '/overview';
}

/**
 * Журнал действий открывается по праву `user_activity_view` (администратор и аудитор). Полный журнал —
 * все события всех пользователей с контекстом и данными — видит аудитор; администратору без роли аудитора
 * сервер отдаёт только факт записи: кто и над чем действовал, что изменилось и откуда, скрыто.
 */
export function canViewUserActivity(user: PermissionHaver): boolean {
  return hasPermission(user, 'user_activity_view');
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
