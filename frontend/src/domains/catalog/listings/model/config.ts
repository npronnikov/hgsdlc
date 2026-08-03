/**
 * Конфиг ресурса каталога: данные, которыми отличается поведение flows/skills/subagents
 * в листинге (URL запроса, поля id/title, колонки meta-строки карточки, testid-префикс).
 * Чистые данные, БЕЗ React/api.
 *
 * Порт из frontend/src/pages/{Flows,Skills,Subagents}.jsx:
 *   - queryPath: apiRequest(`/flows/query?…` | `/skills/query?…` | `/subagents/query?…`);
 *   - idField/titleField: поля snake_case в сыром ответе (flow_id|skill_id|subagent_id;
 *     title для flows, name для skills/subagents — см. map `name = X.title||X.flow_id` …);
 *   - metaColumns: meta-строка карточки (flowKind/riskLevel/scope/platformCode/nodes …);
 *   - testidPrefix: только Subagents имеет data-testid (`catalog-rule-*`); flows/skills — ''.
 */

import type { CatalogResourceKind } from './types';

/** Колонка meta-строки карточки. */
export interface CatalogMetaColumn {
  /** Поле CatalogItem (или токен вида 'kind'). */
  key: string;
  /** Метка: используется в фолбэке `{title}: —` и в префиксе (`{title}: {value}`). */
  title: string;
  /** Фиксированный текст вместо item[key] (subagents: literal 'subagent'). */
  literal?: string;
  /** Всегда `{title}: {value}` (flows: nodes). */
  prefixed?: boolean;
  /** Опциональный data-testid префикс значения колонки. */
  testid?: string;
}

/** Описание ресурса каталога. */
export interface CatalogResourceConfig {
  kind: CatalogResourceKind;
  /** Путь запроса списка (без query-string). */
  queryPath: string;
  /** Ключ id в сыром ответе (snake_case): flow_id | skill_id | subagent_id. */
  idField: string;
  /** Ключ заголовка в сыром ответе (snake_case): title (flows) | name (skills/subagents). */
  titleField: string;
  /** Колонки meta-строки карточки (порядок как в source). */
  metaColumns: CatalogMetaColumn[];
  /**
   * Префикс data-testid. Только Subagents использует `catalog-rule`
   * (→ catalog-rule-search, catalog-rule-card-{id}, catalog-rule-status-{id});
   * для flows/skills — пустая строка (в source testid-ов нет).
   */
  testidPrefix: string;
}

/** flows: /flows/query, id=flow_id, title=title, meta = type|risk|scope|platform|nodes. */
export const flowsConfig: CatalogResourceConfig = {
  kind: 'flows',
  queryPath: '/flows/query',
  idField: 'flow_id',
  titleField: 'title',
  metaColumns: [
    { key: 'flowKind', title: 'type' },
    { key: 'riskLevel', title: 'risk' },
    { key: 'scope', title: 'scope' },
    { key: 'platformCode', title: 'platform' },
    { key: 'nodeCount', title: 'nodes', prefixed: true },
  ],
  testidPrefix: '',
};

/** skills: /skills/query, id=skill_id, title=name, meta = type|scope|platform. */
export const skillsConfig: CatalogResourceConfig = {
  kind: 'skills',
  queryPath: '/skills/query',
  idField: 'skill_id',
  titleField: 'name',
  metaColumns: [
    { key: 'skillKind', title: 'type' },
    { key: 'scope', title: 'scope' },
    { key: 'platformCode', title: 'platform' },
  ],
  testidPrefix: '',
};

/** subagents: /subagents/query, id=subagent_id, title=name, meta = subagent|scope|platform. */
export const subagentsConfig: CatalogResourceConfig = {
  kind: 'subagents',
  queryPath: '/subagents/query',
  idField: 'subagent_id',
  titleField: 'name',
  metaColumns: [
    { key: 'kind', title: 'type', literal: 'subagent' },
    { key: 'scope', title: 'scope' },
    { key: 'platformCode', title: 'platform' },
  ],
  testidPrefix: 'catalog-rule',
};

/** Реестр конфигов по виду ресурса. */
export const CATALOG_RESOURCE_CONFIGS: Record<CatalogResourceKind, CatalogResourceConfig> = {
  flows: flowsConfig,
  skills: skillsConfig,
  subagents: subagentsConfig,
};
