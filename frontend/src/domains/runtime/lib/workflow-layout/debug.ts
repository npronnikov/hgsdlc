import type { FlowGraphEdge, FlowGraphNode } from '../types';

export function isWorkflowLayoutDebugEnabled(search?: string): boolean {
  const meta = import.meta as ImportMeta & { env?: { DEV?: boolean } };
  if (meta.env?.DEV !== true) {
    return false;
  }
  const resolvedSearch = search ?? (typeof window === 'undefined' ? '' : window.location.search);
  return new URLSearchParams(resolvedSearch).get('flowLayoutDebug') === '1';
}

export function logWorkflowLayoutDebug(
  nodes: FlowGraphNode[],
  edges: FlowGraphEdge[],
  enabled = isWorkflowLayoutDebugEnabled(),
): void {
  if (!enabled) {
    return;
  }

  console.table([
    ...nodes.map((node) => ({
      item: 'node',
      id: node.id,
      rank: node.data?.workflowRank ?? '',
      routing: '',
      layout: '',
      requestedRouting: '',
      semantic: '',
      side: '',
      lane: '',
    })),
    ...edges.map((edge) => ({
      item: 'edge',
      id: edge.id,
      rank: `${edge.data?.sourceRank ?? ''}->${edge.data?.targetRank ?? ''}`,
      routing: edge.data?.routingKind ?? '',
      layout: edge.data?.layoutKind ?? '',
      requestedRouting: edge.data?.classifiedRoutingKind ?? '',
      semantic: edge.data?.semantic ?? '',
      side: edge.data?.feedbackSide ?? '',
      lane: edge.data?.feedbackLane ?? '',
    })),
  ]);
}
