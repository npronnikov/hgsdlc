import { parse as parseYaml } from 'yaml';

const PROJECT_SCOPE = 'project';
const PATH_FIELDS = ['execution_context', 'expected_mutations', 'produced_artifacts'];

function normalizeScope(value) {
  return String(value || '').trim().toLowerCase();
}

function parseFlow(flow) {
  if (!flow) {
    return null;
  }
  if (flow.flow_yaml) {
    try {
      return parseYaml(flow.flow_yaml);
    } catch (_) {
      return flow;
    }
  }
  return flow;
}

function collectAlias(path, aliases) {
  const normalized = String(path || '').trim();
  const colon = normalized.indexOf(':');
  if (colon <= 0 || colon >= normalized.length - 1) {
    return;
  }
  aliases.add(normalized.slice(0, colon));
}

export function extractFlowRepositoryAliases(flow) {
  const parsed = parseFlow(flow);
  if (!parsed?.multirepository || !Array.isArray(parsed.nodes)) {
    return [];
  }
  const aliases = new Set();
  for (const node of parsed.nodes) {
    for (const field of PATH_FIELDS) {
      const entries = Array.isArray(node?.[field]) ? node[field] : [];
      for (const entry of entries) {
        if (normalizeScope(entry?.scope) === PROJECT_SCOPE) {
          collectAlias(entry?.path, aliases);
        }
      }
    }
  }
  return Array.from(aliases);
}

function uniqueAliases(values) {
  return Array.from(new Set((Array.isArray(values) ? values : [])
    .map((alias) => String(alias || '').trim())
    .filter(Boolean)));
}

export function buildRepositoryAliasMapping({ flowAliases, selectedAliases }) {
  const normalizedFlowAliases = uniqueAliases(flowAliases);
  const normalizedSelectedAliases = uniqueAliases(selectedAliases);
  if (normalizedSelectedAliases.length < normalizedFlowAliases.length) {
    return null;
  }
  const selectedAliasSet = new Set(normalizedSelectedAliases);
  const usedSelectedAliases = new Set();
  const mapping = {};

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

function uniqueSortedAliases(values) {
  return Array.from(new Set((Array.isArray(values) ? values : [])
    .map((alias) => String(alias || '').trim())
    .filter(Boolean)))
    .sort();
}

export function buildRepositoryMappingState({ flowAliases, selectedAliases, mapping }) {
  const normalizedFlowAliases = uniqueAliases(flowAliases);
  const normalizedSelectedAliases = uniqueAliases(selectedAliases);
  const selectedAliasSet = new Set(normalizedSelectedAliases);
  const normalizedMapping = mapping && typeof mapping === 'object' ? mapping : {};
  const defaultMapping = buildRepositoryAliasMapping({
    flowAliases: normalizedFlowAliases,
    selectedAliases: normalizedSelectedAliases,
  }) || {};

  const effectiveMapping = {};
  const missingFlowAliases = [];
  const invalidTargets = [];
  const targetCounts = new Map();

  for (const flowAlias of normalizedFlowAliases) {
    const hasExplicitTarget = Object.prototype.hasOwnProperty.call(normalizedMapping, flowAlias);
    const explicitTarget = String(normalizedMapping[flowAlias] ?? '').trim();
    const target = hasExplicitTarget ? explicitTarget : (defaultMapping[flowAlias] || '');
    if (!target) {
      missingFlowAliases.push(flowAlias);
      continue;
    }
    if (!selectedAliasSet.has(target)) {
      invalidTargets.push(target);
      missingFlowAliases.push(flowAlias);
      continue;
    }
    effectiveMapping[flowAlias] = target;
    targetCounts.set(target, (targetCounts.get(target) || 0) + 1);
  }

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
