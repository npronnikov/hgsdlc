/**
 * Чистые хелперы product-pipeline (без state/React): нормализация flow-node-meta,
 * кодирование, форматирование статусов/длительностей, gate-лейблы.
 * Вынесены из useProductPipeline, чтобы разрядить god-хук (05-decision §2.1/R1).
 */
import { parse as parseYaml } from 'yaml';

export const HUMAN_GATE_KINDS = ['human_input', 'human_approval', 'ai_clarification'];

export interface FlowNodeMeta {
  titleById: Record<string, string>;
  nodeOrder: string[];
}

export function encodeBase64Utf8(value: string): string {
  const bytes = new TextEncoder().encode(value);
  let binary = '';
  bytes.forEach((byte) => {
    binary += String.fromCharCode(byte);
  });
  return btoa(binary);
}

export function buildFlowNodeMetaFromNodes(rawNodes: unknown): FlowNodeMeta {
  const nodes = Array.isArray(rawNodes) ? rawNodes : [];
  const titleById: Record<string, string> = {};
  const nodeOrder: string[] = [];
  for (const node of nodes) {
    const n = node as { id?: string; title?: string; name?: string };
    const nodeId = n?.id;
    if (!nodeId) {
      continue;
    }
    titleById[nodeId] = n?.title || n?.name || nodeId;
    nodeOrder.push(nodeId);
  }
  return { titleById, nodeOrder };
}

export function buildFlowNodeMeta(flowYaml: string | null | undefined): FlowNodeMeta {
  if (!flowYaml) {
    return { titleById: {}, nodeOrder: [] };
  }
  try {
    const parsed = parseYaml(flowYaml) as { nodes?: unknown } | null;
    return buildFlowNodeMetaFromNodes(parsed?.nodes);
  } catch {
    return { titleById: {}, nodeOrder: [] };
  }
}

export function resolveGateActionLabel(gateKind: string): string {
  return gateKind === 'human_input' ? 'input' : 'approval';
}

export function formatGateAssigneeRoleCopy(role: string, descriptors?: Array<{ id: string; label: string }>): string {
  const id = String(role || '').trim();
  return descriptors?.find((descriptor) => descriptor.id === id)?.label || id;
}

export function formatRunStatusLabel(status: string | undefined | null): string {
  return String(status || 'unknown')
    .replace(/_/g, ' ')
    .replace(/\b\w/g, (m) => m.toUpperCase());
}

export function formatElapsedDuration(totalSeconds: number): string {
  const safeSeconds = Math.max(0, Math.floor(Number(totalSeconds) || 0));
  if (safeSeconds < 60) {
    return `${safeSeconds}s`;
  }
  const hours = Math.floor(safeSeconds / 3600);
  const minutes = Math.floor((safeSeconds % 3600) / 60);
  const seconds = safeSeconds % 60;
  if (hours > 0) {
    return `${hours}h ${String(minutes).padStart(2, '0')}m`;
  }
  return `${minutes}m ${String(seconds).padStart(2, '0')}s`;
}
