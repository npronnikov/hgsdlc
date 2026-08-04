/**
 * Dagre-layout flow-snapshot для LiveGraph (preview, debug).
 * Порт 1:1 из frontend/src/utils/flowLayout.js (84 строки) + TS-типы.
 */

import dagre from 'dagre';

import { buildEdges, toNodeData } from './flowSerializer';
import type { FlowGraphNode, FlowGraphEdge, FlowSnapshot, EdgeDirection } from './types';

// Must match the rendered `.flow-node` box (fixed width + clamped 2-line title) so dagre reserves
// exactly the space a node occupies — otherwise wide nodes overlap their neighbours in LR layout.
const NODE_WIDTH = 300;
const NODE_HEIGHT = 104;

type NodeWithPos = FlowGraphNode;

function alignNodesOnAxis(nodes: NodeWithPos[], direction: EdgeDirection): NodeWithPos[] {
  if (nodes.length === 0) {
    return nodes;
  }

  if (direction === 'LR') {
    const baselineY = nodes[0]!.position.y;
    return nodes.map((node) => ({
      ...node,
      position: {
        ...node.position,
        y: baselineY,
      },
    }));
  }

  const baselineX = nodes[0]!.position.x;
  return nodes.map((node) => ({
    ...node,
    position: {
      ...node.position,
      x: baselineX,
    },
  }));
}

function layoutWithDagre(
  nodes: FlowGraphNode[],
  edges: FlowGraphEdge[],
  direction: EdgeDirection = 'LR',
): FlowGraphNode[] {
  const graph = new dagre.graphlib.Graph();
  graph.setDefaultEdgeLabel(() => ({}));
  graph.setGraph({ rankdir: direction, nodesep: 70, ranksep: 170 });

  nodes.forEach((node) => {
    graph.setNode(node.id, { width: NODE_WIDTH, height: NODE_HEIGHT });
  });
  edges.forEach((edge) => {
    graph.setEdge(edge.source, edge.target);
  });
  dagre.layout(graph);

  const laidOutNodes = nodes.map((node) => {
    const layout = graph.node(node.id) as { x: number; y: number };
    return {
      ...node,
      position: {
        x: Number(layout?.x ?? 0) - NODE_WIDTH / 2,
        y: Number(layout?.y ?? 0) - NODE_HEIGHT / 2,
      },
    };
  });

  return alignNodesOnAxis(laidOutNodes, direction);
}

type SnapshotNode = Record<string, unknown>;

export function buildFlowLayout(
  flowSnapshot: FlowSnapshot | null | undefined,
  direction: EdgeDirection = 'LR',
): { nodes: FlowGraphNode[]; edges: FlowGraphEdge[] } {
  if (!flowSnapshot || !Array.isArray(flowSnapshot.nodes)) {
    return { nodes: [], edges: [] };
  }

  const startNodeId = (flowSnapshot.start_node_id ?? flowSnapshot.startNodeId ?? '') as string;
  const rawNodes = flowSnapshot.nodes as SnapshotNode[];

  const rfNodes: FlowGraphNode[] = rawNodes.map((node, index) => ({
    id: String(node.id ?? `node-${index}`),
    type: 'flowNode',
    position: { x: index * 240, y: 0 },
    data: {
      ...toNodeData(node, String(node.id ?? '') === startNodeId),
      edgeDirection: direction,
    },
  }));

  const edges = buildEdges(rfNodes);
  const laidOutNodes = rfNodes.length > 0 ? layoutWithDagre(rfNodes, edges, direction) : rfNodes;

  return { nodes: laidOutNodes, edges };
}
