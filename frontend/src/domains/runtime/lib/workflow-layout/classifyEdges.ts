import type { FlowGraphNode } from '../types';
import { calculateWorkflowRanks, selectRankForwardEdges } from './calculateRanks';
import { extractSemanticEdges } from './semanticEdges';
import type {
  ClassifiedWorkflowEdge,
  RankedWorkflowGraph,
  RoutingKind,
  SemanticEdge,
} from './types';

const FEEDBACK_SEMANTICS = new Set(['rework', 'retry', 'return']);
const DEFAULT_LOCAL_FEEDBACK_RANK_THRESHOLD = 2;

function feedbackRoutingKind(rankDistance: number, threshold: number): RoutingKind {
  return Math.abs(rankDistance) <= threshold ? 'feedback-local' : 'feedback-global';
}

export function classifyWorkflowGraph(
  nodes: FlowGraphNode[],
  semanticEdges: SemanticEdge[] = extractSemanticEdges(nodes),
  localFeedbackRankThreshold = DEFAULT_LOCAL_FEEDBACK_RANK_THRESHOLD,
): RankedWorkflowGraph {
  const nodeIds = nodes.map((node) => node.id);
  const ranks = calculateWorkflowRanks(nodeIds, semanticEdges);
  const rankForwardEdgeIds = new Set(selectRankForwardEdges(semanticEdges).map((edge) => edge.id));

  const edges: ClassifiedWorkflowEdge[] = semanticEdges.map((edge) => {
    const sourceRank = ranks.get(edge.source) ?? 0;
    const targetRank = ranks.get(edge.target) ?? 0;
    const rankDistance = targetRank - sourceRank;
    if (edge.explicitLayoutKind === 'forward') {
      return {
        ...edge,
        layoutKind: 'forward',
        routingKind: 'forward',
        sourceRank,
        targetRank,
        rankDistance,
      };
    }

    const isFeedback = edge.explicitLayoutKind === 'feedback'
      || FEEDBACK_SEMANTICS.has(edge.semantic)
      || rankDistance < 0;

    if (isFeedback) {
      return {
        ...edge,
        layoutKind: edge.explicitLayoutKind === 'secondary' ? 'secondary' : 'feedback',
        routingKind: feedbackRoutingKind(rankDistance, localFeedbackRankThreshold),
        sourceRank,
        targetRank,
        rankDistance,
      };
    }

    if (rankDistance === 0) {
      return {
        ...edge,
        layoutKind: 'secondary',
        routingKind: 'lateral',
        sourceRank,
        targetRank,
        rankDistance,
      };
    }

    const layoutKind = edge.explicitLayoutKind
      ?? (rankForwardEdgeIds.has(edge.id) ? 'forward' : 'secondary');
    return {
      ...edge,
      layoutKind,
      routingKind: 'forward',
      sourceRank,
      targetRank,
      rankDistance,
    };
  });

  return {
    ranks,
    edges,
    forwardEdges: edges.filter((edge) => edge.layoutKind === 'forward'),
  };
}
