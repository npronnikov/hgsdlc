import ELK, {
  type ELK as ElkLayoutEngine,
  type ElkNode,
} from 'elkjs/lib/elk-api';
import ElkWorker from 'elkjs/lib/elk-worker.min.js?worker';

import { annotateNodeHandleRouteTypes, buildEdges } from './flowSerializer';
import type { EdgeDirection, FlowGraphEdge, FlowGraphNode, FlowNodeData } from './types';
import {
  classifyWorkflowGraph,
  normalizeCoordinate,
  type ClassifiedWorkflowEdge,
} from './workflow-layout';

const DEFAULT_NODE_WIDTH = 300;
const DEFAULT_NODE_HEIGHT = 104;
const NODE_SPACING = 80;
const LAYER_SPACING = 140;
const PRIMARY_FORWARD_SEMANTICS = new Set(['success', 'submit', 'approve', 'proceed']);

type FixedHandleId =
  | 'main-target'
  | 'main-source'
  | 'rework-target'
  | 'rework-source'
  | 'loop-target'
  | 'loop-source';

const PORTS_BY_DIRECTION: Record<EdgeDirection, Array<{
  handleId: FixedHandleId;
  side: 'NORTH' | 'SOUTH' | 'EAST' | 'WEST';
}>> = {
  LR: [
    { handleId: 'main-target', side: 'WEST' },
    { handleId: 'main-source', side: 'EAST' },
    { handleId: 'loop-target', side: 'NORTH' },
    { handleId: 'loop-source', side: 'NORTH' },
    { handleId: 'rework-target', side: 'SOUTH' },
    { handleId: 'rework-source', side: 'SOUTH' },
  ],
  TB: [
    { handleId: 'main-target', side: 'NORTH' },
    { handleId: 'main-source', side: 'SOUTH' },
    { handleId: 'rework-target', side: 'WEST' },
    { handleId: 'rework-source', side: 'WEST' },
    { handleId: 'loop-target', side: 'EAST' },
    { handleId: 'loop-source', side: 'EAST' },
  ],
};

const elkPortId = (nodeId: string, handleId: FixedHandleId): string =>
  `${nodeId}::${handleId}`;

type WorkerConstructor = new () => Worker;

interface ElkWorkerSafetyOptions {
  timeoutMs?: number;
  onFatal?: (error: Error) => void;
}

const DEFAULT_ELK_TIMEOUT_MS = 30_000;

function workerFailure(event: ErrorEvent | MessageEvent): Error {
  if ('error' in event && event.error instanceof Error) return event.error;
  if ('message' in event && event.message) return new Error(event.message);
  return new Error('ELK worker returned an unreadable message');
}

class ManagedElkWorker {
  onmessage: ((event: MessageEvent) => void) | null = null;
  private readonly pending = new Map<number, {
    command: string;
    timer: ReturnType<typeof setTimeout>;
  }>();
  private terminated = false;

  constructor(
    private readonly worker: Worker,
    private readonly timeoutMs: number,
    private readonly onFatal?: (error: Error) => void,
  ) {
    worker.onmessage = (event): void => {
      const id = Number((event.data as { id?: unknown } | null)?.id);
      if (Number.isFinite(id)) this.clearPending(id);
      this.onmessage?.(event);
    };
    worker.onerror = (event): void => {
      event.preventDefault?.();
      this.fail(workerFailure(event));
    };
    worker.onmessageerror = (event): void => this.fail(workerFailure(event));
  }

  postMessage(message: unknown): void {
    if (this.terminated) throw new Error('ELK worker is terminated');
    const id = Number((message as { id?: unknown } | null)?.id);
    if (Number.isFinite(id)) {
      this.pending.set(id, {
        command: String((message as { cmd?: unknown }).cmd ?? ''),
        timer: setTimeout(() => {
          this.fail(new Error(`ELK worker request timed out after ${this.timeoutMs} ms`));
        }, this.timeoutMs),
      });
    }
    try {
      this.worker.postMessage(message);
    } catch (error) {
      this.fail(error instanceof Error ? error : new Error(String(error)));
    }
  }

  terminate(): void {
    if (this.terminated) return;
    this.terminated = true;
    this.pending.forEach(({ timer }) => clearTimeout(timer));
    this.pending.clear();
    this.worker.terminate();
  }

  private clearPending(id: number): void {
    const request = this.pending.get(id);
    if (request) clearTimeout(request.timer);
    this.pending.delete(id);
  }

