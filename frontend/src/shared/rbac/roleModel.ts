import type { AuthUser, Role } from '@shared/auth/AuthContext';

/**
 * Ролевая модель — перенос frontend/src/auth/roleModel.js (контракт без изменений).
 */

export const GLOBAL_ROLES: Role[] = ['ADMIN', 'FLOW_CONFIGURATOR'];
export const TEAM_ROLES: Role[] = ['PRODUCT_OWNER', 'TEAM_MEMBER'];

export type MaybeUser = AuthUser | null | undefined;

/**
 * Partial-user: разрешительные функции принимают либо полного пользователя,
 * либо только { roles } (как в v1 buildNavItems, который передавал userRoles).
 * Делает RBAC-функции пригодными для проверки прав вне контекста AuthProvider.
 */
export type RoleHaver = { roles?: Role[] } | null | undefined;

function rolesOf(user: RoleHaver): Role[] {
  return Array.isArray(user?.roles) ? user!.roles : [];
}

export function getUserRoles(user: RoleHaver): Role[] {
  return user?.roles ?? [];
}

export function hasRole(user: RoleHaver, role: Role): boolean {
  return rolesOf(user).includes(role);
}

export function hasAnyRole(user: RoleHaver, roles: Role[]): boolean {
  return roles.some((r) => hasRole(user, r));
}

export function isAdmin(user: RoleHaver): boolean {
  return hasRole(user, 'ADMIN');
}

export function isFlowConfigurator(user: RoleHaver): boolean {
  return hasRole(user, 'FLOW_CONFIGURATOR');
}

export function isPlatformOperator(user: RoleHaver): boolean {
  return isAdmin(user) || isFlowConfigurator(user);
}

export function isProductOwner(user: RoleHaver): boolean {
  return hasRole(user, 'PRODUCT_OWNER');
}

export function isTeamMember(user: RoleHaver): boolean {
  return hasRole(user, 'TEAM_MEMBER');
}

export function canManageCatalog(user: RoleHaver): boolean {
  return isPlatformOperator(user);
}

export function canViewPublicationQueue(user: RoleHaver): boolean {
  return isPlatformOperator(user);
}

export function canUseBenchmark(user: RoleHaver): boolean {
  return isPlatformOperator(user);
}

export function canEditSettings(user: RoleHaver): boolean {
  return isPlatformOperator(user);
}

export function canManageUsers(user: RoleHaver): boolean {
  return isAdmin(user);
}

export function canUseProductLaunch(user: RoleHaver): boolean {
  return isPlatformOperator(user) || isProductOwner(user);
}

export function canUseRunList(user: RoleHaver): boolean {
  return isPlatformOperator(user) || isProductOwner(user) || isTeamMember(user);
}

export function canUseRunConsole(user: RoleHaver): boolean {
  return isPlatformOperator(user) || isTeamMember(user);
}

export function canCreateProject(user: RoleHaver): boolean {
  return isPlatformOperator(user) || isProductOwner(user) || isTeamMember(user);
}

export function canEditProjectSettings(user: RoleHaver): boolean {
  if (isProductOwner(user)) return false;
  return isPlatformOperator(user) || isTeamMember(user);
}

/**
 * Доступ к каталогу (flows/skills/subagents). Вынесено из inline-констант
 * CATALOG_EDITOR_ROLES / CATALOG_VIEWER_ROLES (frontend/src/App.jsx:51-52).
 */
export function canEditCatalog(user: RoleHaver): boolean {
  return isPlatformOperator(user);
}

/**
 * Просмотр каталога. TEAM_MEMBER включён намеренно: он запускает флоу и должен иметь
 * возможность посмотреть, что именно запускает. Редактировать по-прежнему может только
 * платформенный оператор (canEditCatalog).
 */
export function canViewCatalog(user: RoleHaver): boolean {
  return canEditCatalog(user) || isProductOwner(user) || isTeamMember(user);
}
