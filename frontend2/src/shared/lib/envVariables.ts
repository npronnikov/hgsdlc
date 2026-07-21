/**
 * Чистые функции для env-переменных run/debug-run. Порт 1:1 из
 * frontend/src/utils/envVariables.js (43 строки).
 *
 * Лежит в @shared/lib (не в домене flow-editor), потому что используется 3+ доменами
 * (flow-editor/debug, runtime/run-launch, runtime/schedule) — правило «3+ домена → shared»
 * (05-decision.md §5.7). В v1 это был utils/envVariables.js, при миграции сабагент D
 * положил в flow-editor/lib, что создало 9 cross-domain связей runtime→flow-editor.
 */

type RawNode = Record<string, unknown> | null | undefined;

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
      if (g !== undefined) {
        required.add(g);
      }
    }
    for (const match of instruction.matchAll(bracket)) {
      const g = match[1] ?? match[2];
      if (g !== undefined) {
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