  private fail(error: Error): void {
    if (this.terminated) return;
    const pendingRequests = [...this.pending.entries()];
    this.terminate();
    pendingRequests.forEach(([id, request]) => {
      // elk-api does not expose the registration promise and wires it to the
      // non-standard console.err. Reject only caller-owned requests.
      if (request.command !== 'register') {
        this.onmessage?.({ data: { id, error } } as MessageEvent);
      }
    });
    this.onFatal?.(error);
  }
}

export function createElkLayoutEngine(
  WorkerImplementation: WorkerConstructor = ElkWorker,
  options: ElkWorkerSafetyOptions = {},
): ElkLayoutEngine {
  const timeoutMs = Number.isFinite(options.timeoutMs) && Number(options.timeoutMs) > 0
    ? Number(options.timeoutMs)
    : DEFAULT_ELK_TIMEOUT_MS;
  return new ELK({
    workerFactory: () => new ManagedElkWorker(
      new WorkerImplementation(),
      timeoutMs,
      options.onFatal,
    ) as unknown as Worker,
  });
}

let elkPromise: Promise<ElkLayoutEngine> | undefined;
let elkGeneration = 0;
type ElkLayoutEngineFactory = (onFatal: (error: Error) => void) => ElkLayoutEngine;
let elkLayoutEngineFactory: ElkLayoutEngineFactory = (onFatal) => createElkLayoutEngine(
  ElkWorker,
  { onFatal },
);

function clearElkSingleton(): void {
  const current = elkPromise;
  elkPromise = undefined;
  elkGeneration += 1;
  void current?.then((engine) => engine.terminateWorker()).catch(() => undefined);
}

export function setElkLayoutEngineFactory(factory: ElkLayoutEngineFactory): () => void {
  const previousFactory = elkLayoutEngineFactory;
  clearElkSingleton();
  elkLayoutEngineFactory = factory;
  return () => {
    clearElkSingleton();
    elkLayoutEngineFactory = previousFactory;
  };
}

function getElkLayoutEngine(): Promise<ElkLayoutEngine> {
  if (!elkPromise) {
    const generation = ++elkGeneration;
    let constructionFailure: Error | undefined;
    const engine = elkLayoutEngineFactory((error) => {
      constructionFailure = error;
      if (generation === elkGeneration) elkPromise = undefined;
    });
    if (constructionFailure) {
      engine.terminateWorker();
      return Promise.reject(constructionFailure);
    }
    elkPromise = Promise.resolve(engine);
  }
  return elkPromise;
}

function toPositiveDimension(value: number | null | undefined, fallback: number): number {
  return typeof value === 'number' && Number.isFinite(value) && value > 0 ? value : fallback;
}

function isFixedHandleId(handleId: string | null | undefined): handleId is FixedHandleId {
  return PORTS_BY_DIRECTION.LR.some((port) => port.handleId === handleId);
}

export function buildFlowStructureSignature(nodes: FlowGraphNode[]): string {
  return JSON.stringify(nodes
    .map((node) => {
      const data = (node.data ?? {}) as FlowNodeData;
      return {
        id: node.id,
        onSuccess: data.onSuccess,
        onFailure: data.onFailure,
        onSubmit: data.onSubmit,
        onApprove: data.onApprove,
        onRework: {
          transition: data.onRework?.transition,
        },
        customHandlers: (data.customHandlers ?? [])
          .map((handler) => ({ name: handler.name, transition: handler.transition }))
          .sort((left, right) => (
            left.name.localeCompare(right.name) || left.transition.localeCompare(right.transition)
          )),
      };
    })
    .sort((left, right) => left.id.localeCompare(right.id)));
}

export function buildFlowLayoutSignature(nodes: FlowGraphNode[]): string {
  const graph = classifyWorkflowGraph(nodes);
  const nodeDimensions = nodes
    .map((node, order) => ({
      id: node.id,
      order,
      width: toPositiveDimension(node.width, DEFAULT_NODE_WIDTH),
      height: toPositiveDimension(node.height, DEFAULT_NODE_HEIGHT),
      rank: graph.ranks.get(node.id) ?? 0,
    }));
  const forwardEdges = graph.forwardEdges.map((edge) => ({
    id: edge.id,
    source: edge.source,
    target: edge.target,
    label: edge.label,
  }));
  return JSON.stringify({ nodes: nodeDimensions, edges: forwardEdges });
}

