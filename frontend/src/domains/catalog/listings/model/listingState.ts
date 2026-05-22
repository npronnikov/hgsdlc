/**
 * Чистые функции состояния листинга каталога. БЕЗ React, БЕЗ api.
 *
 * Порт из frontend/src/pages/{Flows,Skills,Subagents}.jsx:
 *   - buildQuery — построение переменных URL-параметров из фильтров + cursor;
 *   - mergePage — слияние страницы при load-more (next_cursor + дедуп по id);
 *   - emptyFilters/normalizeOptional/normalizeAgent/areFiltersEqual — хелперы фильтров.
 *
 * Константы PAGE_LIMIT_DEFAULT / LIFECYCLE_STATUS_ACTIVE — фиксированные параметры URL;
 * api-слой добавляет их к CatalogQuery дословно как в source:
 *   params.set('limit', '12'); params.set('lifecycleStatus', 'active');
 */

import type {
  CatalogFilters,
  CatalogListResult,
  CatalogQuery,
} from './types';
import {
  DEFAULT_CATALOG_SCOPES,
  areCatalogScopesEqual,
  isDefaultCatalogScopeFilter,
  normalizeCatalogScopes,
} from './catalogScopeFilters';

/** Размер страницы (source: PAGE_LIMIT_DEFAULT = 12). */
export const PAGE_LIMIT_DEFAULT = 12;

/** Фиксированный lifecycleStatus в запросе листинга (source: params.set('lifecycleStatus','active')). */
export const LIFECYCLE_STATUS_ACTIVE = 'active';

/** Дефолтный набор agентов в фильтре (source: DEFAULT_CODING_AGENTS). */
export const DEFAULT_CODING_AGENTS = ['claude', 'qwen', 'gigacode', 'codex', 'opencode'] as const;

// Re-export scope-фильтра (consumers — useCatalogList / CatalogToolbar — берут отсюда).
export {
  CATALOG_SCOPE_OPTIONS,
  DEFAULT_CATALOG_SCOPES,
  appendCatalogScopeParams,
  areCatalogScopesEqual,
  isDefaultCatalogScopeFilter,
  normalizeCatalogScopes,
} from './catalogScopeFilters';

/** Пустые фильтры (стартовое состояние): scopes = дефолт (оба выбраны). */
export function emptyFilters(): CatalogFilters {
  return { search: '', codingAgent: null, scopes: [...DEFAULT_CATALOG_SCOPES] };
}

/**
 * Построить переменные параметры запроса из фильтров + cursor.
 * Дословный порт условных params.set из load{Flows,Skills,Subagents} (origin/development):
 *   if (filters.search.trim()) search=trim; if (codingAgent) codingAgent;
 *   appendCatalogScopeParams(scopes); if (cursor) cursor.
 * scope попадает в запрос только когда выбран НЕ дефолт (не оба scope).
 * (limit/lifecycleStatus — фиксированные, добавляет api-слой.)
 */
export function buildQuery(filters: CatalogFilters, cursor: string | null): CatalogQuery {
  const query: CatalogQuery = {};
  const search = filters.search.trim();
  if (search) query.search = search;
  if (filters.codingAgent) query.codingAgent = filters.codingAgent;
  if (!isDefaultCatalogScopeFilter(filters.scopes)) {
    query.scope = normalizeCatalogScopes(filters.scopes);
  }
  if (cursor) query.cursor = cursor;
  return query;
}

/**
 * Слить страницу с уже загруженными элементами при load-more.
 * Порт дословный: source делает `[...prev, ...mapped]`. Здесь добавлен защитный дедуп по id
 * (невидим при корректной пагинации; страхует от перекрытий курсора). prev сохраняет позиции
 * и значения; дубликаты из новой страницы пропускаются (first occurrence wins).
 */
export function mergePage<T extends { id: string }>(
  prevItems: ReadonlyArray<T>,
  page: CatalogListResult<T>,
): { items: T[]; next_cursor: string | null } {
  const seen = new Set<string>();
  const items: T[] = [];
  const push = (item: T): void => {
    if (seen.has(item.id)) return;
    seen.add(item.id);
    items.push(item);
  };
  prevItems.forEach(push);
  page.items.forEach(push);
  return { items, next_cursor: page.next_cursor };
}

// ─── Хелперы фильтров (порты из source) ───────────────────────────────────────

/** Normalize optional string: trim → null если пусто. Порт normalizeOptional. */
export function normalizeOptional(value: unknown): string | null {
  const normalized = String(value ?? '').trim();
  return normalized || null;
}

/** Normalize coding-agent: lower-case trim → null. Порт normalizeAgent. */
export function normalizeAgent(value: unknown): string | null {
  const normalized = normalizeOptional(value);
  return normalized ? normalized.toLowerCase() : null;
}

/** Сравнение фильтров (search/codingAgent/scopes). Порт areFiltersEqual (origin/development). */
export function areFiltersEqual(left: CatalogFilters, right: CatalogFilters): boolean {
  return (
    left.search === right.search
    && left.codingAgent === right.codingAgent
    && areCatalogScopesEqual(left.scopes, right.scopes)
  );
}
