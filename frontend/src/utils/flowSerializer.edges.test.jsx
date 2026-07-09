import { describe, expect, it } from 'vitest';
import { buildEdges } from './flowSerializer.js';

describe('buildEdges parallel edge metadata', () => {
  it('assigns stable indexes to multiple transitions between the same node pair', () => {
    const nodes = [
      {
        id: 'review',
        data: {
          onSuccess: 'draft',
          onFailure: 'draft',
          onRework: { transition: 'draft' },
          customHandlers: [
            { name: 'on_timeout', transition: 'draft' },
          ],
        },
      },
      { id: 'draft', data: {} },
    ];

    const parallelEdges = buildEdges(nodes)
      .filter((edge) => edge.source === 'review' && edge.target === 'draft');

    expect(parallelEdges.map((edge) => edge.label)).toEqual([
      'on_success',
      'on_failure',
      'on_rework',
      'on_timeout',
    ]);
    expect(parallelEdges.map((edge) => edge.data.parallelEdgeIndex)).toEqual([0, 1, 2, 3]);
    expect(parallelEdges.map((edge) => edge.data.parallelEdgeCount)).toEqual([4, 4, 4, 4]);
  });

  it('assigns separate loop-back indexes to different backward transitions', () => {
    const nodes = [
      {
        id: 'start',
        position: { x: 0, y: 0 },
        data: { edgeDirection: 'LR', onSuccess: 'plan' },
      },
      {
        id: 'plan',
        position: { x: 470, y: 0 },
        data: { edgeDirection: 'LR', onSuccess: 'review' },
      },
      {
        id: 'review',
        position: { x: 940, y: 0 },
        data: {
          edgeDirection: 'LR',
          onRework: { transition: 'start' },
        },
      },
      {
        id: 'route',
        position: { x: 1410, y: 0 },
        data: {
          edgeDirection: 'LR',
          customHandlers: [
            { name: 'on_bad_intent', transition: 'start' },
            { name: 'on_bad_spec', transition: 'plan' },
          ],
        },
      },
    ];

    const loopBackEdges = buildEdges(nodes)
      .filter((edge) => edge.data.loopBackEdgeIndex != null);

    expect(loopBackEdges.map((edge) => edge.label)).toEqual([
      'on_rework',
      'on_bad_intent',
      'on_bad_spec',
    ]);
    expect(loopBackEdges.map((edge) => edge.data.loopBackEdgeIndex)).toEqual([0, 1, 2]);
    expect(loopBackEdges.map((edge) => edge.data.loopBackEdgeCount)).toEqual([3, 3, 3]);
  });
});
