import { describe, expect, it } from 'vitest';

import type { FlowGraphNode } from '../types';
import { extractSemanticEdges, normalizeTransitionSemantic } from './semanticEdges';

function buildFixture(): FlowGraphNode[] {
  return [
    {
      id: 'start',
      type: 'flowNode',
      position: { x: 0, y: 0 },
      data: {
        id: 'start',
        nodeKind: 'ai',
        onSuccess: 'gate',
        edgeDirection: 'TB',
      },
    },
    {
      id: 'gate',
      type: 'flowNode',
      position: { x: 0, y: 200 },
      data: {
        id: 'gate',
        nodeKind: 'human_approval',
        onApprove: 'next',
        onRework: {
          transition: 'start',
          maxLoopCount: 3,
          keepChanges: true,
          sessionPolicy: 'resume_previous_session',
        },
        edgeDirection: 'TB',
      },
    },
    {
      id: 'next',
      type: 'flowNode',
      position: { x: 0, y: 400 },
      data: {
        id: 'next',
        nodeKind: 'ai',
        edgeDirection: 'TB',
        customHandlers: [
          {
            name: 'on_inline',
            transition: 'inline',
            maxLoopCount: null,
            sessionPolicy: '',
          },
          {
            name: 'on_proceed',
            transition: 'done',
            maxLoopCount: null,
            sessionPolicy: '',
          },
        ],
        transitionMetadata: {
          on_inline: { semantic: 'inline', layoutKind: 'secondary' },
        },
      },
    },
    {
      id: 'inline',
      type: 'flowNode',
      position: { x: -200, y: 600 },
      data: { id: 'inline', nodeKind: 'ai', edgeDirection: 'TB' },
    },
    {
      id: 'done',
      type: 'flowNode',
      position: { x: 200, y: 600 },
      data: { id: 'done', nodeKind: 'terminal', edgeDirection: 'TB' },
    },
  ];
}

describe('extractSemanticEdges', () => {
  it('extracts transition meaning without assigning handles or geometry', () => {
    const edges = extractSemanticEdges(buildFixture());

    expect(edges.map((edge) => ({
      id: edge.id,
      semantic: edge.semantic,
      visualRouteType: edge.visualRouteType,
    }))).toEqual([
      { id: '["start","gate","on_success","main",0]', semantic: 'success', visualRouteType: 'main' },
      { id: '["gate","next","on_approve","main",0]', semantic: 'approve', visualRouteType: 'main' },
      { id: '["gate","start","on_rework","rework",0]', semantic: 'rework', visualRouteType: 'rework' },
      { id: '["next","inline","on_inline","custom",0]', semantic: 'inline', visualRouteType: 'custom' },
      { id: '["next","done","on_proceed","custom",0]', semantic: 'proceed', visualRouteType: 'custom' },
    ]);
    expect(edges.every((edge) => !('sourceHandle' in edge) && !('geometry' in edge))).toBe(true);
  });

  it('keeps source and edge order stable and exposes explicit metadata', () => {
    const edges = extractSemanticEdges(buildFixture());

    expect(edges.map((edge) => [edge.sourceOrder, edge.edgeOrder])).toEqual([
      [0, 0],
      [1, 0],
      [1, 1],
      [2, 0],
      [2, 1],
    ]);
    expect(edges.find((edge) => edge.label === 'on_inline')?.explicitLayoutKind).toBe('secondary');
  });

  it('normalizes only the on_ prefix and preserves custom semantic names', () => {
    expect(normalizeTransitionSemantic('on_success')).toBe('success');
    expect(normalizeTransitionSemantic('retry')).toBe('retry');
    expect(normalizeTransitionSemantic('on_custom_route')).toBe('custom_route');
  });

  it('assigns distinct stable IDs to transitions whose hyphen-delimited parts are ambiguous', () => {
    const nodes = [
      {
        id: 'a-b',
        type: 'flowNode',
        position: { x: 0, y: 0 },
        data: { id: 'a-b', nodeKind: 'ai', edgeDirection: 'TB', onSuccess: 'c' },
      },
      {
        id: 'a',
        type: 'flowNode',
        position: { x: 400, y: 0 },
        data: { id: 'a', nodeKind: 'ai', edgeDirection: 'TB', onSuccess: 'b-c' },
      },
      {
        id: 'b-c',
        type: 'flowNode',
        position: { x: 400, y: 180 },
        data: { id: 'b-c', nodeKind: 'terminal', edgeDirection: 'TB' },
      },
      {
        id: 'c',
        type: 'flowNode',
        position: { x: 0, y: 180 },
        data: { id: 'c', nodeKind: 'terminal', edgeDirection: 'TB' },
      },
    ] satisfies FlowGraphNode[];

    const first = extractSemanticEdges(nodes);
    const second = extractSemanticEdges(structuredClone(nodes));

    expect(first.map((edge) => edge.id)).toEqual([
      '["a-b","c","on_success","main",0]',
      '["a","b-c","on_success","main",0]',
    ]);
    expect([...new Set(first.map((edge) => edge.id))]).toHaveLength(2);
    expect(second.map((edge) => edge.id)).toEqual(first.map((edge) => edge.id));
  });
});
