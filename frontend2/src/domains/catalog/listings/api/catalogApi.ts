/**
 * Api-слой listings каталога. Все apiRequest — здесь; hooks/ui зовут только эти функции.
 *
 * Порт дословный из frontend/src/pages/{Flows,Skills,Subagents}.jsx (loadX + deprecate + removeDraft):
 *   - listCatalog — POST/GET /<kind>/query?limit=12&lifecycleStatus=active&…;
 *   - deprecate  — POST /<kind>/<id>/deprecate;
 *   - removeDraft — DELETE /<kind>/<id>/versions/<version>/draft.
 *
 * Конверсия snake_case ответа → CatalogItem (camelCase) делается здесь (граница api → модель).
 * Фиксированные параметры limit / lifecycleStatus добавляются дословно, как в source.
 */

import { apiRequest, fetchRuntimeSettingsLookup } from '@shared/index';
import {
  LIFECYCLE_STATUS_ACTIVE,
  PAGE_LIMIT_DEFAULT,
} from '../model/listingState';
import type {
  CatalogItem,
  CatalogListResult,
  CatalogQuery,
  CatalogResourceKind,
  CatalogStatus,
} from '../model/types';
import { CATALOG_RESOURCE_CONFIGS } from '../model/config';

/** Сырой ответ ресурса (snake_case). Поля названы по source-мапе; index-access через unknown. */
type AnyResourcePayload = Record<string, unknown>;

/** Статус, способный принимать произвольные строки API. */
function asStatus(value: unknown): CatalogStatus | null {
  if (value == null) return null;
  return String(value) as CatalogStatus;
}

function asStringOrNull(value: unknown): string | null {
  if (value == null) return null;
  return String(value);
}

function asStringArray(value: unknown): string[] {
  return Array.isArray(value) ? value.map((v) => String(v)) : [];
}

function asNumberOrNull(value: unknown): number | null {
  if (value == null) return null;
  const num = Number(value);
  return Number.isFinite(num) ? num : null;
}

/** Считать CatalogItem из сырой строки ресурса (flows/skills/subagents). */
function mapResourceItem(
  raw: AnyResourcePayload,
  kind: CatalogResourceKind,
): CatalogItem {
  const config = CATALOG_RESOURCE_CONFIGS[kind];
  const id = String(raw[config.idField] ?? '');
  const title = raw[config.titleField];
  const name = title != null && title !== '' ? String(title) : id;
  const base: CatalogItem = {
    id,
    name,
    description: asStringOrNull(raw.description) ?? '',
    codingAgent: asStringOrNull(raw.coding_agent),
    teamCode: asStringOrNull(raw.team_code),
    scope: asStringOrNull(raw.scope),
    platformCode: asStringOrNull(raw.platform_code),
    tags: asStringArray(raw.tags),
    status: asStatus(raw.status),
    lifecycleStatus: asStringOrNull(raw.lifecycle_status),
    version: asStringOrNull(raw.version),
    canonical: asStringOrNull(raw.canonical_name),
  };
  if (kind === 'flows') {
    return {
      ...base,
      flowKind: asStringOrNull(raw.flow_kind),
      riskLevel: asStringOrNull(raw.risk_level),
      nodeCount: asNumberOrNull(raw.node_count),
    };
  }
  if (kind === 'skills') {
    return { ...base, skillKind: asStringOrNull(raw.skill_kind) };
  }
  return base;
}

/** Параметры listCatalog. */
export interface ListCatalogParams {
  kind: CatalogResourceKind;
  query: CatalogQuery;
  signal?: AbortSignal;
}

/**
 * Запросить страницу списка ресурсов каталога.
 * Порт дословный из load{Flows,Skills,Subagents}: всегда limit=12, lifecycleStatus=active,
 * переменные search/codingAgent/scope/cursor добавляются при наличии.
 */
export async function listCatalog<T extends CatalogItem = CatalogItem>(
  params: ListCatalogParams,
): Promise<CatalogListResult<T>> {
  const { kind, query, signal } = params;
  const config = CATALOG_RESOURCE_CONFIGS[kind];
  const search = new URLSearchParams();
  search.set('limit', String(PAGE_LIMIT_DEFAULT));
  search.set('lifecycleStatus', LIFECYCLE_STATUS_ACTIVE);
  if (query.cursor) search.set('cursor', query.cursor);
  if (query.search) search.set('search', query.search);
  if (query.codingAgent) search.set('codingAgent', query.codingAgent);
  if (query.scope) query.scope.forEach((scope) => search.append('scope', scope));

  const data = await apiRequest<CatalogListResult<AnyResourcePayload>>(
    `${config.queryPath}?${search.toString()}`,
    signal ? { signal } : undefined,
  );
  const items = (data?.items ?? []).map((raw) => mapResourceItem(raw, kind) as T);
  return {
    items,
    next_cursor: data?.next_cursor ?? null,
    has_more: Boolean(data?.has_more),
  };
}

/** Параметры deprecate/removeDraft: id+version нужны по source-коду. */
export interface CatalogResourceRef {
  id: string;
  version: string | null;
}

/** POST /<kind>/<id>/deprecate — создать запрос депрекации. Порт из deprecation handlers. */
export async function deprecate(
  kind: CatalogResourceKind,
  id: string,
): Promise<void> {
  await apiRequest(`/${kind}/${id}/deprecate`, { method: 'POST' });
}

/** DELETE /<kind>/<id>/versions/<version>/draft — удалить draft. Порт removeDraft. */
export async function removeDraft(
  kind: CatalogResourceKind,
  ref: CatalogResourceRef,
): Promise<void> {
  if (!ref.version) {
    throw new Error('removeDraft requires version');
  }
  await apiRequest(`/${kind}/${ref.id}/versions/${ref.version}/draft`, {
    method: 'DELETE',
  });
}

/** GET /settings/runtime — обёртка над @shared/api/lookups для useRuntimeCodingAgent.
 *  Возвращает coding_agent (дефолтный агент runtime), который listings-страницы
 *  подставляют в селект фильтра. Сетевые ошибки пробрасывает — caller имеет свой try/catch. */
export interface RuntimeCodingAgentPayload {
  coding_agent?: string | null;
}

export function fetchRuntimeCodingAgent(): Promise<RuntimeCodingAgentPayload> {
  return fetchRuntimeSettingsLookup<RuntimeCodingAgentPayload>();
}