export function buildElkLayoutEdges(nodes: FlowGraphNode[]): FlowGraphEdge[] {
  return classifyWorkflowGraph(nodes).forwardEdges.map((edge) => ({
    id: edge.id,
    source: edge.source,
    target: edge.target,
    label: edge.label,
    sourceHandle: 'main-source',
    targetHandle: 'main-target',
    type: 'flowEdge',
    data: {
      label: edge.label,
      semantic: edge.semantic,
      routeType: edge.visualRouteType,
      layoutKind: 'forward',
      routingKind: 'forward',
      sourceRank: edge.sourceRank,
      targetRank: edge.targetRank,
    },
  }));
}

export function buildElkLayoutGraph(
  nodes: FlowGraphNode[],
  edges: FlowGraphEdge[],
  direction: EdgeDirection,
): ElkNode {
  return {
    id: 'flow-root',
    layoutOptions: {
      'elk.algorithm': 'layered',
      'elk.direction': direction === 'LR' ? 'RIGHT' : 'DOWN',
      'elk.edgeRouting': 'ORTHOGONAL',
      'elk.spacing.nodeNode': String(NODE_SPACING),
      'elk.layered.spacing.nodeNodeBetweenLayers': String(LAYER_SPACING),
      'elk.layered.spacing.edgeNodeBetweenLayers': '80',
      'elk.layered.nodePlacement.strategy': 'SIMPLE',
    },
    children: nodes.map((node) => ({
      id: node.id,
      width: toPositiveDimension(node.width, DEFAULT_NODE_WIDTH),
      height: toPositiveDimension(node.height, DEFAULT_NODE_HEIGHT),
      layoutOptions: {
        'org.eclipse.elk.portConstraints': 'FIXED_ORDER',
      },
      ports: PORTS_BY_DIRECTION[direction].map(({ handleId, side }) => ({
        id: elkPortId(node.id, handleId),
        layoutOptions: {
          'org.eclipse.elk.port.side': side,
        },
      })),
    })),
    edges: edges.map((edge) => ({
      id: edge.id,
      sources: [elkPortId(
        edge.source,
        isFixedHandleId(edge.sourceHandle) ? edge.sourceHandle : 'main-source',
      )],
      targets: [elkPortId(
        edge.target,
        isFixedHandleId(edge.targetHandle) ? edge.targetHandle : 'main-target',
      )],
    })),
  };
}

function withDirection(nodes: FlowGraphNode[], direction: EdgeDirection): FlowGraphNode[] {
  const ranks = classifyWorkflowGraph(nodes).ranks;
  return nodes.map((node) => ({
    ...node,
    position: {
      x: normalizeCoordinate(node.position?.x),
      y: normalizeCoordinate(node.position?.y),
    },
    data: {
      ...((node.data ?? {}) as FlowNodeData),
      edgeDirection: direction,
      workflowRank: ranks.get(node.id) ?? 0,
    },
  }));
}

function normalizeRankBands(nodes: FlowGraphNode[], direction: EdgeDirection): FlowGraphNode[] {
  if (direction !== 'TB') {
    return nodes;
  }
  const orderById = new Map(nodes.map((node, order) => [node.id, order]));
  const nodesByRank = new Map<number, FlowGraphNode[]>();
  nodes.forEach((node) => {
    const rank = Number(node.data?.workflowRank ?? 0);
    const rankNodes = nodesByRank.get(rank) ?? [];
    rankNodes.push(node);
    nodesByRank.set(rank, rankNodes);
  });

  const positions = new Map<string, { x: number; y: number }>();
  let previousBandBottom = Number.NEGATIVE_INFINITY;
  [...nodesByRank.entries()]
    .sort(([leftRank], [rightRank]) => leftRank - rightRank)
    .forEach(([, rankNodes]) => {
      const sortedNodes = [...rankNodes].sort((left, right) => (
        left.position.x - right.position.x
        || (orderById.get(left.id) ?? Number.MAX_SAFE_INTEGER)
          - (orderById.get(right.id) ?? Number.MAX_SAFE_INTEGER)
        || left.id.localeCompare(right.id)
      ));
      const rawTop = Math.min(...rankNodes.map((node) => node.position.y));
      const bandTop = Math.max(rawTop, previousBandBottom + LAYER_SPACING);
      const bandHeight = Math.max(...rankNodes.map((node) => (
        toPositiveDimension(node.height, DEFAULT_NODE_HEIGHT)
      )));

      const packedX = new Map<string, number>();
      let nextAvailableX = Number.NEGATIVE_INFINITY;
      sortedNodes.forEach((node) => {
        const x = Math.max(node.position.x, nextAvailableX);
        packedX.set(node.id, x);
        nextAvailableX = x + toPositiveDimension(node.width, DEFAULT_NODE_WIDTH) + NODE_SPACING;
      });
      const rawMinX = Math.min(...rankNodes.map((node) => node.position.x));
      const rawMaxX = Math.max(...rankNodes.map((node) => (
        node.position.x + toPositiveDimension(node.width, DEFAULT_NODE_WIDTH)
      )));
      const packedMinX = Math.min(...sortedNodes.map((node) => packedX.get(node.id)!));
      const packedMaxX = Math.max(...sortedNodes.map((node) => (
        packedX.get(node.id)! + toPositiveDimension(node.width, DEFAULT_NODE_WIDTH)
      )));
      const centerOffset = (rawMinX + rawMaxX - packedMinX - packedMaxX) / 2;

      sortedNodes.forEach((node) => {
        positions.set(node.id, {
          x: packedX.get(node.id)! + centerOffset,
          y: bandTop,
        });
      });
      previousBandBottom = bandTop + bandHeight;
    });

  return nodes.map((node) => ({
    ...node,
    position: positions.get(node.id) ?? { ...node.position },
  }));
}

