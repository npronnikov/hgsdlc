import type { SemanticEdge } from './types';

const PRIMARY_SEMANTICS = new Set(['success', 'submit', 'approve', 'proceed']);
const FEEDBACK_SEMANTICS = new Set(['rework', 'retry', 'return']);

function edgePriority(edge: SemanticEdge): number {
  if (edge.explicitLayoutKind === 'forward') {
    return -1;
  }
  if (PRIMARY_SEMANTICS.has(edge.semantic)) {
    return 0;
  }
  return 2;
}

function compareEdges(left: SemanticEdge, right: SemanticEdge): number {
  return edgePriority(left) - edgePriority(right)
    || left.sourceOrder - right.sourceOrder
    || left.edgeOrder - right.edgeOrder
    || left.source.localeCompare(right.source)
    || left.target.localeCompare(right.target)
    || left.id.localeCompare(right.id);
}

function hasPath(
  adjacency: Map<string, Set<string>>,
  source: string,
  target: string,
): boolean {
  if (source === target) {
    return true;
  }
  const pending = [source];
  const visited = new Set<string>();
  while (pending.length > 0) {
    const current = pending.pop()!;
    if (current === target) {
      return true;
    }
    if (visited.has(current)) {
      continue;
    }
    visited.add(current);
    [...(adjacency.get(current) ?? [])]
      .sort((left, right) => right.localeCompare(left))
      .forEach((next) => pending.push(next));
  }
  return false;
}

export function selectRankForwardEdges(edges: SemanticEdge[]): SemanticEdge[] {
  const selected: SemanticEdge[] = [];
  const adjacency = new Map<string, Set<string>>();
  const candidates = edges.filter((edge) => (
    edge.explicitLayoutKind === 'forward'
    || (
      edge.explicitLayoutKind !== 'feedback'
      && edge.explicitLayoutKind !== 'secondary'
      && !FEEDBACK_SEMANTICS.has(edge.semantic)
    )
  )).sort(compareEdges);

  const addIfAcyclic = (edge: SemanticEdge): boolean => {
    if (hasPath(adjacency, edge.target, edge.source)) {
      return false;
    }
    const targets = adjacency.get(edge.source) ?? new Set<string>();
    targets.add(edge.target);
    adjacency.set(edge.source, targets);
    selected.push(edge);
    return true;
  };

  // Explicit and well-known progression semantics form the stable backbone.
  candidates.filter((edge) => edgePriority(edge) <= 0).forEach(addIfAcyclic);

  const currentRanks = (): Map<string, number> => {
    const ids = [...new Set(edges.flatMap((edge) => [edge.source, edge.target]))].sort();
    const indegree = new Map(ids.map((id) => [id, 0]));
    adjacency.forEach((targets) => targets.forEach((target) => {
      indegree.set(target, (indegree.get(target) ?? 0) + 1);
    }));
    const ranks = new Map(ids.map((id) => [id, 0]));
    const ready = ids.filter((id) => (indegree.get(id) ?? 0) === 0);
    while (ready.length > 0) {
      const source = ready.shift()!;
      for (const target of [...(adjacency.get(source) ?? [])].sort()) {
        ranks.set(target, Math.max(ranks.get(target) ?? 0, (ranks.get(source) ?? 0) + 1));
        const next = (indegree.get(target) ?? 0) - 1;
        indegree.set(target, next);
        if (next === 0) {
          ready.push(target);
          ready.sort();
        }
      }
    }
    return ranks;
  };
  const shareImmediatePredecessor = (left: string, right: string): boolean => {
    const leftIncoming = new Set(selected.filter((edge) => edge.target === left).map((edge) => edge.source));
    return selected.some((edge) => edge.target === right && leftIncoming.has(edge.source));
  };

  candidates.filter((edge) => edgePriority(edge) > 0).forEach((edge) => {
    const ranks = currentRanks();
    const sourceRank = ranks.get(edge.source) ?? 0;
    const targetRank = ranks.get(edge.target) ?? 0;
    // A custom transition between already-established siblings is lateral. A
    // merge from a different branch remains topology and may extend the join.
    if (sourceRank > 0 && sourceRank === targetRank
      && shareImmediatePredecessor(edge.source, edge.target)) {
      return;
    }
    addIfAcyclic(edge);
  });

  return selected;
}

export function calculateWorkflowRanks(
  nodeIds: string[],
  edges: SemanticEdge[],
): Map<string, number> {
  const orderedNodeIds = [...nodeIds];
  const nodeOrder = new Map(orderedNodeIds.map((id, index) => [id, index]));
  const selected = selectRankForwardEdges(edges);
  const outgoing = new Map<string, SemanticEdge[]>();
  const indegree = new Map(orderedNodeIds.map((id) => [id, 0]));
  const ranks = new Map(orderedNodeIds.map((id) => [id, 0]));

  selected.forEach((edge) => {
    const values = outgoing.get(edge.source) ?? [];
    values.push(edge);
    outgoing.set(edge.source, values);
    indegree.set(edge.target, (indegree.get(edge.target) ?? 0) + 1);
  });

  const ready = orderedNodeIds.filter((id) => (indegree.get(id) ?? 0) === 0);
  const sortReady = (): void => {
    ready.sort((left, right) => (
      (nodeOrder.get(left) ?? Number.MAX_SAFE_INTEGER)
      - (nodeOrder.get(right) ?? Number.MAX_SAFE_INTEGER)
      || left.localeCompare(right)
    ));
  };
  sortReady();

  while (ready.length > 0) {
    const source = ready.shift()!;
    const sourceRank = ranks.get(source) ?? 0;
    (outgoing.get(source) ?? [])
      .sort(compareEdges)
      .forEach((edge) => {
        ranks.set(edge.target, Math.max(ranks.get(edge.target) ?? 0, sourceRank + 1));
        const nextIndegree = (indegree.get(edge.target) ?? 0) - 1;
        indegree.set(edge.target, nextIndegree);
        if (nextIndegree === 0) {
          ready.push(edge.target);
          sortReady();
        }
      });
  }

  return ranks;
}
