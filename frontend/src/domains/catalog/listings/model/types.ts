/**
 * Типы листинга каталога (flows / skills / subagents).
 * Чистые типы, БЕЗ React и БЕЗ сетевых вызовов.
 *
 * Порт дословный из frontend/src/pages/{Flows,Skills,Subagents}.jsx:
 *   - поля CatalogItem — это map-блоки loadX (snake_case ответа → camelCase модель);
 *   - CatalogQuery — переменные URL-параметры source (limit/lifecycleStatus фиксированы);
 *   - CatalogListResult — форма ответа { items, next_cursor, has_more }.
 */

/** Вид ресурса каталога. */
export type CatalogResourceKind = 'flows' | 'skills' | 'subagents';

/** Lifecycle/status значения из ответов API (контролируются бэком, оставляем открытым). */
export type CatalogStatus = 'published' | 'draft' | (string & {});

/**
 * Фильтры UI-состояния листинга (camelCase, как в source).
 * Источник: parseFiltersFromSearchParams — { search, codingAgent, scopes }.
 * scopes — мультиселект team/organization (дефолт — оба); см. catalogScopeFilters.ts.
 */
export interface CatalogFilters {
  search: string;
  codingAgent: string | null;
  scopes: string[];
}

/**
 * Структурированный запрос к каталогу — только переменные параметры.
 * Имена полей совпадают с URL-параметрами source (codingAgent, scope, cursor, search),
 * чтобы порт URL был дословным. Фиксированные параметры (limit=12, lifecycleStatus=active)
 * добавляет api-слой (см. PAGE_LIMIT_DEFAULT, LIFECYCLE_STATUS_ACTIVE в listingState.ts).
 * scope — массив (multiple params); отсутствует, когда выбран дефолт (оба scope).
 */
export interface CatalogQuery {
  search?: string;
  codingAgent?: string;
  scope?: string[];
  cursor?: string | null;
}

/** Страница ответа API. Порт data.{items,next_cursor,has_more}. */
export interface CatalogListResult<T> {
  items: T[];
  next_cursor: string | null;
  has_more?: boolean;
}

/**
 * Унифицированная модель элемента каталога после маппинга snake_case → camelCase.
 * Общие поля — у всех трёх ресурсов; resource-specific поля (flowKind/riskLevel/nodeCount
 * для flows, skillKind для skills) опциональны. Subagents не имеет extras.
 *
 * `id` — унифицированный идентификатор (flow_id | skill_id | subagent_id),
 * используется как React-key и для дедупа страниц.
 */
export interface CatalogItem {
  id: string;
  name: string;
  description: string;
  codingAgent: string | null;
  teamCode: string | null;
  scope: string | null;
  platformCode: string | null;
  tags: string[];
  status: CatalogStatus | null;
  lifecycleStatus: string | null;
  version: string | null;
  canonical: string | null;
  /** flows only. */
  flowKind?: string | null;
  /** flows only. */
  riskLevel?: string | null;
  /** flows only. */
  nodeCount?: number | null;
  /** skills only. */
  skillKind?: string | null;
}
