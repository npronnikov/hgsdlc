/**
 * Логика repository alias-маппинга для multirepository flows.
 * Порт 1:1 из frontend/src/utils/flowRepositoryAliases.js (144 строки).
 */

import { parse as parseYaml } from 'yaml';

import type { RepositoryAliasMapping } from './launchTypes';

const PROJECT_SCOPE = 'project';
const PATH_FIELDS = ['execution_context', 'expected_mutations', 'produced_artifacts'];

type FlowLike = Record<string, unknown> | null | undefined;
type EntryLike = Record<string, unknown> | null | undefined;

function normalizeScope(value: unknown): string {
  return String(value ?? '').trim().toLowerCase();
}

function parseFlow(flow: FlowLike): Record<string, unknown> | null | undefined {
  if (!flow) {
    return null;
  }
  const record = flow as Record<string, unknown>;
  if (record.flow_yaml) {
    try {
      return parseYaml(record.flow_yaml as string) as Record<string, unknown>;
    } catch {
      return record;
    }
  }
  return record;
}

function collectAlias(path: unknown, aliases: Set<string>): void {
  const normalized = String(path ?? '').trim();
  const colon = normalized.indexOf(':');
  if (colon <= 0 || colon >= normalized.length - 1) {
    return;
  }
  // trim: путь «x :docs/a.md» даёт алиас 'x' — иначе строка маппинга в модалке
  // рендерится с ключом 'x ', который не совпадает с обрезанным ключом effectiveMapping.
  aliases.add(normalized.slice(0, colon).trim());
}

export function extractFlowRepositoryAliases(flow: FlowLike): string[] {
  const parsed = parseFlow(flow);
  if (!parsed?.multirepository || !Array.isArray(parsed.nodes)) {
    return [];
  }
  const aliases = new Set<string>();
  for (const node of parsed.nodes as Record<string, unknown>[]) {
    for (const field of PATH_FIELDS) {
      const entries = Array.isArray(node?.[field]) ? (node[field] as EntryLike[]) : [];
      for (const entry of entries) {
        if (normalizeScope(entry?.scope) === PROJECT_SCOPE) {
          collectAlias(entry?.path, aliases);
        }
      }
    }
  }
  return Array.from(aliases);
}

function uniqueAliases(values: unknown[]): string[] {
  return Array.from(new Set((Array.isArray(values) ? values : [])
    .map((alias) => String(alias ?? '').trim())
    .filter(Boolean)));
}

export function buildRepositoryAliasMapping({
  flowAliases,
  selectedAliases,
}: {
  flowAliases: unknown[];
  selectedAliases: unknown[];
}): Record<string, string> | null {
  const normalizedFlowAliases = uniqueAliases(flowAliases);
  const normalizedSelectedAliases = uniqueAliases(selectedAliases);
  if (normalizedSelectedAliases.length < normalizedFlowAliases.length) {
    return null;
  }
  const selectedAliasSet = new Set(normalizedSelectedAliases);
  const usedSelectedAliases = new Set<string>();
  const mapping: Record<string, string> = {};

  for (const flowAlias of normalizedFlowAliases) {
    if (selectedAliasSet.has(flowAlias)) {
      mapping[flowAlias] = flowAlias;
      usedSelectedAliases.add(flowAlias);
    }
  }

  for (const flowAlias of normalizedFlowAliases) {
    if (Object.prototype.hasOwnProperty.call(mapping, flowAlias)) {
      continue;
    }
    const target = normalizedSelectedAliases.find((alias) => !usedSelectedAliases.has(alias));
    if (target) {
      mapping[flowAlias] = target;
      usedSelectedAliases.add(target);
    }
  }

  return mapping;
}

function uniqueSortedAliases(values: unknown[]): string[] {
  return Array.from(new Set((Array.isArray(values) ? values : [])
    .map((alias) => String(alias ?? '').trim())
    .filter(Boolean)))
    .sort();
}

export interface RepositoryMappingState {
  flowAliases: string[];
  selectedAliases: string[];
  selectedNonPrimaryAliases: string[];
  effectiveMapping: Record<string, string>;
  missingFlowAliases: string[];
  invalidTargets: string[];
  duplicateTargets: string[];
  contextOnlyAliases: string[];
  launchable: boolean;
}

