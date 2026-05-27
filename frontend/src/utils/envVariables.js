export function collectRequiredEnvVarsFromNodes(nodes = []) {
  const required = new Set();
  const dot = /\benv\.([A-Za-z_][A-Za-z0-9_]*)/g;
  const bracket = /\benv\[(?:"([^"]+)"|'([^']+)')\]/g;

  nodes.forEach((node) => {
    const kind = String(node?.type || node?.node_kind || '').trim().toLowerCase();
    if (kind !== 'ai') {
      return;
    }
    const instruction = String(node?.instruction || '');
    for (const match of instruction.matchAll(dot)) {
      required.add(match[1]);
    }
    for (const match of instruction.matchAll(bracket)) {
      required.add(match[1] || match[2]);
    }
  });

  return [...required].sort((a, b) => a.localeCompare(b));
}

export function buildEnvObject(values = {}) {
  const result = {};
  Object.entries(values || {}).forEach(([key, value]) => {
    const normalizedKey = String(key || '').trim();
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
