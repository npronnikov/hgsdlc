import { describe, expect, it } from 'vitest';

import type { FlowGraphNode, FlowNodeData } from '../types';
import { classifyWorkflowGraph } from './classifyEdges';

function node(id: string, order: number, data: Partial<FlowNodeData> = {}): FlowGraphNode {
  return {
    id,
    type: 'flowNode',
    position: { x: (order % 2) * 360, y: order * 164 },
    data: { id, nodeKind: 'ai', edgeDirection: 'TB', ...data },
  };
}

function routingKind(
  graph: ReturnType<typeof classifyWorkflowGraph>,
  source: string,
  target: string,
): string | undefined {
  return graph.edges.find((edge) => edge.source === source && edge.target === target)?.routingKind;
}

describe('classifyWorkflowGraph', () => {
  it('distinguishes local and global feedback by rank distance', () => {
    const nodes = [
      node('A', 0, { onSuccess: 'B' }),
      node('B', 1, { onSuccess: 'C' }),
      node('C', 2, {
        onSuccess: 'D',
        onRework: { transition: 'B', maxLoopCount: 2, keepChanges: true, sessionPolicy: '' },
      }),
      node('D', 3, { onSuccess: 'E' }),
      node('E', 4, {
        onRework: { transition: 'A', maxLoopCount: 2, keepChanges: true, sessionPolicy: '' },
      }),
    ];

    const graph = classifyWorkflowGraph(nodes, undefined, 2);

    expect(routingKind(graph, 'C', 'B')).toBe('feedback-local');
    expect(routingKind(graph, 'E', 'A')).toBe('feedback-global');
    expect(graph.ranks.get('E')).toBe(4);
  });

  it('keeps a secondary edge between fork peers lateral', () => {
    const nodes = [
      node('A', 0, {
        onSuccess: 'B',
        customHandlers: [
          { name: 'on_proceed', transition: 'C', maxLoopCount: null, sessionPolicy: '' },
        ],
      }),
      node('B', 1, {
        customHandlers: [
          { name: 'on_inline', transition: 'C', maxLoopCount: null, sessionPolicy: '' },
        ],
      }),
      node('C', 2),
    ];

    const graph = classifyWorkflowGraph(nodes);
    const lateral = graph.edges.find((edge) => edge.label === 'on_inline');

    expect(graph.ranks.get('B')).toBe(1);
    expect(graph.ranks.get('C')).toBe(1);
    expect(lateral).toMatchObject({ layoutKind: 'secondary', routingKind: 'lateral' });
  });

  it('does not turn an acyclic success transition into feedback because of YAML order', () => {
    const nodes = [
      node('review', 0),
      node('apply', 1, { onSuccess: 'review' }),
    ];

    expect(classifyWorkflowGraph(nodes).edges[0]).toMatchObject({
      layoutKind: 'forward',
      routingKind: 'forward',
      sourceRank: 0,
      targetRank: 1,
    });
  });

  it('keeps a reverse-order transition between same-stage peers lateral', () => {
    const nodes = [
      node('A', 0, {
        onSuccess: 'B',
        customHandlers: [
          { name: 'on_proceed', transition: 'C', maxLoopCount: null, sessionPolicy: '' },
        ],
      }),
      node('B', 1),
      node('C', 2, {
        customHandlers: [
          { name: 'on_inline', transition: 'B', maxLoopCount: null, sessionPolicy: '' },
        ],
      }),
    ];

    expect(classifyWorkflowGraph(nodes).edges.find((edge) => edge.label === 'on_inline')).toMatchObject({
      layoutKind: 'secondary',
      routingKind: 'lateral',
      sourceRank: 1,
      targetRank: 1,
    });
  });

  it('keeps long normal progress and terminal transitions forward', () => {
    const nodes = [
      node('A', 0, { onSuccess: 'D' }),
      node('B', 1),
      node('C', 2),
      node('D', 3, { onSuccess: 'terminal' }),
      node('terminal', 4, { nodeKind: 'terminal', isTerminal: true }),
    ];

    const graph = classifyWorkflowGraph(nodes);

    expect(graph.edges.find((edge) => edge.source === 'A')).toMatchObject({
      layoutKind: 'forward',
      routingKind: 'forward',
    });
    expect(graph.edges.find((edge) => edge.target === 'terminal')).toMatchObject({
      layoutKind: 'forward',
      routingKind: 'forward',
    });
  });

  it('honors explicit feedback metadata before known forward semantics', () => {
    const nodes = [
      node('A', 0, {
        onSuccess: 'B',
        transitionMetadata: { on_success: { layoutKind: 'feedback' } },
      }),
      node('B', 1),
    ];

    expect(classifyWorkflowGraph(nodes).edges[0]).toMatchObject({
      layoutKind: 'feedback',
      routingKind: 'feedback-local',
    });
  });

  it('honors explicit forward metadata before a known feedback semantic', () => {
    const nodes = [
      node('A', 0, {
        onRework: { transition: 'B', maxLoopCount: 2, keepChanges: true, sessionPolicy: '' },
        transitionMetadata: { on_rework: { layoutKind: 'forward' } },
      }),
      node('B', 1),
    ];

    expect(classifyWorkflowGraph(nodes).edges[0]).toMatchObject({
      layoutKind: 'forward',
      routingKind: 'forward',
      sourceRank: 0,
      targetRank: 1,
    });
  });
});
