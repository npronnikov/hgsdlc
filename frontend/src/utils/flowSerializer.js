import { MarkerType } from 'reactflow';
import { isMap, isScalar, isSeq, parse as parseYaml, parseDocument } from 'yaml';
import dagre from 'dagre';

export const DEFAULT_REWORK = {
  transition: '',
  maxLoopCount: null,
  keepChanges: null,
  sessionPolicy: '',
};
export const DEFAULT_AI_ROUTING_TYPE = 'static';
const EDITOR_NODE_WIDTH = 300;
const EDITOR_NODE_HEIGHT = 104;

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

function layoutEditorNodes(nodes, direction = 'TB') {
  if (nodes.length === 0) {
    return nodes;
  }

  const nodesWithDirection = nodes.map((node) => ({
    ...node,
    data: {
      ...node.data,
      edgeDirection: direction,
    },
  }));
  const edges = buildEdges(nodesWithDirection);
  const graph = new dagre.graphlib.Graph();
  graph.setDefaultEdgeLabel(() => ({}));
  graph.setGraph({ rankdir: direction, nodesep: 80, ranksep: 140 });
  nodesWithDirection.forEach((node) => {
    graph.setNode(node.id, { width: EDITOR_NODE_WIDTH, height: EDITOR_NODE_HEIGHT });
  });
  edges.forEach((edge) => {
    graph.setEdge(edge.source, edge.target);
  });
  dagre.layout(graph);

  const laidOutNodes = nodesWithDirection.map((node) => {
    const layout = graph.node(node.id);
    return {
      ...node,
      position: {
        x: layout.x - EDITOR_NODE_WIDTH / 2,
        y: layout.y - EDITOR_NODE_HEIGHT / 2,
      },
    };
  });

  return alignNodesOnAxis(laidOutNodes, direction);
}

function extractHandlerTransition(raw) {
  if (!raw) return '';
  if (typeof raw === 'string') return raw;
  if (typeof raw === 'object' && !Array.isArray(raw)) return raw.transition || '';
  return '';
}

function extractHandlerMaxLoopCount(raw) {
  if (!raw || typeof raw !== 'object' || Array.isArray(raw)) return null;
  const rawMlc = raw.max_loop_count ?? raw.maxLoopCount;
  if (rawMlc == null) return null;
  const maxLoopCount = Number(rawMlc);
  return Number.isInteger(maxLoopCount) && maxLoopCount > 0 ? maxLoopCount : null;
}

function normalizeHandlerName(name) {
  const raw = String(name || '').trim();
  if (!raw) return '';
  return raw.startsWith('on_') ? raw : `on_${raw}`;
}

function extractCustomHandlers(node) {
  const entries = [];
  if (!node || typeof node !== 'object' || Array.isArray(node)) {
    return entries;
  }
  Object.entries(node).forEach(([key, value]) => {
    if (!key.startsWith('on_')) return;
    if (['on_success', 'on_failure', 'on_submit', 'on_approve', 'on_rework'].includes(key)) return;
    if (!value || typeof value !== 'object' || Array.isArray(value)) return;
    entries.push({
      name: normalizeHandlerName(key),
      transition: value.transition || '',
      maxLoopCount: Number.isInteger(value.max_loop_count) ? value.max_loop_count : null,
      sessionPolicy: value.session_policy || '',
      keepChanges: typeof (value.keep_changes ?? value.keepChanges) === 'boolean'
        ? (value.keep_changes ?? value.keepChanges)
        : null,
    });
  });
  return entries.sort((a, b) => a.name.localeCompare(b.name));
}

export function addParallelEdgeMetadata(edges) {
  const groups = new Map();

  edges.forEach((edge) => {
    const key = `${edge.source}::${edge.target}`;
    if (!groups.has(key)) {
      groups.set(key, []);
    }
    groups.get(key).push(edge);
  });

  groups.forEach((group) => {
    group.forEach((edge, index) => {
      edge.data = {
        ...edge.data,
        parallelEdgeIndex: index,
        parallelEdgeCount: group.length,
      };
    });
  });

  return edges;
}

function getEdgeDirection(nodes) {
  return nodes.find((node) => node?.data?.edgeDirection)?.data.edgeDirection || 'TB';
}

function buildNodeRankMap(nodes, direction) {
  const axis = direction === 'LR' ? 'x' : 'y';
  const axisValues = nodes.map((node) => Number(node?.position?.[axis]));
  const hasDistinctAxisValues = new Set(axisValues.filter(Number.isFinite)).size > 1;
  const ranks = new Map();

  nodes.forEach((node, index) => {
    const axisValue = axisValues[index];
    ranks.set(node.id, hasDistinctAxisValues && Number.isFinite(axisValue) ? axisValue : index);
  });

  return ranks;
}

