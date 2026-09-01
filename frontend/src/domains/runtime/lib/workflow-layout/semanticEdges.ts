import type { FlowGraphNode, FlowNodeData } from '../types';
import type { SemanticEdge, TransitionMetadata } from './types';

type VisualRouteType = SemanticEdge['visualRouteType'];

interface TransitionDefinition {
  label: string;
  target: string | null | undefined;
  visualRouteType: VisualRouteType;
}
function readTransitionMetadata(data: FlowNodeData, label: string): TransitionMetadata | undefined {
  const metadata = data.transitionMetadata;
  if (!metadata || typeof metadata !== 'object' || Array.isArray(metadata)) {
    return undefined;
  }
  const value = (metadata as Record<string, unknown>)[label];
  if (!value || typeof value !== 'object' || Array.isArray(value)) {
    return undefined;
  }
  return value as TransitionMetadata;
}

export function normalizeTransitionSemantic(label: string): string {
  const normalized = String(label ?? '').trim().toLowerCase();
  return normalized.startsWith('on_') ? normalized.slice(3) : normalized;
}

function semanticEdgeId(
  source: string,
  target: string,
  label: string,
  visualRouteType: VisualRouteType,
  occurrence: number,
): string {
  return JSON.stringify([source, target, label, visualRouteType, occurrence]);
}

function fixedTransitions(data: FlowNodeData): TransitionDefinition[] {
  return [
    { label: 'on_success', target: data.onSuccess, visualRouteType: 'main' },
    { label: 'on_failure', target: data.onFailure, visualRouteType: 'outcome' },
    { label: 'on_submit', target: data.onSubmit, visualRouteType: 'main' },
    { label: 'on_approve', target: data.onApprove, visualRouteType: 'main' },
  ];
}

export function extractSemanticEdges(nodes: FlowGraphNode[]): SemanticEdge[] {
  const nodeIds = new Set(nodes.map((node) => node.id));
  const edges: SemanticEdge[] = [];

  nodes.forEach((node, sourceOrder) => {
    const data = (node.data ?? {}) as FlowNodeData;
    const edgeIdOccurrences = new Map<string, number>();
    const definitions = fixedTransitions(data).filter(({ target }) => Boolean(target));
    if (data.onRework?.transition) {
      definitions.push({
        label: 'on_rework',
        target: data.onRework.transition,
        visualRouteType: 'rework',
      });
    }
    (data.customHandlers ?? []).forEach((handler) => {
      if (handler?.name && handler.transition) {
        definitions.push({
          label: handler.name,
          target: handler.transition,
          visualRouteType: 'custom',
        });
      }
    });

    definitions.forEach(({ label, target, visualRouteType }, edgeOrder) => {
      const resolvedTarget = String(target ?? '');
      if (!resolvedTarget || !nodeIds.has(resolvedTarget)) {
        return;
      }
      const metadata = readTransitionMetadata(data, label);
      const identity = JSON.stringify([node.id, resolvedTarget, label, visualRouteType]);
      const occurrence = edgeIdOccurrences.get(identity) ?? 0;
      edgeIdOccurrences.set(identity, occurrence + 1);
      edges.push({
        id: semanticEdgeId(node.id, resolvedTarget, label, visualRouteType, occurrence),
        source: node.id,
        target: resolvedTarget,
        label,
        semantic: metadata?.semantic ?? normalizeTransitionSemantic(label),
        visualRouteType,
        sourceOrder,
        edgeOrder,
        explicitLayoutKind: metadata?.layoutKind,
      });
    });
  });

  return edges;
}
