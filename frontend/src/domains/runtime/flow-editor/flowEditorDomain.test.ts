// Слитный сьют: 3 исходных файлов (рецепт merge-suites v2 + канонический мок-харнесс).

import { describe, expect, it } from 'vitest';
import { emptyFlow } from './model';
import { flowResponseToMetaPatch } from './api/flowApi';
import { canOpenDebugRun, type CanOpenDebugRunInput } from './model/canOpenDebugRun';
import type { FlowNodeData } from '../lib';
import { getExistingRouteKeys, getRouteTarget } from './model/connectionUx';

describe('flowApi.test', () => {
describe('flowResponseToMetaPatch', () => {
  it('applies explicit empty and null values instead of reviving stale metadata', () => {
    const previous = {
      ...emptyFlow,
      flowId: 'flow-a',
      title: 'Old title',
      description: 'Old description',
      teamCode: 'OLD',
      tags: ['old'],
      responseSchema: '{"old":true}',
    };

    const next = flowResponseToMetaPatch({
      flow_id: 'flow-b',
      title: '',
      description: null,
      team_code: null,
      tags: null,
      response_schema: null,
    } as never, previous);

    expect(next).toMatchObject({
      flowId: 'flow-b',
      title: '',
      description: '',
      teamCode: '',
      tags: [],
      responseSchema: '',
    });
  });

  it('preserves fields omitted by a partial save response', () => {
    const previous = {
      ...emptyFlow,
      flowId: 'flow-a',
      title: 'Local title',
      description: 'Local description',
      tags: ['local'],
    };

    expect(flowResponseToMetaPatch({
      flow_id: 'flow-a',
      version: '1.1',
      resource_version: 4,
    }, previous)).toMatchObject({
      flowId: 'flow-a',
      title: 'Local title',
      description: 'Local description',
      tags: ['local'],
    });
  });
});
});

describe('canOpenDebugRun.test', () => {
const base: CanOpenDebugRunInput = {
  canManageCatalog: true,
  debugFlowTarget: 'billing-check',
  isCreateMode: false,
  startedInCreateMode: false,
  status: 'draft',
  draftForMajor: false,
};

describe('canOpenDebugRun', () => {
  it.each<[string, Partial<CanOpenDebugRunInput>, boolean]>([
    ['draft', {}, true],
    ['uppercase status is normalized', { status: 'Draft' }, true],
    ['published', { status: 'published' }, false],
    ['published with same-major draft', { status: 'published', draftForMajor: true }, true],
    ['create mode', { isCreateMode: true }, false],
    ['started in create mode', { startedInCreateMode: true }, false],
    ['create mode with both flags', { isCreateMode: true, startedInCreateMode: true }, false],
    ['no debug target', { debugFlowTarget: '' }, false],
    ['null debug target', { debugFlowTarget: null }, false],
    ['empty status', { status: '' }, false],
    ['undefined status', { status: undefined }, false],
    ['no catalog manage rights', { canManageCatalog: false }, false],
  ])('%s -> %s', (_, overrides, expected) => {
    expect(canOpenDebugRun({ ...base, ...overrides })).toBe(expected);
  });
});
});

describe('connectionUx.test', () => {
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
});
