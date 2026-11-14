/**
 * runLaunchHelpers — чистые хелперы для RunLaunch.
 *
 * Вынесены из god-хука useRunLaunch: parseFlowSnapshot/normalizeAgent и
 * repository-alias mapping helpers. Чистые функции, без зависимостей от state/form,
 * поэтому их могут импортировать sibling-хуки без циклической зависимости.
 */

import { parse as parseYaml } from 'yaml';
import { buildRepositoryAliasMapping } from '@domains/runtime/lib';
import type {
  ParsedFlowYaml,
  RepositoryAliasMapping,
} from '../model';

export const EMPTY_LAUNCH_CONFIG_SNAPSHOT = null;

export function normalizeAgent(value: unknown): string | null {
  const normalized = String(value || '').trim().toLowerCase();
  return normalized || null;
}

export function parseFlowSnapshot(flowYaml: unknown): ParsedFlowYaml {
  if (!flowYaml) {
    return { snapshot: null, rawNodes: [] };
  }
  try {
    const parsed = parseYaml(String(flowYaml)) as
      | {
          nodes?: unknown[];
          groups?: import('../../lib/types').FlowGroup[];
          env_fields?: import('@shared/lib/envVariables').EnvField[];
          start_node_id?: string;
          startNodeId?: string;
          multirepository?: boolean;
        }
      | null;
    const rawNodes = Array.isArray(parsed?.nodes)
      ? (parsed.nodes as Record<string, unknown>[])
      : [];
    if (rawNodes.length === 0) {
      return { snapshot: null, rawNodes: [] };
    }
    return {
      snapshot: {
        start_node_id: parsed?.start_node_id || parsed?.startNodeId || '',
        multirepository: Boolean(parsed?.multirepository),
        nodes: rawNodes,
        ...(parsed?.groups ? { groups: parsed.groups } : {}),
        ...(parsed?.env_fields ? { env_fields: parsed.env_fields } : {}),
      },
      rawNodes,
    };
  } catch {
    return { snapshot: null, rawNodes: [] };
  }
}

export function buildDefaultRepositoryAliasMapping(
  flowAliases: string[],
  selectedAliases: string[],
): RepositoryAliasMapping {
  return buildRepositoryAliasMapping({ flowAliases, selectedAliases }) || {};
}

// Реализация живёт в @domains/runtime/lib (рядом с buildRepositoryAliasMapping):
// коллизоноустойчивый merge нужен нескольким доменам (run-launch, flow-debug), а не
// только этой фиче. Ре-экспорт оставлен для внутренних импортов.
export { mergeRepositoryAliasMappingForSelection } from '@domains/runtime/lib';

export { repositoryAliases as defaultRepositoryAliasesForFlow } from '@domains/project/pipeline';
