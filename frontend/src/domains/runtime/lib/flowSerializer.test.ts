import { describe, expect, it } from 'vitest';

import { buildFlowGraphSeed } from './flowLayout';
import { buildEdges, parseFlowYaml, parseFlowYamlWithMeta } from './flowSerializer';
import type { FlowGraphNode } from './types';

const BRANCHING_FLOW_YAML = `
id: branching-flow
version: "1.0"
start_node_id: start
nodes:
  - id: start
    title: Start
    type: ai
    on_success:
      transition: build
    on_review:
      transition: review
  - id: build
    title: Build
    type: command
    on_success:
      transition: done
  - id: review
    title: Review
    type: human_approval
    on_approve:
      transition: done
  - id: done
    title: Done
    type: terminal
`;

const REWORK_BRANCH_FLOW_YAML = `
id: rework-branch-flow
version: "1.0"
start_node_id: gate-check
nodes:
  - id: gate-check
    title: Check
    type: ai
    on_success:
      transition: approve-readiness
  - id: approve-readiness
    title: Approve Readiness
    type: human_approval
    on_approve:
      transition: sprint-planning
    on_rework:
      transition: prepare-correct-course
  - id: prepare-correct-course
    title: Prepare Correct Course
    type: ai
    on_success:
      transition: generate-change-proposal
  - id: generate-change-proposal
    title: Generate Change Proposal
    type: ai
    on_success:
      transition: approve-change-proposal
  - id: approve-change-proposal
    title: Approve Change Proposal
    type: human_approval
    on_approve:
      transition: apply-change-proposal
    on_rework:
      transition: generate-change-proposal
  - id: apply-change-proposal
    title: Apply Change Proposal
    type: ai
    on_success:
      transition: gate-check
  - id: sprint-planning
    title: Sprint Planning
    type: ai
    on_success:
      transition: approve-sprint
  - id: approve-sprint
    title: Approve Sprint
    type: human_approval
    on_approve:
      transition: done
    on_rework:
      transition: sprint-planning
  - id: done
    title: Done
    type: terminal
`;

const BACKWARD_REWORK_FLOW_YAML = `
id: backward-rework-flow
version: "1.0"
start_node_id: approve-plan
nodes:
  - id: approve-plan
    title: Approve Plan
    type: human_approval
    on_approve:
      transition: executing-plans
  - id: executing-plans
    title: Executing Plans
    type: ai
    on_success:
      transition: verify-before-completion
  - id: verify-before-completion
    title: Verify Before Completion
    type: ai
    on_success:
      transition: approve-final-code
    on_rework:
      transition: executing-plans
  - id: approve-final-code
    title: Approve Final Code
    type: human_approval
    on_approve:
      transition: terminal-complete
    on_rework:
      transition: executing-plans
  - id: terminal-complete
    title: Done
    type: terminal
`;

const DYNAMIC_ROUTE_FLOW_YAML = `
id: dynamic-route-flow
version: "1.0"
start_node_id: ai-plan
nodes:
  - id: ai-plan
    title: Plan
    type: ai
    on_success:
      transition: human-approve-plan
  - id: human-approve-plan
    title: Approve Plan
    type: human_approval
    on_approve:
      transition: ai-implement
  - id: ai-implement
    title: Implement
    type: ai
    on_success:
      transition: ai-review
  - id: ai-review
    title: Review
    type: ai
    on_success:
      transition: human-approve-review
  - id: human-approve-review
    title: Approve Review
    type: human_approval
    on_approve:
      transition: ai-route-rework
  - id: ai-route-rework
    title: Route Rework
    type: ai
    routing_type: dynamic
    on_bad_spec:
      transition: ai-implement
    on_bad_intent:
      transition: ai-plan
    on_present:
      transition: ai-present
  - id: ai-present
    title: Present
    type: ai
    on_success:
      transition: terminal-complete
  - id: terminal-complete
    title: Done
    type: terminal
`;

const VERIFY_BEFORE_REWORK_GATE_FLOW_YAML = `
id: verify-before-rework-gate-flow
version: "1.0"
start_node_id: os-apply
nodes:
  - id: os-apply
    title: Apply
    type: ai
    on_success:
      transition: os-verify
  - id: os-verify
    title: Verify
    type: ai
    on_success:
      transition: os-approve-final
  - id: os-approve-final
    title: Approve Final
    type: human_approval
    on_approve:
      transition: os-archive
    on_rework:
      transition: os-apply
  - id: os-archive
    title: Archive
    type: ai
    on_success:
      transition: terminal-complete
  - id: terminal-complete
    title: Done
    type: terminal
`;

