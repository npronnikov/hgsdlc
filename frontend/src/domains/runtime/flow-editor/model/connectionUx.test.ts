import { describe, expect, it } from 'vitest';

import type { FlowNodeData } from '../../lib';
import { getExistingRouteKeys, getRouteTarget } from './connectionUx';

describe('flow editor connection UX', () => {
  const nodeData: FlowNodeData = {
    onSuccess: 'success-node',
    onSubmit: 'submit-node',
    onApprove: 'approve-node',
    onRework: {
      transition: 'rework-node',
      maxLoopCount: null,
      keepChanges: false,
      sessionPolicy: '',
    },
    customHandlers: [
      {
        name: 'on_needs_context',
        transition: 'context-node',
        maxLoopCount: null,
        sessionPolicy: '',
      },
    ],
  };

  it.each([
    ['on_success', 'success-node'],
    ['on_submit', 'submit-node'],
    ['on_approve', 'approve-node'],
    ['on_rework', 'rework-node'],
    ['on_needs_context', 'context-node'],
    ['on_unknown', null],
  ])('resolves the current target for %s', (routeKey, expectedTarget) => {
    expect(getRouteTarget(nodeData, routeKey)).toBe(expectedTarget);
  });

  it('returns only routes that already point to the hovered target', () => {
    expect(getExistingRouteKeys(
      nodeData,
      [
        { value: 'on_submit', label: 'on_submit' },
        { value: 'on_rework', label: 'on_rework' },
        { value: 'on_needs_context', label: 'on_needs_context' },
      ],
      'rework-node',
    )).toEqual(['on_rework']);
  });
});
