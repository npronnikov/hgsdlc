import { MarkerType } from 'reactflow';
import dagre from 'dagre';
import { toNodeData } from './flowSerializer.js';

// Must match the rendered `.flow-node` box (fixed width + clamped 2-line title) so dagre reserves
// exactly the space a node occupies — otherwise wide nodes overlap their neighbours in LR layout.
const NODE_WIDTH = 300;
const NODE_HEIGHT = 104;

function alignNodesOnAxis(nodes, direction) {
  if (nodes.length === 0) {
    return nodes;
  }

  if (direction === 'LR') {
    const baselineY = nodes[0].position.y;
    return nodes.map((node) => ({
      ...node,
      position: {
        ...node.position,
        y: baselineY,
      },
    }));
  }

  const baselineX = nodes[0].position.x;
  return nodes.map((node) => ({
    ...node,
    position: {
      ...node.position,
      x: baselineX,
    },
  }));
}

function buildEdgesFromSnapshot(nodes) {
  const edges = [];
  const nodeIds = new Set(nodes.map((n) => n.id));

  const addEdge = (source, target, label, routeType) => {
    if (!source || !target || !nodeIds.has(target)) return;
    edges.push({
      id: `${source}-${target}-${label}`,
      source,
      target,
      label,
      type: 'flowEdge',
      markerEnd: { type: MarkerType.ArrowClosed },
      className: `edge-${routeType}`,
      data: { label, routeType },
    });
  };

  nodes.forEach((node) => {
    const d = node.data || {};
    if (d.onSuccess) addEdge(node.id, d.onSuccess, 'on_success', 'main');
    if (d.onFailure) addEdge(node.id, d.onFailure, 'on_failure', 'outcome');
    if (d.onSubmit) addEdge(node.id, d.onSubmit, 'on_submit', 'main');
    if (d.onApprove) addEdge(node.id, d.onApprove, 'on_approve', 'main');
    if (d.onRework?.transition) addEdge(node.id, d.onRework.transition, 'on_rework', 'rework');
    if (Array.isArray(d.customHandlers)) {
      d.customHandlers.forEach((handler) => {
        if (!handler?.name || !handler?.transition) return;
        addEdge(node.id, handler.transition, handler.name, 'custom');
      });
    }
  });

  return edges;
}

function layoutWithDagre(nodes, edges, direction = 'LR') {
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
    const layout = graph.node(node.id);
    return {
      ...node,
      position: {
        x: layout.x - NODE_WIDTH / 2,
        y: layout.y - NODE_HEIGHT / 2,
      },
    };
  });

  return alignNodesOnAxis(laidOutNodes, direction);
}

export function buildFlowLayout(flowSnapshot, direction = 'LR') {
  if (!flowSnapshot || !Array.isArray(flowSnapshot.nodes)) {
    return { nodes: [], edges: [] };
  }

  const startNodeId = flowSnapshot.start_node_id || flowSnapshot.startNodeId || '';
  const rawNodes = flowSnapshot.nodes;

  const rfNodes = rawNodes.map((node, index) => ({
    id: node.id || `node-${index}`,
    type: 'flowNode',
    position: { x: index * 240, y: 0 },
    data: {
      ...toNodeData(node, node.id === startNodeId),
      edgeDirection: direction,
    },
  }));

  const edges = buildEdgesFromSnapshot(rfNodes);
  const laidOutNodes = rfNodes.length > 0 ? layoutWithDagre(rfNodes, edges, direction) : rfNodes;

  return { nodes: laidOutNodes, edges };
}
