/**
 * Чистые функции для env-переменных run/debug-run.
 *
 * Лежит в @shared/lib (не в домене runtime), потому что используется 3+ доменами
 * (runtime/flow-debug, runtime/run-launch, runtime/schedule) — правило «3+ домена → shared»
 * (05-decision.md §5.7).
 */

type RawNode = Record<string, unknown> | null | undefined;

/** Optional YAML display metadata. It never supplies values or adds required inputs. */
export interface EnvField {
  key: string;
  title: string;
  description?: string;
}

export function envVariableLabel(fields: EnvField[] | null | undefined, key: string): string {
  const title = Array.isArray(fields) ? fields.find((field) => field?.key === key)?.title : undefined;
  return typeof title === 'string' && title.trim() ? title.trim() : `env.${key}`;
}

export function envVariableDescription(fields: EnvField[] | null | undefined, key: string): string | undefined {
  const description = Array.isArray(fields) ? fields.find((field) => field?.key === key)?.description : undefined;
  return typeof description === 'string' ? description.trim() || undefined : undefined;
}

export interface ExternalGateEnvironmentNode {
  node_id: string;
  active_adapters: { id: string; referenced_env_keys?: string[] }[];
}

/** Adapter references are hints, not required fields: only the backend can evaluate fallback. */
export function collectExternalGateEnvKeys(nodes: ExternalGateEnvironmentNode[],
  bindings: Record<string, string> = {}, existingKeys: string[] = []): string[] {
  const keys = new Set<string>();
  const existing = new Set(existingKeys);
  for (const node of nodes) {
    const selectedId = bindings[node.node_id];
    const adapter = selectedId ? node.active_adapters.find(item => item.id === selectedId)
      : node.active_adapters.length === 1 ? node.active_adapters[0] : undefined;
    for (const key of adapter?.referenced_env_keys ?? []) {
      if (!existing.has(key)) keys.add(key);
    }
  }
  return [...keys].sort((a, b) => a.localeCompare(b));
}

// LHS <#assign env.X = ...> задаёт переменную, а не требует её (parity AiInstructionEnvVarScanner)
function isAssignLeftSide(instruction: string, matchStart: number): boolean {
  const assignStart = instruction.lastIndexOf('<#assign', matchStart);
  if (assignStart < 0) return false;
  const assignEnd = instruction.indexOf('>', assignStart);
  if (assignEnd < 0 || matchStart > assignEnd) return false;
  const eq = instruction.indexOf('=', assignStart);
  if (eq < 0 || eq > assignEnd) return false;
  return matchStart < eq;
}

export function collectRequiredEnvVarsFromNodes(nodes: RawNode[] = []): string[] {
  const required = new Set<string>();
  const dot = /\benv\.([A-Za-z_][A-Za-z0-9_]*)/g;
  const bracket = /\benv\[(?:"([^"]+)"|'([^']+)')\]/g;

  nodes.forEach((node) => {
    const kind = String(node?.type ?? node?.node_kind ?? '').trim().toLowerCase();
    if (kind !== 'ai') {
      return;
    }
    const instruction = String(node?.instruction ?? '');
    for (const match of instruction.matchAll(dot)) {
      const g = match[1];
      if (g !== undefined && !isAssignLeftSide(instruction, match.index ?? 0)) {
        required.add(g);
      }
    }
    for (const match of instruction.matchAll(bracket)) {
      const g = match[1] ?? match[2];
      if (g !== undefined && !isAssignLeftSide(instruction, match.index ?? 0)) {
        required.add(g);
      }
    }
  });

  return [...required].sort((a, b) => a.localeCompare(b));
}

export function buildEnvObject(values: Record<string, unknown> = {}): Record<string, unknown> {
  const result: Record<string, unknown> = {};
  Object.entries(values ?? {}).forEach(([key, value]) => {
    const normalizedKey = String(key ?? '').trim();
    if (!normalizedKey) {
      return;
    }
    if (typeof value === 'string') {
      const normalizedValue = value.trim();
      if (!normalizedValue) {
        return;
      }
      result[normalizedKey] = normalizedValue;
      return;
    }
    if (value !== undefined && value !== null) {
      result[normalizedKey] = value;
    }
  });
  return result;
}
