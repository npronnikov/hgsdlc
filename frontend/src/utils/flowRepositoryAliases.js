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
  return Array.from(aliases).sort();
}

export function buildRepositoryAliasMapping({ flowAliases, selectedAliases }) {
  const flowAliasSet = new Set((Array.isArray(flowAliases) ? flowAliases : [])
    .map((alias) => String(alias || '').trim())
    .filter(Boolean));
  const selectedAliasSet = new Set((Array.isArray(selectedAliases) ? selectedAliases : [])
    .map((alias) => String(alias || '').trim())
    .filter((alias) => alias && alias !== 'main'));
  if (flowAliasSet.size !== selectedAliasSet.size) {
    return null;
  }
  for (const alias of flowAliasSet) {
    if (!selectedAliasSet.has(alias)) {
      return null;
    }
  }
  return Object.fromEntries(Array.from(flowAliasSet).sort().map((alias) => [alias, alias]));
}