describe('flowSerializer layout', () => {
  it('returns deterministic synchronous top-bottom YAML seeds', () => {
    const nodes = parseFlowYaml(BRANCHING_FLOW_YAML, 'start', 'TB');

    expect(nodes).not.toBeInstanceOf(Promise);
    expect(nodes.map((node) => node.position)).toEqual([
      { x: 0, y: 0 }, { x: 0, y: 164 }, { x: 0, y: 328 }, { x: 0, y: 492 },
    ]);
    expect(nodes.every((node) => node.data.edgeDirection === 'TB')).toBe(true);
  });

  it('uses the same synchronous deterministic seed contract for live snapshots', () => {
    const nodes = buildFlowGraphSeed(
      {
        start_node_id: 'start',
        nodes: [
          {
            id: 'start',
            title: 'Start',
            type: 'ai',
            on_success: { transition: 'build' },
            on_review: { transition: 'review' },
          },
          { id: 'build', title: 'Build', type: 'command', on_success: { transition: 'done' } },
          { id: 'review', title: 'Review', type: 'human_approval', on_approve: { transition: 'done' } },
          { id: 'done', title: 'Done', type: 'terminal' },
        ],
      },
      'TB',
    );

    expect(nodes).not.toBeInstanceOf(Promise);
    expect(nodes.map((node) => node.position)).toEqual([
      { x: 0, y: 0 }, { x: 0, y: 164 }, { x: 0, y: 328 }, { x: 0, y: 492 },
    ]);
    expect(nodes.every((node) => node.data.edgeDirection === 'TB')).toBe(true);
  });

  it('keeps parsing synchronous and carries left-right metadata through parse-with-meta', () => {
    const parsed = parseFlowYamlWithMeta(BRANCHING_FLOW_YAML, 'LR');

    expect(parsed).not.toBeInstanceOf(Promise);
    expect(parsed?.nodes.map((node) => node.position)).toEqual([
      { x: 0, y: 0 }, { x: 360, y: 0 }, { x: 720, y: 0 }, { x: 1080, y: 0 },
    ]);
    expect(parsed?.nodes.every((node) => node.data.edgeDirection === 'LR')).toBe(true);
  });

  it('gives rework-containing YAML deterministic top-bottom seeds', () => {
    const nodes = parseFlowYaml(REWORK_BRANCH_FLOW_YAML, 'gate-check', 'TB');

    expect(nodes.every((node, index) => (
      node.position.x === 0 && node.position.y === index * 164 && node.data.edgeDirection === 'TB'
    ))).toBe(true);
  });

  it('does not perform graph layout while parsing backward rework YAML', () => {
    const nodes = parseFlowYaml(BACKWARD_REWORK_FLOW_YAML, 'approve-plan', 'TB');

    expect(nodes.map((node) => node.position)).toEqual(nodes.map((_, index) => ({ x: 0, y: index * 164 })));
  });

  it('does not perform graph layout while parsing dynamic-route YAML', () => {
    const nodes = parseFlowYaml(DYNAMIC_ROUTE_FLOW_YAML, 'ai-plan', 'TB');

    expect(nodes.map((node) => node.position)).toEqual(nodes.map((_, index) => ({ x: 0, y: index * 164 })));
  });

  it('does not perform graph layout while parsing verification/rework YAML', () => {
    const nodes = parseFlowYaml(VERIFY_BEFORE_REWORK_GATE_FLOW_YAML, 'os-apply', 'TB');

    expect(nodes.map((node) => node.position)).toEqual(nodes.map((_, index) => ({ x: 0, y: index * 164 })));
  });

  it('precomputes routing geometry and stable handles for every edge', () => {
    const nodes: FlowGraphNode[] = [
      {
        id: 'start',
        type: 'flowNode',
        position: { x: 0, y: 0 },
        data: {
          id: 'start',
          title: 'Start',
          nodeKind: 'ai',
          onSuccess: 'done',
          onRework: { transition: 'start', maxLoopCount: null, keepChanges: null, sessionPolicy: '' },
        },
      },
      {
        id: 'done',
        type: 'flowNode',
        position: { x: 0, y: 180 },
        data: { id: 'done', title: 'Done', nodeKind: 'terminal' },
      },
    ];

    const edges = buildEdges(nodes);
    const successEdge = edges.find((edge) => edge.data?.label === 'on_success');
    const reworkEdge = edges.find((edge) => edge.data?.label === 'on_rework');

    expect(successEdge?.data?.geometry?.points.length).toBeGreaterThan(1);
    expect(successEdge?.sourceHandle).toBe('main-source');
    expect(successEdge?.targetHandle).toBe('main-target');
    expect(successEdge?.markerEnd).toEqual({ type: 'arrowclosed', color: 'var(--primary)' });
    // A self-transition uses the dedicated second pair of side handles so its
    // source/target ports do not collapse onto the same point.
    expect(reworkEdge?.sourceHandle).toBe('loop-source');
    expect(reworkEdge?.targetHandle).toBe('loop-target');
    expect(reworkEdge?.markerEnd).toEqual({ type: 'arrowclosed', color: 'var(--danger)' });
    expect(reworkEdge?.data).toMatchObject({
      semantic: 'rework',
      layoutKind: 'feedback',
      routingKind: 'feedback-local',
    });
    expect(reworkEdge?.data?.feedbackSide).toBeUndefined();
    expect(reworkEdge?.data?.feedbackLane).toBeUndefined();
    expect(reworkEdge?.data?.geometry?.points.length).toBeGreaterThan(1);
  });

  it('keeps an acyclic success transition forward regardless of seed positions', () => {
    const nodes: FlowGraphNode[] = [
      {
        id: 'gate-check',
        type: 'flowNode',
        position: { x: 380, y: 0 },
        data: { id: 'gate-check', title: 'Check', nodeKind: 'ai', edgeDirection: 'TB' },
      },
      {
        id: 'apply-change-proposal',
        type: 'flowNode',
        position: { x: 380, y: 244 },
        data: {
          id: 'apply-change-proposal',
          title: 'Apply',
          nodeKind: 'ai',
          edgeDirection: 'TB',
          onSuccess: 'gate-check',
        },
      },
    ];

    const edges = buildEdges(nodes);
    const backwardSuccessEdge = edges.find((edge) => edge.data?.label === 'on_success');

    expect(backwardSuccessEdge?.sourceHandle).toBe('main-source');
    expect(backwardSuccessEdge?.targetHandle).toBe('main-target');
    expect(backwardSuccessEdge?.data).toMatchObject({
      layoutKind: 'forward',
      routingKind: 'forward',
    });
    // Rendering must not fall back to React Flow's guessed path, even while
    // seed positions temporarily disagree with the semantic forward rank.
    expect(backwardSuccessEdge?.data?.geometry?.points.length).toBeGreaterThan(1);
    expect(backwardSuccessEdge?.data?.geometry?.points.every((point, index, points) => (
      index === 0 || point.x === points[index - 1]?.x || point.y === points[index - 1]?.y
    ))).toBe(true);
  });

  it('does not classify a top-bottom on_success from temporary positions', () => {
    const nodes: FlowGraphNode[] = [
      {
        id: 'start',
        type: 'flowNode',
        position: { x: 380, y: 0 },
        data: { id: 'start', title: 'Start', nodeKind: 'ai', edgeDirection: 'TB' },
      },
      {
        id: 'review',
        type: 'flowNode',
        position: { x: 380, y: 244 },
        data: {
          id: 'review',
          title: 'Review',
          nodeKind: 'ai',
          edgeDirection: 'TB',
          onSuccess: 'start',
        },
      },
      {
        id: 'right-side-neighbor',
        type: 'flowNode',
        position: { x: 760, y: 100 },
        data: {
          id: 'right-side-neighbor',
          title: 'Right Side Neighbor',
          nodeKind: 'ai',
          edgeDirection: 'TB',
        },
      },
    ];

    const successEdge = buildEdges(nodes).find((edge) => edge.data?.label === 'on_success');

    expect(successEdge?.sourceHandle).toBe('main-source');
    expect(successEdge?.targetHandle).toBe('main-target');
  });

  it('does not classify a left-right on_success from temporary positions', () => {
    const nodes: FlowGraphNode[] = [
      {
        id: 'start',
        type: 'flowNode',
        position: { x: 0, y: 260 },
        data: { id: 'start', title: 'Start', nodeKind: 'ai', edgeDirection: 'LR' },
      },
      {
        id: 'review',
        type: 'flowNode',
        position: { x: 500, y: 300 },
        data: {
          id: 'review',
          title: 'Review',
          nodeKind: 'ai',
          edgeDirection: 'LR',
          onSuccess: 'start',
        },
      },
      {
        id: 'top-side-neighbor',
        type: 'flowNode',
        position: { x: 300, y: 100 },
        data: {
          id: 'top-side-neighbor',
          title: 'Top Side Neighbor',
          nodeKind: 'ai',
          edgeDirection: 'LR',
        },
      },
    ];

    const successEdge = buildEdges(nodes).find((edge) => edge.data?.label === 'on_success');

    expect(successEdge?.sourceHandle).toBe('main-source');
    expect(successEdge?.targetHandle).toBe('main-target');
    expect(successEdge?.data?.loopBackEdgeIndex).toBeUndefined();
  });

  it('does not allocate feedback lanes to acyclic success transitions', () => {
    const nodes: FlowGraphNode[] = [
      {
        id: 'first-target',
        type: 'flowNode',
        position: { x: 380, y: 0 },
        data: { id: 'first-target', title: 'First target', nodeKind: 'ai', edgeDirection: 'TB' },
      },
      {
        id: 'first-source',
        type: 'flowNode',
        position: { x: 380, y: 244 },
        data: {
          id: 'first-source',
          title: 'First source',
          nodeKind: 'ai',
          edgeDirection: 'TB',
          onSuccess: 'first-target',
        },
      },
      {
        id: 'second-target',
        type: 'flowNode',
        position: { x: 380, y: 1000 },
        data: { id: 'second-target', title: 'Second target', nodeKind: 'ai', edgeDirection: 'TB' },
      },
      {
        id: 'second-source',
        type: 'flowNode',
        position: { x: 380, y: 1244 },
        data: {
          id: 'second-source',
          title: 'Second source',
          nodeKind: 'ai',
          edgeDirection: 'TB',
          onSuccess: 'second-target',
        },
      },
    ];

    const successEdges = buildEdges(nodes).filter((edge) => edge.data?.label === 'on_success');

    expect(successEdges.map((edge) => edge.data?.reworkLaneIndex)).toEqual([undefined, undefined]);
  });

  it('routes a backward on_success opposite an overlapping on_rework line', () => {
    const nodes: FlowGraphNode[] = [
      {
        id: 'start',
        type: 'flowNode',
        position: { x: 380, y: 0 },
        data: { id: 'start', title: 'Start', nodeKind: 'ai', edgeDirection: 'TB' },
      },
      {
        id: 'review',
        type: 'flowNode',
        position: { x: 380, y: 244 },
        data: {
          id: 'review',
          title: 'Review',
          nodeKind: 'human_approval',
          edgeDirection: 'TB',
          onSuccess: 'start',
          onRework: { transition: 'start', maxLoopCount: null, keepChanges: null, sessionPolicy: '' },
        },
      },
    ];

    const edges = buildEdges(nodes);
    const successEdge = edges.find((edge) => edge.data?.label === 'on_success');
    const reworkEdge = edges.find((edge) => edge.data?.label === 'on_rework');

    expect(reworkEdge?.data?.feedbackSide).toBe('right');
    expect(reworkEdge?.sourceHandle).toBe('loop-source');
    expect(reworkEdge?.targetHandle).toBe('loop-target');
    expect(successEdge?.sourceHandle).toBe('main-source');
    expect(successEdge?.targetHandle).toBe('main-target');
  });

  it('separates rework lanes only when their vertical ranges overlap', () => {
    const nodes: FlowGraphNode[] = [
      {
        id: 'first-review',
        type: 'flowNode',
        position: { x: 380, y: 244 },
        data: {
          id: 'first-review',
          title: 'First Review',
          nodeKind: 'human_approval',
          onRework: { transition: 'first-ai', maxLoopCount: null, keepChanges: null, sessionPolicy: '' },
        },
      },
      {
        id: 'first-ai',
        type: 'flowNode',
        position: { x: 380, y: 0 },
        data: { id: 'first-ai', title: 'First AI', nodeKind: 'ai' },
      },
      {
        id: 'second-review',
        type: 'flowNode',
        position: { x: 380, y: 732 },
        data: {
          id: 'second-review',
          title: 'Second Review',
          nodeKind: 'human_approval',
          onRework: { transition: 'second-ai', maxLoopCount: null, keepChanges: null, sessionPolicy: '' },
        },
      },
      {
        id: 'second-ai',
        type: 'flowNode',
        position: { x: 380, y: 488 },
        data: { id: 'second-ai', title: 'Second AI', nodeKind: 'ai' },
      },
    ];

    const edges = buildEdges(nodes);
    const reworkEdges = edges.filter((edge) => edge.data?.routeType === 'rework');

    expect(reworkEdges).toHaveLength(2);
    expect(reworkEdges[0]?.data?.reworkLaneIndex).toBe(0);
    expect(reworkEdges[1]?.data?.reworkLaneIndex).toBe(0);
  });

  it('keeps overlapping vertical rework lanes independent when they route on opposite sides', () => {
    const nodes: FlowGraphNode[] = [
      {
        id: 'readiness',
        type: 'flowNode',
        position: { x: 380, y: 0 },
        data: {
          id: 'readiness',
          title: 'Readiness',
          nodeKind: 'human_approval',
          onRework: { transition: 'correct-course', maxLoopCount: null, keepChanges: null, sessionPolicy: '' },
        },
      },
      {
        id: 'correct-course',
        type: 'flowNode',
        position: { x: 0, y: 244 },
        data: { id: 'correct-course', title: 'Correct Course', nodeKind: 'ai' },
      },
      {
        id: 'sprint-plan',
        type: 'flowNode',
        position: { x: 380, y: 488 },
        data: {
          id: 'sprint-plan',
          title: 'Sprint Plan',
          nodeKind: 'human_approval',
          onRework: { transition: 'sprint-ai', maxLoopCount: null, keepChanges: null, sessionPolicy: '' },
        },
      },
      {
        id: 'sprint-ai',
        type: 'flowNode',
        position: { x: 380, y: 244 },
        data: { id: 'sprint-ai', title: 'Sprint AI', nodeKind: 'ai' },
      },
    ];

    const edges = buildEdges(nodes);
    const readinessEdge = edges.find((edge) => edge.source === 'readiness');
    const sprintPlanEdge = edges.find((edge) => edge.source === 'sprint-plan');

    expect(readinessEdge?.sourceHandle).toBe('rework-source');
    expect(readinessEdge?.targetHandle).toBe('rework-target');
    expect(sprintPlanEdge?.sourceHandle).toBe('loop-source');
    expect(sprintPlanEdge?.targetHandle).toBe('loop-target');
    expect(readinessEdge?.data?.reworkLaneIndex).toBe(0);
    expect(sprintPlanEdge?.data?.reworkLaneIndex).toBe(0);
  });

  it('routes rework through the less occupied side when the target is nearly same-column', () => {
    const nodes: FlowGraphNode[] = [
      {
        id: 'approve-change',
        type: 'flowNode',
        position: { x: 380, y: 488 },
        data: {
          id: 'approve-change',
          title: 'Approve Change',
          nodeKind: 'human_approval',
          edgeDirection: 'TB',
          onRework: { transition: 'generate-change', maxLoopCount: null, keepChanges: null, sessionPolicy: '' },
        },
      },
      {
        id: 'generate-change',
        type: 'flowNode',
        position: { x: 400, y: 244 },
        data: {
          id: 'generate-change',
          title: 'Generate Change',
          nodeKind: 'ai',
          edgeDirection: 'TB',
        },
      },
      {
        id: 'right-side-neighbor',
        type: 'flowNode',
        position: { x: 760, y: 320 },
        data: {
          id: 'right-side-neighbor',
          title: 'Right Side Neighbor',
          nodeKind: 'ai',
          edgeDirection: 'TB',
        },
      },
    ];

    const edges = buildEdges(nodes);
    const reworkEdge = edges.find((edge) => edge.data?.label === 'on_rework');

    expect(reworkEdge?.sourceHandle).toBe('rework-source');
    expect(reworkEdge?.targetHandle).toBe('rework-target');
    expect(reworkEdge?.data?.reworkLaneIndex).toBe(0);
  });

  it('keeps acyclic custom progression grey without treating it as feedback', () => {
    const nodes: FlowGraphNode[] = [
      {
        id: 'plan',
        type: 'flowNode',
        position: { x: 380, y: 0 },
        data: { id: 'plan', title: 'Plan', nodeKind: 'ai', edgeDirection: 'TB' },
      },
      {
        id: 'implement',
        type: 'flowNode',
        position: { x: 380, y: 244 },
        data: { id: 'implement', title: 'Implement', nodeKind: 'ai', edgeDirection: 'TB' },
      },
      {
        id: 'router',
        type: 'flowNode',
        position: { x: 380, y: 488 },
        data: {
          id: 'router',
          title: 'Router',
          nodeKind: 'ai',
          edgeDirection: 'TB',
          routingType: 'dynamic',
          customHandlers: [
            { name: 'on_bad_intent', transition: 'plan', maxLoopCount: 10, sessionPolicy: 'new_session' },
            { name: 'on_bad_spec', transition: 'implement', maxLoopCount: 10, sessionPolicy: 'new_session' },
          ],
        },
      },
    ];

    const edges = buildEdges(nodes);
    const badIntentEdge = edges.find((edge) => edge.data?.label === 'on_bad_intent');
    const badSpecEdge = edges.find((edge) => edge.data?.label === 'on_bad_spec');

    expect(badIntentEdge?.sourceHandle).toBe('main-source');
    expect(badIntentEdge?.targetHandle).toBe('main-target');
    expect(badSpecEdge?.sourceHandle).toBe('main-source');
    expect(badSpecEdge?.targetHandle).toBe('main-target');
    expect(badIntentEdge?.data?.routingKind).toBe('forward');
    expect(badSpecEdge?.data?.routingKind).toBe('forward');
    expect(badIntentEdge?.markerEnd).toEqual({ type: 'arrowclosed', color: 'var(--text-muted)' });
    expect(badSpecEdge?.markerEnd).toEqual({ type: 'arrowclosed', color: 'var(--text-muted)' });
    expect(badIntentEdge?.data?.reworkLaneIndex).toBeUndefined();
    expect(badSpecEdge?.data?.reworkLaneIndex).toBeUndefined();
  });
});

