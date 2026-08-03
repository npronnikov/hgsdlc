/**
 * Scope-фильтр каталога (flows/skills/subagents) — мультиселект team/organization.
 * Порт дословный из frontend/src/utils/catalogScopeFilters.js (origin/development,
 * commit c84b98ec «feat(catalog): add scope filters to catalog nav»).
 *
 * Семантика (контракт 1:1 с v1): дефолт — выбраны ОБА scope, и тогда параметр `scope`
 * в URL/запрос не добавляется (бэкенд отдаёт всё). Выбран один — шлётся `scope=team` или
 * `scope=organization`. normalizeCatalogScopes всегда возвращает хотя бы дефолт, пустым
 * фильтр быть не может (нельзя скрыть все скоупы).
 */

/** Опция мультиселекта scope (value + человекочитаемый label). */
export interface CatalogScopeOption {
  value: string;
  label: string;
}

/** Доступные значения scope-фильтра (как в source). */
export const CATALOG_SCOPE_OPTIONS: CatalogScopeOption[] = [
  { value: 'team', label: 'Team' },
  { value: 'organization', label: 'Organization' },
];

/** Дефолтный набор scope — оба выбраны (показать все). */
export const DEFAULT_CATALOG_SCOPES: string[] = CATALOG_SCOPE_OPTIONS.map((option) => option.value);

const CATALOG_SCOPE_VALUES: ReadonlySet<string> = new Set(DEFAULT_CATALOG_SCOPES);

/**
 * Нормализовать выбранные scope: lower-case trim, только известные значения, дедуп.
 * Пустой/нечитаемый результат → дефолт (оба scope).
 */
export function normalizeCatalogScopes(values: readonly unknown[] | unknown): string[] {
  const rawValues = Array.isArray(values) ? values : [values];
  const scopes = rawValues
    .map((value) => String(value ?? '').trim().toLowerCase())
    .filter((value) => CATALOG_SCOPE_VALUES.has(value));
  const uniqueScopes = Array.from(new Set(scopes));
  return uniqueScopes.length > 0 ? uniqueScopes : [...DEFAULT_CATALOG_SCOPES];
}

/** Сравнить два набора scope по нормализованному содержимому (порядок не важен). */
export function areCatalogScopesEqual(left: unknown, right: unknown): boolean {
  const leftScopes = normalizeCatalogScopes(left);
  const rightScopes = normalizeCatalogScopes(right);
  return leftScopes.length === rightScopes.length
    && leftScopes.every((scope) => rightScopes.includes(scope));
}

/** true, если выбран дефолт (оба scope) — параметр scope в запрос не нужен. */
export function isDefaultCatalogScopeFilter(scopes: unknown): boolean {
  return areCatalogScopesEqual(scopes, DEFAULT_CATALOG_SCOPES);
}

/**
 * Дописать scope-параметры в URLSearchParams, если выбор отличается от дефолта.
 * Каждый scope — отдельный `scope=…` (multiple params), как в source.
 */
export function appendCatalogScopeParams(params: URLSearchParams, scopes: unknown): URLSearchParams {
  const normalizedScopes = normalizeCatalogScopes(scopes);
  if (!isDefaultCatalogScopeFilter(normalizedScopes)) {
    normalizedScopes.forEach((scope) => params.append('scope', scope));
  }
  return params;
}
