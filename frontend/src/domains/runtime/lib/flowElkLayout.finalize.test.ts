import { beforeEach, expect, it, vi } from 'vitest';

const labelRoutingCalls = vi.hoisted(() => vi.fn());

vi.mock('./workflow-layout/labelRouting', async () => {
  const actual = await vi.importActual<typeof import('./workflow-layout/labelRouting')>(
    './workflow-layout/labelRouting',
  );
  return {
    ...actual,
    positionRoutedEdgeLabels: (...args: Parameters<typeof actual.positionRoutedEdgeLabels>) => {
      labelRoutingCalls();
      return actual.positionRoutedEdgeLabels(...args);
    },
  };
});

import { finalizeFlowGraphLayout } from './flowElkLayout';
import type { FlowGraphNode } from './types';

beforeEach(() => labelRoutingCalls.mockClear());

it('allocates routed edge labels once while finalizing a layout', () => {
  const nodes: FlowGraphNode[] = [
    {
      id: 'start',
      type: 'flowNode',
      position: { x: 0, y: 0 },
      data: {
        id: 'start',
        nodeKind: 'ai',
        edgeDirection: 'TB',
        onSuccess: 'done',
      },
    },
    {
      id: 'done',
      type: 'flowNode',
      position: { x: 0, y: 240 },
      data: { id: 'done', nodeKind: 'terminal', edgeDirection: 'TB' },
    },
  ];

  const result = finalizeFlowGraphLayout({ nodes });

  expect(result.edges).toHaveLength(1);
  expect(result.edges[0]?.data?.geometry?.labelPosition).toEqual(
    expect.objectContaining({ x: expect.any(Number), y: expect.any(Number) }),
  );
  expect(labelRoutingCalls).toHaveBeenCalledTimes(1);
});
