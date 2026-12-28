export type Role = string;

export const PERMISSION_KEYS = [
  'catalog_view', 'catalog_edit', 'publication_view', 'settings_edit', 'mcp_settings_edit',
  'users_manage', 'product_launch', 'run_console', 'run_list', 'benchmark', 'project_create',
  'project_settings_edit', 'project_team_assign', 'cross_team_view', 'flow_debug', 'user_activity_view',
] as const;

export type PermissionKey = typeof PERMISSION_KEYS[number];

export function hasCompletePermissions(value: unknown): boolean {
  return value !== null && typeof value === 'object' && !Array.isArray(value)
    && PERMISSION_KEYS.every((key) => Object.prototype.hasOwnProperty.call(value, key)
      && typeof (value as Record<string, unknown>)[key] === 'boolean');
}

export interface AuthUser {
  username: string;
  roles: Role[];
  permissions?: Partial<Record<PermissionKey, boolean>>;
  teamId?: string | null;
  teamName?: string | null;
  [key: string]: unknown;
}

export interface RoleDescriptor {
  id: string;
  scope: 'global' | 'team';
  label: string;
  approvalLabel?: string;
  color?: string;
  category: string;
}

export interface RoleCatalog {
  roles: RoleDescriptor[];
  assignments: {
    global_roles: string[];
    team_roles: string[];
    approval_assignees: string[];
    approval_reviewers: string[];
    human_input_roles: string[];
  };
  defaults: { approval_assignee: string; approval_assignee_roles?: string[]; human_input_roles: string[] };
  constraints: { reviewers_exclude_assignee: boolean };
}

/** Validate metadata as one contract: incomplete responses never enable assignments. */
export function isRoleCatalog(value: unknown): value is RoleCatalog {
  if (!value || typeof value !== 'object') return false;
  const catalog = value as RoleCatalog;
  const stringList = (list: unknown): list is string[] => Array.isArray(list)
    && list.every((id) => typeof id === 'string' && id.trim() !== '')
    && new Set(list).size === list.length;
  if (!Array.isArray(catalog.roles) || !catalog.roles.every((role) => role
    && typeof role.id === 'string' && role.id.trim() !== ''
    && (role.scope === 'global' || role.scope === 'team')
    && typeof role.label === 'string' && role.label.trim() !== ''
    && typeof role.category === 'string' && role.category.trim() !== ''
    && (role.color === undefined || typeof role.color === 'string'))) return false;
  const ids = new Set(catalog.roles.map((role) => role.id));
  if (ids.size !== catalog.roles.length || !catalog.assignments || !catalog.defaults
    || typeof catalog.constraints?.reviewers_exclude_assignee !== 'boolean') return false;
  for (const key of ['global_roles', 'team_roles', 'approval_assignees', 'approval_reviewers', 'human_input_roles'] as const) {
    const list = catalog.assignments[key];
    if (!stringList(list) || !list.every((id) => ids.has(id))) return false;
    if (key === 'human_input_roles') continue;
    const scope = key === 'global_roles' ? 'global' : 'team';
    if (!list.every((id) => catalog.roles.find((role) => role.id === id)?.scope === scope)) return false;
  }
  return typeof catalog.defaults.approval_assignee === 'string'
    && catalog.assignments.approval_assignees.includes(catalog.defaults.approval_assignee)
    && (catalog.defaults.approval_assignee_roles === undefined
      || (stringList(catalog.defaults.approval_assignee_roles) && catalog.defaults.approval_assignee_roles.length > 0
        && catalog.defaults.approval_assignee_roles.every((id) => catalog.assignments.approval_assignees.includes(id))))
    && stringList(catalog.defaults.human_input_roles)
    && catalog.defaults.human_input_roles.every((id) => catalog.assignments.human_input_roles.includes(id));
}
