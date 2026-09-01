import { describe, expect, it, vi } from 'vitest';

const buildEdges = vi.hoisted(() => vi.fn(() => {
  throw new Error('routing must not run while comparing YAML topology');
}));

vi.mock('../../lib', async () => {
  const actual = await vi.importActual<typeof import('../../lib')>('../../lib');
  return { ...actual, buildEdges };
});

import { computeGraphStructureSignature } from './useFlowYaml';
import type { FlowGraphNode } from '../../lib/types';

function node(
  id: string,
  data: FlowGraphNode['data'],
  position = { x: 0, y: 0 },
): FlowGraphNode {
  return { id, type: 'flowNode', position, data: { id, nodeKind: 'ai', ...data } };
}

describe('computeGraphStructureSignature', () => {
  it('compares topology without invoking edge routing', () => {
    const before = [
      node('A', { title: 'Before', onSuccess: 'B' }),
      node('B', { nodeKind: 'terminal' }, { x: 0, y: 164 }),
    ];
    const after = [
      node('B', { nodeKind: 'terminal', title: 'Renamed' }, { x: 900, y: 900 }),
      node('A', { title: 'After', onSuccess: 'B' }, { x: 400, y: 400 }),
    ];

    expect(computeGraphStructureSignature(after)).toBe(computeGraphStructureSignature(before));
    expect(buildEdges).not.toHaveBeenCalled();
  });

  it('changes for fixed, rework, and custom transition topology', () => {
    const base = [
      node('A', { onSuccess: 'B' }),
      node('B', { nodeKind: 'terminal' }),
    ];
    const variants = [
      [node('A', { onFailure: 'B' }), node('B', { nodeKind: 'terminal' })],
      [node('A', { onRework: { transition: 'B', maxLoopCount: null, keepChanges: null, sessionPolicy: '' } }), node('B', { nodeKind: 'terminal' })],
      [node('A', { customHandlers: [{ name: 'on_proceed', transition: 'B', maxLoopCount: null, sessionPolicy: '' }] }), node('B', { nodeKind: 'terminal' })],
    ];

    variants.forEach((variant) => {
      expect(computeGraphStructureSignature(variant)).not.toBe(computeGraphStructureSignature(base));
    });
    expect(buildEdges).not.toHaveBeenCalled();
  });
});
