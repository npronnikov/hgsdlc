/**
 * runLaunchHelpers — чистые хелперы для RunLaunch.
 *
 * Вынесены из god-хука useRunLaunch: parseFlowSnapshot/normalizeAgent и
 * repository-alias mapping helpers. Чистые функции, без зависимостей от state/form,
 * поэтому их могут импортировать sibling-хуки без циклической зависимости.
 */

import { parse as parseYaml } from 'yaml';
import {
  repositoryAliases,
  type PipelineProject,
} from '@domains/project/pipeline';
import { buildRepositoryAliasMapping } from '@domains/flow-editor/lib';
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

export function mergeRepositoryAliasMappingForSelection(args: {
  flowAliases: string[];
  selectedAliases: string[];
  mapping: RepositoryAliasMapping;
}): RepositoryAliasMapping {
  const { flowAliases, selectedAliases, mapping } = args;
  const selectedAliasSet = new Set(
    selectedAliases.map((alias) => String(alias || '').trim()).filter(Boolean),
  );
  const flowAliasSet = new Set(
    flowAliases.map((alias) => String(alias || '').trim()).filter(Boolean),
  );
  const next = Object.fromEntries(
    Object.entries(mapping || {})
      .map(([flowAlias, projectAlias]) => [
        String(flowAlias || '').trim(),
        String(projectAlias ?? '').trim(),
      ])
      .filter(
        ([flowAlias, projectAlias]) =>
          flowAlias &&
          flowAliasSet.has(flowAlias) &&
          (!projectAlias || selectedAliasSet.has(projectAlias)),
      ),
  );
  for (const [flowAlias, projectAlias] of Object.entries(
    buildDefaultRepositoryAliasMapping(flowAliases, selectedAliases),
  )) {
    if (!Object.prototype.hasOwnProperty.call(next, flowAlias)) {
      next[flowAlias] = projectAlias;
    }
  }
  return next;
}

export function defaultRepositoryAliasesForFlow(
  project: PipelineProject | null | undefined,
): string[] {
  const aliases = repositoryAliases(project);
  return aliases.length === 0 ? [] : aliases;
}
