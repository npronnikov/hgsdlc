import { MarkerType } from 'reactflow';
import { parse as parseYaml } from 'yaml';
import dagre from 'dagre';

export const DEFAULT_REWORK = {
  transition: '',
  maxLoopCount: null,
  keepChanges: null,
  sessionPolicy: '',
};
export const DEFAULT_AI_ROUTING_TYPE = 'static';

function extractHandlerTransition(raw) {
  if (!raw) return '';
  if (typeof raw === 'string') return raw;
  if (typeof raw === 'object' && !Array.isArray(raw)) return raw.transition || '';
  return '';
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
      type: 'smoothstep',
      markerEnd: { type: MarkerType.ArrowClosed },
      className: `edge-${routeType}`,
      data: { routeType },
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

  return edges;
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
  const defaultCheckpointBeforeRun = kind === 'ai'
    ? routingType !== 'dynamic'
    : kind === 'command';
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
    allowedRoles: node.allowed_roles || node.allowedRoles || [],
    responseSchema: node.response_schema ? JSON.stringify(node.response_schema, null, 2) : '',
    producedArtifacts,
    expectedMutations: (node.expected_mutations || node.expectedMutations || []).map((mutation) => ({
      ...mutation,
      node_id: mutation?.node_id || mutation?.nodeId || '',
    })),
    onSuccess: extractHandlerTransition(node.on_success || node.onSuccess),
    onFailure: extractHandlerTransition(node.on_failure || node.onFailure),
    onSubmit: extractHandlerTransition(node.on_submit || node.onSubmit),
    onApprove: extractHandlerTransition(node.on_approve || node.onApprove),
    onRework: onRework || { ...DEFAULT_REWORK },
    isStart: !!isStart,
    isTerminal: kind === 'terminal',
  };
}

function layoutNodes(rawNodes, startNodeId) {
  const nodes = rawNodes.map((node, index) => ({
    id: node.id || `node-${index + 1}`,
    type: 'flowNode',
    position: { x: index * 220, y: 0 },
    data: toNodeData(node, node.id === startNodeId),
  }));
  if (nodes.length === 0) {
    return nodes;
  }
  const edges = buildEdges(nodes);
  const NODE_WIDTH = 220;
  const NODE_HEIGHT = 90;
  const graph = new dagre.graphlib.Graph();
  graph.setDefaultEdgeLabel(() => ({}));
  graph.setGraph({ rankdir: 'TB', nodesep: 80, ranksep: 140 });
  nodes.forEach((node) => {
    graph.setNode(node.id, { width: NODE_WIDTH, height: NODE_HEIGHT });
  });
  edges.forEach((edge) => {
    graph.setEdge(edge.source, edge.target);
  });
  dagre.layout(graph);
  return nodes.map((node) => {
    const layout = graph.node(node.id);
    return {
      ...node,
      position: {
        x: layout.x - NODE_WIDTH / 2,
        y: layout.y - NODE_HEIGHT / 2,
      },
    };
  });
}

export function parseFlowYaml(flowYaml, startNodeId) {
  if (!flowYaml) {
    return [];
  }
  try {
    const parsed = parseYaml(flowYaml);
    const rawNodes = Array.isArray(parsed?.nodes) ? parsed.nodes : [];
    return layoutNodes(rawNodes, startNodeId);
  } catch (err) {
    return [];
  }
}

export function parseFlowYamlWithMeta(yamlString) {
  const parsed = parseYaml(yamlString);
  if (!parsed || typeof parsed !== 'object') {
    return null;
  }
  const rawNodes = Array.isArray(parsed.nodes) ? parsed.nodes : [];
  const startNodeId = parsed.start_node_id ?? '';
  return {
    meta: parsed,
    nodes: layoutNodes(rawNodes, startNodeId),
  };
}
