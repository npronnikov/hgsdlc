import { describe, expect, it, vi } from 'vitest';

import type { FlowGraphEdge, FlowGraphNode } from '../types';
import { isWorkflowLayoutDebugEnabled, logWorkflowLayoutDebug } from './debug';

describe('logWorkflowLayoutDebug', () => {
  it('prints rank and routed feedback metadata only when enabled', () => {
    const table = vi.spyOn(console, 'table').mockImplementation(() => undefined);
    const nodes = [{
      id: 'review',
      type: 'flowNode',
      position: { x: 0, y: 100 },
      data: { id: 'review', nodeKind: 'ai', workflowRank: 2 },
    }] as FlowGraphNode[];
    const edges = [{
      id: 'review-plan-on_rework',
      source: 'review',
      target: 'plan',
      data: {
        semantic: 'rework',
        routingKind: 'feedback-global',
        feedbackSide: 'right',
        feedbackLane: 1,
      },
    }] as FlowGraphEdge[];

    logWorkflowLayoutDebug(nodes, edges, false);
    expect(table).not.toHaveBeenCalled();

    logWorkflowLayoutDebug(nodes, edges, true);
    expect(table).toHaveBeenCalledWith([
      expect.objectContaining({ item: 'node', id: 'review', rank: 2 }),
      expect.objectContaining({
        item: 'edge',
        id: 'review-plan-on_rework',
        routing: 'feedback-global',
        side: 'right',
        lane: 1,
      }),
    ]);
  });

  it('uses the development flowLayoutDebug query flag', () => {
    expect(isWorkflowLayoutDebugEnabled('?flowLayoutDebug=1')).toBe(true);
    expect(isWorkflowLayoutDebugEnabled('?workflowLayoutDebug=1')).toBe(false);
  });
});
