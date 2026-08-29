/** Converts a flow snapshot into deterministic nodes for asynchronous ELK layout. */

import { toNodeData } from './flowSerializer';
import type { FlowGraphNode, FlowSnapshot, EdgeDirection } from './types';

type SnapshotNode = Record<string, unknown>;

export function buildFlowGraphSeed(
  flowSnapshot: FlowSnapshot | null | undefined,
  direction: EdgeDirection = 'LR',
): FlowGraphNode[] {
  if (!flowSnapshot || !Array.isArray(flowSnapshot.nodes)) {
    return [];
  }

  const startNodeId = (flowSnapshot.start_node_id ?? flowSnapshot.startNodeId ?? '') as string;
  const rawNodes = flowSnapshot.nodes as SnapshotNode[];

  const rfNodes: FlowGraphNode[] = rawNodes.map((node, index) => ({
    id: String(node.id ?? `node-${index}`),
    type: 'flowNode',
    position: direction === 'LR'
      ? { x: index * 360, y: 0 }
      : { x: 0, y: index * 164 },
    data: {
      ...toNodeData(node, String(node.id ?? '') === startNodeId),
      edgeDirection: direction,
    },
  }));

  return rfNodes;
}