function placeNodeAtX(
  nodeId: string,
  proposedX: number,
  nodesById: Map<string, FlowGraphNode>,
  ranks: Map<string, number>,
  orderById: Map<string, number>,
  protectedNodeIds: Set<string>,
): boolean {
  const node = nodesById.get(nodeId);
  if (!node) {
    return false;
  }
  const rank = ranks.get(nodeId) ?? 0;
  const rankNodes = [...nodesById.values()]
    .filter((candidate) => (ranks.get(candidate.id) ?? 0) === rank)
    .sort((left, right) => (
      left.position.x - right.position.x
      || (orderById.get(left.id) ?? Number.MAX_SAFE_INTEGER)
        - (orderById.get(right.id) ?? Number.MAX_SAFE_INTEGER)
      || left.id.localeCompare(right.id)
    ));
  const anchorIndex = rankNodes.findIndex((candidate) => candidate.id === nodeId);
  if (anchorIndex < 0) {
    return false;
  }

  const proposedPositions = new Map(rankNodes.map((candidate) => [candidate.id, candidate.position.x]));
  proposedPositions.set(nodeId, proposedX);

  let nextLeft = proposedX;
  for (let index = anchorIndex - 1; index >= 0; index -= 1) {
    const candidate = rankNodes[index]!;
    const maximumX = nextLeft
      - NODE_SPACING
      - toPositiveDimension(candidate.width, DEFAULT_NODE_WIDTH);
    proposedPositions.set(candidate.id, Math.min(candidate.position.x, maximumX));
    nextLeft = proposedPositions.get(candidate.id)!;
  }

  let previousRight = proposedX + toPositiveDimension(node.width, DEFAULT_NODE_WIDTH);
  for (let index = anchorIndex + 1; index < rankNodes.length; index += 1) {
    const candidate = rankNodes[index]!;
    const minimumX = previousRight + NODE_SPACING;
    const candidateX = Math.max(candidate.position.x, minimumX);
    proposedPositions.set(candidate.id, candidateX);
    previousRight = candidateX + toPositiveDimension(candidate.width, DEFAULT_NODE_WIDTH);
  }

  if ([...protectedNodeIds].some((id) => (
    proposedPositions.has(id)
    && proposedPositions.get(id) !== nodesById.get(id)?.position.x
  ))) {
    return false;
  }
  rankNodes.forEach((candidate) => {
    const x = proposedPositions.get(candidate.id)!;
    candidate.position = { ...candidate.position, x };
  });
  return true;
}

function hasFreeRankPosition(
  nodeId: string,
  proposedX: number,
  nodesById: Map<string, FlowGraphNode>,
  ranks: Map<string, number>,
): boolean {
  const node = nodesById.get(nodeId);
  if (!node) {
    return false;
  }
  const rank = ranks.get(nodeId) ?? 0;
  const width = toPositiveDimension(node.width, DEFAULT_NODE_WIDTH);
  return [...nodesById.values()].every((other) => {
    if (other.id === nodeId || (ranks.get(other.id) ?? 0) !== rank) {
      return true;
    }
    const otherWidth = toPositiveDimension(other.width, DEFAULT_NODE_WIDTH);
    return proposedX + width + NODE_SPACING <= other.position.x
      || other.position.x + otherWidth + NODE_SPACING <= proposedX;
  });
}

