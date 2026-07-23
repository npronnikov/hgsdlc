export const GLOBAL_ROLES = ['ADMIN', 'FLOW_CONFIGURATOR'];
export const TEAM_ROLES = ['PRODUCT_OWNER', 'TEAM_MEMBER'];

export function getUserRoles(user) {
  return Array.isArray(user?.roles) ? user.roles : [];
}

export function hasRole(user, role) {
  return getUserRoles(user).includes(role);
}

export function hasAnyRole(user, roles) {
  return roles.some((role) => hasRole(user, role));
}

export function isAdmin(user) {
  return hasRole(user, 'ADMIN');
}

export function isFlowConfigurator(user) {
  return hasRole(user, 'FLOW_CONFIGURATOR');
}

export function isPlatformOperator(user) {
  return isAdmin(user) || isFlowConfigurator(user);
}

export function isProductOwner(user) {
  return hasRole(user, 'PRODUCT_OWNER');
}

export function isTeamMember(user) {
  return hasRole(user, 'TEAM_MEMBER');
}

export function canCreateProject(user) {
  return isPlatformOperator(user) || isProductOwner(user) || isTeamMember(user);
}

export function canUseProductLaunch(user) {
  return isPlatformOperator(user) || isProductOwner(user);
}

export function canUseRunList(user) {
  return isPlatformOperator(user) || isProductOwner(user) || isTeamMember(user);
}

export function canUseRunConsole(user) {
  return isPlatformOperator(user) || isTeamMember(user);
}

export function canManageCatalog(user) {
  return isPlatformOperator(user);
}

export function canEditProjectRules(user) {
  if (isProductOwner(user)) {
    return false;
  }
  return isPlatformOperator(user) || isTeamMember(user);
}

export function canManageUsers(user) {
  return isAdmin(user);
}

export function canViewPublicationQueue(user) {
  return isPlatformOperator(user);
}

export function canUseBenchmark(user) {
  return isPlatformOperator(user);
}

export function canEditSettings(user) {
  return isPlatformOperator(user);
}

export function canManageMcpSettings(user) {
  return isAdmin(user);
}

export function canEditProjectSettings(user) {
  return isPlatformOperator(user) || isTeamMember(user);
}

function buildPath(pathname, params = {}) {
  const searchParams = new URLSearchParams();
  Object.entries(params).forEach(([key, value]) => {
    if (value === null || value === undefined || value === '') {
      return;
    }
    searchParams.set(key, String(value));
  });
  const query = searchParams.toString();
  return query ? `${pathname}?${query}` : pathname;
}

export function getRunsListPath(params = {}) {
  return buildPath('/run-console', params);
}

export function getRunDetailPath(user, runId, params = {}) {
  return buildPath(isProductOwner(user) ? '/product-pipeline' : '/run-console', {
    ...params,
    runId,
  });
}
