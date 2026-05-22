export type TransitionSemantic = string;

export type LayoutEdgeKind = 'forward' | 'feedback' | 'secondary';

export type RoutingKind = 'forward' | 'lateral' | 'feedback-local' | 'feedback-global';

export type FeedbackSide = 'left' | 'right' | 'top' | 'bottom';

export interface Point {
  x: number;
  y: number;
}

export interface RoutedEdgeGeometry {
  points: Point[];
  labelPosition?: Point;
  side?: FeedbackSide;
  lane?: number;
  routingKind?: Extract<RoutingKind, 'feedback-local' | 'feedback-global'>;
}

export interface TransitionMetadata {
  semantic?: string;
  layoutKind?: LayoutEdgeKind;
}

export interface SemanticEdge {
  id: string;
  source: string;
  target: string;
  label: string;
  semantic: TransitionSemantic;
  visualRouteType: 'main' | 'outcome' | 'rework' | 'custom';
  sourceOrder: number;
  edgeOrder: number;
  explicitLayoutKind?: LayoutEdgeKind;
}

export interface ClassifiedWorkflowEdge extends SemanticEdge {
  layoutKind: LayoutEdgeKind;
  routingKind: RoutingKind;
  sourceRank: number;
  targetRank: number;
  rankDistance: number;
}

export interface RankedWorkflowGraph {
  ranks: Map<string, number>;
  edges: ClassifiedWorkflowEdge[];
  forwardEdges: ClassifiedWorkflowEdge[];
}