describe('approval role contract parser paths', () => {
  it('preserves raw approval fields on the plain parser path', () => {
    const nodes = parseFlowYaml('nodes:\n  - id: review\n    type: human_approval\n    assignee: dev\n    reviewers: [qa, sa]', 'review');
    expect(nodes[0]?.data.assignee).toBe('dev');
    expect(nodes[0]?.data.reviewers).toEqual(['qa', 'sa']);
  });

  it('plain parser preserves legacy field for server validation', () => {
    expect(parseFlowYaml('nodes:\n  - id: review\n    type: human_approval\n    allowed_roles: null', 'review')[0]?.data.rawNode?.allowed_roles).toBeNull();
  });
});

describe('effective approval kinds before assignment validation', () => {
  const representations = [
    'type: gate\n    gate_kind: human_approval',
    'type: "  GATE  "\n    gate_kind: human_approval',
    'type: human_approval\n    node_kind: " HUMAN-APPROVAL "',
    'type: human_approval\n    node_kind: "Human Approval"',
    'type: gate\n    node_kind: human_approval',
    'type: gate\n    node_kind: "  "\n    gate_kind: human_approval',
  ];
  it.each(representations.flatMap(kind => ['null', '[]', '[PRODUCT_OWNER]'].map(value => [kind, value])))('preserves old field for %s = %s through both parsers', (kind, value) => {
    const yaml = `nodes:\n  - id: review\n    ${kind}\n    allowed_roles: ${value}`;
    const expected = value === 'null' ? null : value === '[]' ? [] : ['PRODUCT_OWNER'];
    expect(parseFlowYaml(yaml, 'review')[0]?.data.rawNode?.allowed_roles).toEqual(expected);
    expect(parseFlowYamlWithMeta(yaml)?.nodes[0]?.data.rawNode?.allowed_roles).toEqual(expected);
  });
});