/** Aligns only unambiguous linear primary transitions and never moves rank neighbours. */
export function alignLinearPrimaryChains(
  nodes: FlowGraphNode[],
  direction: EdgeDirection,
): FlowGraphNode[] {
  if (direction !== 'TB' || nodes.length < 2) {
    return nodes;
  }

  const graph = classifyWorkflowGraph(nodes);
  const incoming = new Map<string, ClassifiedWorkflowEdge[]>();
  const outgoing = new Map<string, ClassifiedWorkflowEdge[]>();
  graph.forwardEdges.forEach((edge) => {
    incoming.set(edge.target, [...(incoming.get(edge.target) ?? []), edge]);
    outgoing.set(edge.source, [...(outgoing.get(edge.source) ?? []), edge]);
  });
  const nodesById = new Map(nodes.map((node) => [
    node.id,
    { ...node, position: { ...node.position } },
  ]));

  graph.forwardEdges
    .filter((edge) => (
      PRIMARY_FORWARD_SEMANTICS.has(edge.semantic)
      && edge.rankDistance === 1
      && (outgoing.get(edge.source)?.length ?? 0) === 1
      && (incoming.get(edge.target)?.length ?? 0) === 1
      && (outgoing.get(edge.target)?.length ?? 0) <= 1
    ))
    .sort((left, right) => (
      left.sourceRank - right.sourceRank
      || left.sourceOrder - right.sourceOrder
      || left.edgeOrder - right.edgeOrder
      || left.id.localeCompare(right.id)
    ))
    .forEach((edge) => {
      const source = nodesById.get(edge.source);
      const target = nodesById.get(edge.target);
      if (!source || !target) {
        return;
      }
      const proposedX = source.position.x
        + toPositiveDimension(source.width, DEFAULT_NODE_WIDTH) / 2
        - toPositiveDimension(target.width, DEFAULT_NODE_WIDTH) / 2;
      if (!hasFreeRankPosition(edge.target, proposedX, nodesById, graph.ranks)) {
        return;
      }
      target.position = { ...target.position, x: proposedX };
    });

  return nodes.map((node) => nodesById.get(node.id) ?? node);
}

/**
 * Keeps a single primary chain visually attached to the centre of the fork it
 * enters. ELK remains responsible for the fork itself; this pass only removes
 * avoidable pre-fork doglegs after TB rank-band normalisation.
 */
export function alignPrimaryForwardChains(
  nodes: FlowGraphNode[],
  direction: EdgeDirection,
): FlowGraphNode[] {
  if (direction !== 'TB' || nodes.length < 2) {
    return nodes;
  }

  const graph = classifyWorkflowGraph(nodes);
  const incoming = new Map<string, ClassifiedWorkflowEdge[]>();
  const outgoing = new Map<string, ClassifiedWorkflowEdge[]>();
  graph.forwardEdges.forEach((edge) => {
    incoming.set(edge.target, [...(incoming.get(edge.target) ?? []), edge]);
    outgoing.set(edge.source, [...(outgoing.get(edge.source) ?? []), edge]);
  });

  const nodesById = new Map(nodes.map((node) => [
    node.id,
    { ...node, position: { ...node.position } },
  ]));
  const orderById = new Map(nodes.map((node, order) => [node.id, order]));
  const alignedNodeIds = new Set<string>();
  const forkEntries = graph.forwardEdges
    .filter((edge) => (
      PRIMARY_FORWARD_SEMANTICS.has(edge.semantic)
      && (incoming.get(edge.target)?.length ?? 0) === 1
      && (outgoing.get(edge.target)?.length ?? 0) > 1
      && (outgoing.get(edge.source)?.length ?? 0) === 1
    ))
    .sort((left, right) => (
      left.targetRank - right.targetRank
      || left.sourceOrder - right.sourceOrder
      || left.edgeOrder - right.edgeOrder
      || left.id.localeCompare(right.id)
    ));

  forkEntries.forEach((entry) => {
    const candidateNodesById = new Map([...nodesById.entries()].map(([id, node]) => [
      id,
      { ...node, position: { ...node.position } },
    ]));
    const candidateAlignedNodeIds = new Set(alignedNodeIds);
    const newlyAlignedNodeIds = new Set<string>();
    const fork = candidateNodesById.get(entry.target);
    if (!fork) {
      return;
    }
    const forkCenterX = fork.position.x
      + toPositiveDimension(fork.width, DEFAULT_NODE_WIDTH) / 2;
    let currentId: string | undefined = entry.source;
    let placementBlocked = false;

    while (currentId && !candidateAlignedNodeIds.has(currentId)) {
      const current = candidateNodesById.get(currentId);
      const currentOutgoing = outgoing.get(currentId) ?? [];
      if (
        !current
        || currentOutgoing.length !== 1
        || !PRIMARY_FORWARD_SEMANTICS.has(currentOutgoing[0]!.semantic)
      ) {
        break;
      }

      const proposedX = forkCenterX
        - toPositiveDimension(current.width, DEFAULT_NODE_WIDTH) / 2;
      if (!placeNodeAtX(
        currentId,
        proposedX,
        candidateNodesById,
        graph.ranks,
        orderById,
        candidateAlignedNodeIds,
      )) {
        placementBlocked = true;
        break;
      }
      candidateAlignedNodeIds.add(currentId);
      newlyAlignedNodeIds.add(currentId);

      const currentIncoming: ClassifiedWorkflowEdge[] = incoming.get(currentId) ?? [];
      if (currentIncoming.length !== 1) {
        break;
      }
      const predecessorEdge: ClassifiedWorkflowEdge = currentIncoming[0]!;
      if (
        !PRIMARY_FORWARD_SEMANTICS.has(predecessorEdge.semantic)
        || (outgoing.get(predecessorEdge.source)?.length ?? 0) !== 1
      ) {
        break;
      }
      currentId = predecessorEdge.source;
    }

    if (!placementBlocked) {
      candidateNodesById.forEach((node, id) => nodesById.set(id, node));
      newlyAlignedNodeIds.forEach((id) => alignedNodeIds.add(id));
    }
  });

  return nodes.map((node) => nodesById.get(node.id) ?? node);
}