export function addLoopBackEdgeMetadata(edges, nodes) {
  const direction = getEdgeDirection(nodes);
  const ranks = buildNodeRankMap(nodes, direction);
  const loopBackEdges = edges.filter((edge) => {
    const sourceRank = ranks.get(edge.source);
    const targetRank = ranks.get(edge.target);
    return Number.isFinite(sourceRank) && Number.isFinite(targetRank) && sourceRank > targetRank;
  });

  loopBackEdges.forEach((edge, index) => {
    edge.data = {
      ...edge.data,
      loopBackEdgeIndex: index,
      loopBackEdgeCount: loopBackEdges.length,
    };
  });

  return edges;
}

export function buildEdges(nodes) {
  const edges = [];
  const nodeIds = new Set(nodes.map((node) => node.id));
  const addEdge = (source, target, label, routeType) => {
    if (!source || !target || !nodeIds.has(target)) {
      return;
    }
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
    const data = node.data || {};
    if (data.onSuccess) {
      addEdge(node.id, data.onSuccess, 'on_success', 'main');
    }
    if (data.onFailure) {
      addEdge(node.id, data.onFailure, 'on_failure', 'outcome');
    }
    if (data.onSubmit) {
      addEdge(node.id, data.onSubmit, 'on_submit', 'main');
    }
    if (data.onApprove) {
      addEdge(node.id, data.onApprove, 'on_approve', 'main');
    }
    if (data.onRework && data.onRework.transition) {
      addEdge(node.id, data.onRework.transition, 'on_rework', 'rework');
    }
    if (Array.isArray(data.customHandlers)) {
      data.customHandlers.forEach((handler) => {
        if (!handler?.name || !handler?.transition) return;
        addEdge(node.id, handler.transition, handler.name, 'custom');
      });
    }
  });

  return addLoopBackEdgeMetadata(addParallelEdgeMetadata(edges), nodes);
}

export function toNodeData(node, isStart) {
  const kind = node.node_kind || node.nodeKind || node.type || '';
  const rawProducedArtifacts = node.produced_artifacts || node.producedArtifacts || [];
  const producedArtifacts = rawProducedArtifacts.map((artifact) => ({
    ...artifact,
    modifiable: false,
  }));
  const rawRework = node.on_rework || node.onRework || null;
  let onRework = null;
  if (rawRework && typeof rawRework === 'object' && !Array.isArray(rawRework)) {
    const transition = rawRework.transition || rawRework.next_node || rawRework.nextNode || '';
    const rawMlc = rawRework.max_loop_count ?? rawRework.maxLoopCount;
    const maxLoopCount = rawMlc != null ? Number(rawMlc) : null;
    onRework = {
      transition,
      maxLoopCount: Number.isInteger(maxLoopCount) && maxLoopCount > 0 ? maxLoopCount : null,
      keepChanges: typeof (rawRework.keep_changes ?? rawRework.keepChanges) === 'boolean'
        ? (rawRework.keep_changes ?? rawRework.keepChanges)
        : null,
      sessionPolicy: rawRework.session_policy || rawRework.sessionPolicy || '',
    };
  }
  const rawRetryPolicy = node.retry_policy || node.retryPolicy || null;
  const retryPolicy = rawRetryPolicy && typeof rawRetryPolicy === 'object' && !Array.isArray(rawRetryPolicy)
    ? {
      attempts: Number.isInteger(rawRetryPolicy.attempts)
        ? rawRetryPolicy.attempts
        : Number.parseInt(rawRetryPolicy.attempts, 10),
      onErrors: Array.isArray(rawRetryPolicy.on_errors)
        ? rawRetryPolicy.on_errors
        : (Array.isArray(rawRetryPolicy.onErrors) ? rawRetryPolicy.onErrors : []),
    }
    : null;
  const rawRoutingType = (node.routing_type || node.routingType || '').toString().trim().toLowerCase();
  const routingType = rawRoutingType === 'dynamic'
    ? 'dynamic'
    : (kind === 'ai' ? DEFAULT_AI_ROUTING_TYPE : undefined);
  const customHandlers = extractCustomHandlers(node);
  return {
    id: node.id || '',
    title: node.title || '',
    description: node.description || '',
    nodeKind: kind,
    type: kind,
    executionContext: (node.execution_context || node.executionContext || []).map((entry) => {
      if (!entry || typeof entry !== 'object') {
        return { type: 'artifact_ref', required: true, scope: 'run', path: '', transfer_mode: 'by_ref' };
      }
      return {
        ...entry,
        transfer_mode: entry.transfer_mode || 'by_ref',
        modifiable: kind === 'human_input'
          ? (typeof entry.modifiable === 'boolean' ? entry.modifiable : true)
          : entry.modifiable,
      };
    }),
    instruction: node.instruction || '',
    model: node.model || '',
    retryPolicy,
    routingType,
    customHandlers,
    skillRefs: node.skill_refs || node.skillRefs || [],
    subagentRefs: node.subagent_refs || node.subagentRefs || [],
    mcpRefs: node.mcp_refs || node.mcpRefs || [],
    allowedRoles: node.allowed_roles || node.allowedRoles || [],
    responseSchema: node.response_schema ? JSON.stringify(node.response_schema, null, 2) : '',
    producedArtifacts,
    expectedMutations: (node.expected_mutations || node.expectedMutations || []).map((mutation) => ({
      ...mutation,
      node_id: mutation?.node_id || mutation?.nodeId || '',
    })),
    onSuccess: extractHandlerTransition(node.on_success || node.onSuccess),
    onSuccessMaxLoopCount: extractHandlerMaxLoopCount(node.on_success || node.onSuccess),
    onFailure: extractHandlerTransition(node.on_failure || node.onFailure),
    onSubmit: extractHandlerTransition(node.on_submit || node.onSubmit),
    onApprove: extractHandlerTransition(node.on_approve || node.onApprove),
    onRework: onRework || { ...DEFAULT_REWORK },
    isStart: !!isStart,
    isTerminal: kind === 'terminal',
  };
}

