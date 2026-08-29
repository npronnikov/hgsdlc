import { describe, expect, it } from 'vitest';

import type { SemanticEdge } from './types';
import { calculateWorkflowRanks, selectRankForwardEdges } from './calculateRanks';

function edge(
  source: string,
  target: string,
  label = 'on_success',
  sourceOrder = 0,
  edgeOrder = 0,
): SemanticEdge {
  const semantic = label.startsWith('on_') ? label.slice(3) : label;
  return {
    id: `${source}-${target}-${label}`,
    source,
    target,
    label,
    semantic,
    visualRouteType: semantic === 'rework' ? 'rework' : 'main',
    sourceOrder,
    edgeOrder,
  };
}

function rankObject(ranks: Map<string, number>): Record<string, number> {
  return Object.fromEntries(ranks.entries());
}

describe('calculateWorkflowRanks', () => {
  it('keeps a linear flow ranked forward when rework points backward', () => {
    const edges = [
      edge('A', 'B', 'on_success', 0),
      edge('B', 'C', 'on_success', 1),
      edge('C', 'D', 'on_success', 2),
      edge('D', 'B', 'on_rework', 3),
    ];

    expect(rankObject(calculateWorkflowRanks(['A', 'B', 'C', 'D'], edges))).toEqual({
      A: 0,
      B: 1,
      C: 2,
      D: 3,
    });
  });

  it('places fork peers together and the join after both branches', () => {
    const edges = [
      edge('A', 'B', 'on_success', 0, 0),
      edge('A', 'C', 'on_proceed', 0, 1),
      edge('B', 'D', 'on_success', 1),
      edge('C', 'D', 'on_success', 2),
    ];

    expect(rankObject(calculateWorkflowRanks(['A', 'B', 'C', 'D'], edges))).toEqual({
      A: 0,
      B: 1,
      C: 1,
      D: 2,
    });
  });

  it('rejects an on_success edge that closes a cycle and is stable after edge reordering', () => {
    const edges = [
      edge('A', 'B', 'on_success', 0),
      edge('B', 'C', 'on_success', 1),
      edge('C', 'A', 'on_success', 2),
    ];
    const expected = { A: 0, B: 1, C: 2 };

    expect(rankObject(calculateWorkflowRanks(['A', 'B', 'C'], edges))).toEqual(expected);
    expect(rankObject(calculateWorkflowRanks(['A', 'B', 'C'], [...edges].reverse()))).toEqual(expected);
  });

  it('keeps every acyclic custom fork and join edge in longest-path ranks', () => {
    const edges = [
      edge('A', 'B', 'on_branch_b', 0, 0),
      edge('A', 'C', 'on_branch_c', 0, 1),
      edge('B', 'D', 'on_join_b', 1, 0),
      edge('C', 'E', 'on_success', 2, 0),
      edge('E', 'D', 'on_join_e', 4, 0),
    ];

    expect(rankObject(calculateWorkflowRanks(['A', 'B', 'C', 'D', 'E'], edges))).toEqual({
      A: 0,
      B: 1,
      C: 1,
      D: 3,
      E: 2,
    });
    expect(selectRankForwardEdges(edges).map((candidate) => candidate.id)).toContain('E-D-on_join_e');
  });

  it('does not let parallel backbone transitions corrupt sibling rank bands', () => {
    const edges = [
      edge('A', 'B', 'on_success', 0, 0),
      edge('A', 'B', 'on_escalate', 0, 1),
      edge('B', 'C', 'on_success', 1, 0),
      edge('B', 'D', 'on_proceed', 1, 1),
      edge('C', 'D', 'on_inline', 2, 0),
    ];

    expect(rankObject(calculateWorkflowRanks(['A', 'B', 'C', 'D'], edges))).toEqual({
      A: 0,
      B: 1,
      C: 2,
      D: 2,
    });
    expect(selectRankForwardEdges(edges).map((candidate) => candidate.id)).not.toContain(
      'C-D-on_inline',
    );
  });

  it('still rejects the deterministic closing edge of an all-custom cycle', () => {
    const edges = [
      edge('A', 'B', 'on_next_b', 0),
      edge('B', 'C', 'on_next_c', 1),
      edge('C', 'A', 'on_return_a', 2),
    ];

    expect(selectRankForwardEdges(edges).map((candidate) => candidate.id)).toEqual([
      'A-B-on_next_b',
      'B-C-on_next_c',
    ]);
    expect(selectRankForwardEdges([...edges].reverse()).map((candidate) => candidate.id)).toEqual([
      'A-B-on_next_b',
      'B-C-on_next_c',
    ]);
  });
});