export function buildRepositoryMappingState({
  flowAliases,
  selectedAliases,
  mapping,
}: {
  flowAliases: unknown[];
  selectedAliases: unknown[];
  mapping?: Record<string, unknown> | null;
}): RepositoryMappingState {
  const normalizedFlowAliases = uniqueAliases(flowAliases);
  const normalizedSelectedAliases = uniqueAliases(selectedAliases);
  const selectedAliasSet = new Set(normalizedSelectedAliases);
  const normalizedMapping = mapping && typeof mapping === 'object' ? mapping as Record<string, unknown> : {};
  const defaultMapping = buildRepositoryAliasMapping({
    flowAliases: normalizedFlowAliases,
    selectedAliases: normalizedSelectedAliases,
  }) || {};

  const effectiveMapping: Record<string, string> = {};
  const missingFlowAliases: string[] = [];
  const invalidTargets: string[] = [];
  const targetCounts = new Map<string, number>();

  normalizedFlowAliases.forEach((flowAlias) => {
    const hasExplicitTarget = Object.prototype.hasOwnProperty.call(normalizedMapping, flowAlias);
    const explicitTarget = String(normalizedMapping[flowAlias] ?? '').trim();
    const target = hasExplicitTarget ? explicitTarget : (defaultMapping[flowAlias] ?? '');
    if (!target) {
      missingFlowAliases.push(flowAlias);
      return;
    }
    if (!selectedAliasSet.has(target)) {
      invalidTargets.push(target);
      missingFlowAliases.push(flowAlias);
      return;
    }
    effectiveMapping[flowAlias] = target;
    targetCounts.set(target, (targetCounts.get(target) ?? 0) + 1);
  });

  const duplicateTargets = Array.from(targetCounts.entries())
    .filter(([, count]) => count > 1)
    .map(([target]) => target)
    .sort();
  const mappedTargets = new Set(Object.values(effectiveMapping));
  const contextOnlyAliases = normalizedSelectedAliases
    .filter((alias) => !mappedTargets.has(alias));

  return {
    flowAliases: normalizedFlowAliases,
    selectedAliases: normalizedSelectedAliases,
    selectedNonPrimaryAliases: normalizedSelectedAliases,
    effectiveMapping,
    missingFlowAliases,
    invalidTargets: uniqueSortedAliases(invalidTargets),
    duplicateTargets,
    contextOnlyAliases,
    launchable: missingFlowAliases.length === 0
      && invalidTargets.length === 0
      && duplicateTargets.length === 0,
  };
}

/**
 * Прун устаревших override'ов (flow-alias вне драфта, таргет вне выбора) + заполнение
 * пропусков дефолтами без коллизий с выжившими override'ами: таргет занят → следующий
 * свободный репозиторий (identity-совпадение приоритетно). Иначе merge после
 * deselect/reselect репо собирает mapping с дублем таргета.
 *
 * Идемпотентен; при семантически неизменном результате возвращает исходный объект
 * (ту же ссылку) — setState-апдейтеры получают React-bailout по Object.is.
 */
export function mergeRepositoryAliasMappingForSelection(args: {
  flowAliases: string[];
  selectedAliases: string[];
  mapping: RepositoryAliasMapping;
}): RepositoryAliasMapping {
  const { flowAliases, selectedAliases, mapping } = args;
  const normalizedSelected = uniqueAliases(selectedAliases);
  const selectedAliasSet = new Set(normalizedSelected);
  const flowAliasSet = new Set(uniqueAliases(flowAliases));

  const next: Record<string, string> = {};
  for (const [rawFlowAlias, rawProjectAlias] of Object.entries(mapping || {})) {
    const flowAlias = String(rawFlowAlias || '').trim();
    const projectAlias = String(rawProjectAlias ?? '').trim();
    if (flowAlias && flowAliasSet.has(flowAlias) && (!projectAlias || selectedAliasSet.has(projectAlias))) {
      next[flowAlias] = projectAlias;
    }
  }

  const usedTargets = new Set(Object.values(next));
  for (const flowAlias of flowAliasSet) {
    if (Object.prototype.hasOwnProperty.call(next, flowAlias)) continue;
    const candidate = normalizedSelected.find((alias) => alias === flowAlias && !usedTargets.has(alias))
      ?? normalizedSelected.find((alias) => !usedTargets.has(alias));
    if (candidate) {
      next[flowAlias] = candidate;
      usedTargets.add(candidate);
    }
  }

  // No-op merge → исходная ссылка (bailout), иначе свежий объект.
  const previousEntries = Object.entries(mapping || {});
  if (previousEntries.length === Object.keys(next).length
    && previousEntries.every(([flowAlias, projectAlias]) => (
      Object.prototype.hasOwnProperty.call(next, flowAlias)
      && next[flowAlias] === String(projectAlias ?? '').trim()
    ))
  ) {
    return mapping;
  }
  return next;
}