function layoutNodes(rawNodes, startNodeId, direction = 'TB') {
  const nodes = rawNodes.map((node, index) => ({
    id: node.id || `node-${index + 1}`,
    type: 'flowNode',
    position: { x: index * 220, y: 0 },
    data: {
      ...toNodeData(node, node.id === startNodeId),
      edgeDirection: direction,
    },
  }));
  return layoutEditorNodes(nodes, direction);
}

export function relayoutEditorNodes(nodes, direction = 'TB') {
  return layoutEditorNodes(nodes, direction);
}

export function parseFlowYaml(flowYaml, startNodeId, direction = 'TB') {
  if (!flowYaml) {
    return [];
  }
  try {
    const parsed = parseYaml(flowYaml);
    const rawNodes = Array.isArray(parsed?.nodes) ? parsed.nodes : [];
    return layoutNodes(rawNodes, startNodeId, direction);
  } catch {
    return [];
  }
}

export function parseFlowYamlWithMeta(yamlString, direction = 'TB') {
  const parsed = parseYaml(yamlString);
  if (!parsed || typeof parsed !== 'object') {
    return null;
  }
  const rawNodes = Array.isArray(parsed.nodes) ? parsed.nodes : [];
  const startNodeId = parsed.start_node_id ?? '';
  return {
    meta: parsed,
    nodes: layoutNodes(rawNodes, startNodeId, direction),
  };
}

function includesYamlOffset(range, offset) {
  if (!Array.isArray(range) || !Number.isInteger(offset)) {
    return false;
  }
  const start = range[0];
  const end = range[2] ?? range[1];
  return Number.isInteger(start) && Number.isInteger(end) && offset >= start && offset < end;
}

function getMapScalarValue(mapNode, keyName) {
  if (!isMap(mapNode)) {
    return null;
  }
  const pair = mapNode.items.find((item) => item?.key?.value === keyName);
  const value = pair?.value;
  if (!isScalar(value)) {
    return null;
  }
  const scalarValue = value.value;
  return scalarValue == null ? null : String(scalarValue);
}

export function findFlowYamlNodeIdAtOffset(yamlString, offset) {
  if (!yamlString || !Number.isInteger(offset) || offset < 0) {
    return null;
  }
  let doc;
  try {
    doc = parseDocument(yamlString, { keepSourceTokens: true });
  } catch {
    return null;
  }
  if (doc.errors.length > 0 || !isMap(doc.contents)) {
    return null;
  }

  const nodesPair = doc.contents.items.find((item) => item?.key?.value === 'nodes');
  const nodesSeq = nodesPair?.value;
  if (!isSeq(nodesSeq) || !includesYamlOffset(nodesSeq.range, offset)) {
    return null;
  }

  const nodeItem = nodesSeq.items.find((item) => isMap(item) && includesYamlOffset(item.range, offset));
  return getMapScalarValue(nodeItem, 'id');
}
