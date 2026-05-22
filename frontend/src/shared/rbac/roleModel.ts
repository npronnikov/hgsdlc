import type { AuthUser, Role } from '@shared/auth/AuthContext';

/**
 * Ролевая модель — перенос frontend/src/auth/roleModel.js (контракт без изменений).
 */

export const GLOBAL_ROLES: Role[] = ['ADMIN', 'FLOW_CONFIGURATOR'];
export const TEAM_ROLES: Role[] = ['PRODUCT_OWNER', 'TEAM_MEMBER'];

/**
 * Списки ролей на возможность — единственный источник правды: предикаты ниже выводятся
 * из них, guard'ы берут их же для сообщения об отказе, routes.tsx — для RequireAnyRole.
 * Раньше списки дублировались в guards/routes отдельно от предикатов и разъезжались с ними:
 * пункт меню показывался, а карточка выкидывала на /overview.
 */
export const CATALOG_EDITOR_ROLES: Role[] = ['ADMIN', 'FLOW_CONFIGURATOR'];
export const CATALOG_VIEWER_ROLES: Role[] = ['ADMIN', 'FLOW_CONFIGURATOR', 'PRODUCT_OWNER', 'TEAM_MEMBER'];
export const PRODUCT_LAUNCH_ROLES: Role[] = ['ADMIN', 'FLOW_CONFIGURATOR', 'PRODUCT_OWNER'];
export const RUN_CONSOLE_ROLES: Role[] = ['ADMIN', 'FLOW_CONFIGURATOR', 'TEAM_MEMBER'];
export const RUN_LIST_ROLES: Role[] = ['ADMIN', 'FLOW_CONFIGURATOR', 'PRODUCT_OWNER', 'TEAM_MEMBER'];
export const BENCHMARK_ROLES: Role[] = ['ADMIN', 'FLOW_CONFIGURATOR'];
export const PROJECT_SETTINGS_ROLES: Role[] = ['ADMIN', 'FLOW_CONFIGURATOR', 'TEAM_MEMBER'];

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

export function canEditSettings(user: RoleHaver): boolean {
  return isPlatformOperator(user);
}

export function canManageUsers(user: RoleHaver): boolean {
  return isAdmin(user);
}

export function canUseProductLaunch(user: RoleHaver): boolean {
  return hasAnyRole(user, PRODUCT_LAUNCH_ROLES);
}

export function canUseRunList(user: RoleHaver): boolean {
  return hasAnyRole(user, RUN_LIST_ROLES);
}

export function canUseRunConsole(user: RoleHaver): boolean {
  return hasAnyRole(user, RUN_CONSOLE_ROLES);
}

export function canUseBenchmark(user: RoleHaver): boolean {
  return hasAnyRole(user, BENCHMARK_ROLES);
}

export function canCreateProject(user: RoleHaver): boolean {
  return isPlatformOperator(user) || isProductOwner(user) || isTeamMember(user);
}

/**
 * PRODUCT_OWNER исключён жёстко, даже если у него есть TEAM_MEMBER, — поэтому одного
 * списка PROJECT_SETTINGS_ROLES для сообщения об отказе мало (см. projectSettingsDenialRoles).
 */
export function canEditProjectSettings(user: RoleHaver): boolean {
  if (isProductOwner(user)) return false;
  return hasAnyRole(user, PROJECT_SETTINGS_ROLES);
}

/**
 * Роли для экрана отказа в настройках проекта. Пользователю с PRODUCT_OWNER бессмысленно
 * показывать TEAM_MEMBER, который у него уже есть: правило исключает PRODUCT_OWNER целиком.
 */
export function projectSettingsDenialRoles(user: RoleHaver): Role[] {
  return isProductOwner(user) ? [] : PROJECT_SETTINGS_ROLES;
}

/**
 * Доступ к каталогу (flows/skills/subagents). Вынесено из inline-констант
 * CATALOG_EDITOR_ROLES / CATALOG_VIEWER_ROLES (frontend/src/App.jsx:51-52).
 */
export function canEditCatalog(user: RoleHaver): boolean {
  return hasAnyRole(user, CATALOG_EDITOR_ROLES);
}

/**
 * Просмотр каталога. TEAM_MEMBER включён намеренно: он запускает флоу и должен иметь
 * возможность посмотреть, что именно запускает. Редактировать по-прежнему может только
 * платформенный оператор (canEditCatalog).
 */
export function canViewCatalog(user: RoleHaver): boolean {
  return hasAnyRole(user, CATALOG_VIEWER_ROLES);
}