function applyElkPositions(nodes: FlowGraphNode[], graph: ElkNode): FlowGraphNode[] {
  const childrenById = new Map((graph.children ?? []).map((child) => [child.id, child]));

  return nodes.map((node) => {
    const child = childrenById.get(node.id);
    return {
      ...node,
      position: {
        x: normalizeCoordinate(child?.x ?? node.position.x),
        y: normalizeCoordinate(child?.y ?? node.position.y),
      },
    };
  });
}

export interface ElkNodeLayoutResult {
  nodes: FlowGraphNode[];
}

/** Worker ELK stage. The workflow router is deliberately not invoked here. */
export async function runFlowGraphElkLayout(
  nodes: FlowGraphNode[],
  direction: EdgeDirection,
): Promise<ElkNodeLayoutResult> {
  if (nodes.length === 0) return { nodes: [] };
  let laidOutNodes = withDirection(nodes, direction);
  const layoutEdges = buildElkLayoutEdges(laidOutNodes);
  const elk = await getElkLayoutEngine();
  const laidOutGraph = await elk.layout(buildElkLayoutGraph(laidOutNodes, layoutEdges, direction));
  laidOutNodes = normalizeRankBands(applyElkPositions(laidOutNodes, laidOutGraph), direction);
  laidOutNodes = alignPrimaryForwardChains(laidOutNodes, direction);
  laidOutNodes = alignLinearPrimaryChains(laidOutNodes, direction);
  return { nodes: laidOutNodes };
}

/** Main-thread finalize stage. The deterministic router owns every edge path. */
export function finalizeFlowGraphLayout(
  layout: ElkNodeLayoutResult,
): { nodes: FlowGraphNode[]; edges: FlowGraphEdge[] } {
  const edges = buildEdges(layout.nodes);
  return {
    nodes: annotateNodeHandleRouteTypes(layout.nodes, edges),
    edges,
  };
}

export async function layoutFlowGraphWithElk(
  nodes: FlowGraphNode[],
  direction: EdgeDirection,
): Promise<{ nodes: FlowGraphNode[]; edges: FlowGraphEdge[] }> {
  return finalizeFlowGraphLayout(await runFlowGraphElkLayout(nodes, direction));
}

/** Layout of visible group blocks; projection coordinates never enter the flow model. */
export async function layoutFlowGroupBlocks(
  nodes: FlowGraphNode[], edges: FlowGraphEdge[], direction: EdgeDirection,
): Promise<FlowGraphNode[]> {
  const engine = await getElkLayoutEngine();
  const graph = await engine.layout(buildElkLayoutGraph(nodes, edges, direction));
  const positions = new Map(graph.children?.map((node) => [node.id, { x: node.x ?? 0, y: node.y ?? 0 }]));
  return nodes.map((node) => ({ ...node, position: positions.get(node.id) ?? node.position }));
}
