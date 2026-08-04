/**
 * Scope-хелперы каталога. Чистые функции и типы, БЕЗ React/api.
 *
 * Порт из frontend/src/utils/catalogIdScope.js (applyCatalogIdInput / applyCatalogScopeChange —
 * passthrough-точки расширения) + централизация магической строки 'team', которая в source
 * разбросана по карточкам/тултипам/каналу публикации (scope === 'team').
 */

export const TEAM_SCOPE = 'team' as const;
export const ORGANIZATION_SCOPE = 'organization' as const;

/** Значение scope каталога (source: select options {organization, team}). */
export type CatalogScope = typeof TEAM_SCOPE | typeof ORGANIZATION_SCOPE | (string & {});

/**
 * Passthrough-хелпер ввода id каталога (порт applyCatalogIdInput).
 * Точка расширения: сейчас identity, как в source.
 */
export function applyCatalogIdInput(value: string): string {
  return value;
}

/**
 * Passthrough-хелпер смены scope (порт applyCatalogScopeChange).
 * Возвращает { scope, id } без трансформации — как в source.
 */
export function applyCatalogScopeChange(
  scope: CatalogScope,
  id: string,
): { scope: CatalogScope; id: string } {
  return { scope, id };
}

/** true для team-scope. Порт `scope === 'team'` (карточки/тултипы/канал публикации). */
export function isTeamScope(scope: string | null | undefined): boolean {
  return scope === TEAM_SCOPE;
}

/** true для organization-scope. */
export function isOrganizationScope(scope: string | null | undefined): boolean {
  return scope === ORGANIZATION_SCOPE;
}
