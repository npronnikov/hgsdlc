import { describe, it, expect } from 'vitest';

import { validateFlow, validateFlowIssues } from './flowValidator';
import type { FlowGraphNode, FlowNodeData, FlowMetadata } from './types';

function nodeWithMutation(path: string, scope = 'project'): FlowGraphNode {
  const data: FlowNodeData = {
    type: 'command' as never,
    onSuccess: 'end',
    executionContext: [],
    expectedMutations: [{ path, scope, required: true }],
    producedArtifacts: [],
  };
  return { id: 'ai', data } as FlowGraphNode;
}

function terminalNode(): FlowGraphNode {
  const data: FlowNodeData = {
    type: 'terminal' as never,
    executionContext: [],
  };
  return { id: 'end', data } as FlowGraphNode;
}

function baseMeta(overrides: Partial<FlowMetadata>): FlowMetadata {
  return {
    flowId: 'f1',
    title: 't',
    description: '',
    startNodeId: 'ai',
    failureNodeId: 'end',
    codingAgent: 'codex',
    teamCode: '',
    platformCode: '',
    tags: [],
    flowKind: '',
    riskLevel: '',
    scope: '',
    forkedFrom: '',
    lifecycleStatus: '',
    publicationStatus: '',
    failOnMissingDeclaredOutput: false,
    failOnMissingExpectedMutation: false,
    multirepository: false,
    responseSchema: '',
    ...overrides,
  };
}

describe('flowValidator multirepository project paths', () => {
  it('requires alias:path for project paths when multirepository is enabled', () => {
    const errors = validateFlow(
      [nodeWithMutation('src/App.java'), terminalNode()],
      baseMeta({ multirepository: true }),
      [],
      [],
    );

    expect(
      errors.includes('multirepository project path must use alias:path: ai -> src/App.java'),
    ).toBe(true);
  });

  it('rejects alias:path for project paths when multirepository is disabled', () => {
    const errors = validateFlow(
      [nodeWithMutation('backend:src/App.java'), terminalNode()],
      baseMeta({ multirepository: false }),
      [],
      [],
    );

    expect(
      errors.includes('single-repository project path must not use alias:path: ai -> backend:src/App.java'),
    ).toBe(true);
  });
});

describe('flowValidator cyclic on_success max_loop_count', () => {
  it('accepts cyclic on_success when parsed max_loop_count is present', () => {
    const data: FlowNodeData = {
      type: 'ai' as never,
      routingType: 'static',
      instruction: 'Apply change proposal',
      onSuccess: 'ai-apply-change-proposal',
      onSuccessMaxLoopCount: 5,
      executionContext: [],
      expectedMutations: [],
      producedArtifacts: [],
    };
    const errors = validateFlow(
      [
        { id: 'ai-apply-change-proposal', data } as FlowGraphNode,
        terminalNode(),
      ],
      baseMeta({
        startNodeId: 'ai-apply-change-proposal',
        failureNodeId: 'end',
      }),
      [],
      [],
    );

    expect(
      errors.includes('max_loop_count is required for cyclic transition on_success on node: ai-apply-change-proposal'),
    ).toBe(false);
  });
});

describe('flowValidator mcp refs', () => {
  it('allows mcp_refs only for AI nodes', () => {
    const errors = validateFlow(
      [
        {
          id: 'prepare-context',
          position: { x: 0, y: 0 },
          data: {
            type: 'command' as never,
            mcpRefs: ['github'],
            onSuccess: 'end',
            executionContext: [],
            expectedMutations: [],
            producedArtifacts: [],
          },
        } as FlowGraphNode,
        terminalNode(),
      ],
      baseMeta({ startNodeId: 'prepare-context', failureNodeId: 'end' }),
      [],
      [],
    );

    expect(errors).toContain('mcp_refs are allowed only for AI nodes: prepare-context');
  });

  it('reports an MCP ref that is absent from the loaded server catalog', () => {
    const errors = validateFlow(
      [
        {
          id: 'implement',
          position: { x: 0, y: 0 },
          data: {
            type: 'ai' as never,
            mcpRefs: ['github'],
            instruction: 'Implement',
            onSuccess: 'end',
            executionContext: [],
            expectedMutations: [],
            producedArtifacts: [],
          },
        } as FlowGraphNode,
        terminalNode(),
      ],
      baseMeta({ startNodeId: 'implement', failureNodeId: 'end' }),
      [],
      [],
      undefined,
      [],
      true,
    );

    expect(errors).toContain('MCP server not found: github');
  });

  it('reports an MCP ref that points to a disabled server', () => {
    const errors = validateFlow(
      [
        {
          id: 'implement',
          position: { x: 0, y: 0 },
          data: {
            type: 'ai' as never,
            mcpRefs: ['GitHub'],
            instruction: 'Implement',
            onSuccess: 'end',
            executionContext: [],
            expectedMutations: [],
            producedArtifacts: [],
          },
        } as FlowGraphNode,
        terminalNode(),
      ],
      baseMeta({ startNodeId: 'implement', failureNodeId: 'end' }),
      [],
      [],
      undefined,
      [{
        key: 'github',
        name: 'github',
        description: '',
        scope: 'organization',
        status: 'disabled',
        version: '',
        canonical: 'github',
        enabled: false,
      }],
      true,
    );

    expect(errors).toContain('MCP server is disabled: GitHub');
  });

  it('does not report missing MCP refs before the server catalog is loaded', () => {
    const errors = validateFlow(
      [
        {
          id: 'implement',
          position: { x: 0, y: 0 },
          data: {
            type: 'ai' as never,
            mcpRefs: ['github'],
            instruction: 'Implement',
            onSuccess: 'end',
            executionContext: [],
            expectedMutations: [],
            producedArtifacts: [],
          },
        } as FlowGraphNode,
        terminalNode(),
      ],
      baseMeta({ startNodeId: 'implement', failureNodeId: 'end' }),
      [],
      [],
      undefined,
      [],
      false,
    );

    expect(errors).not.toContain('MCP server not found: github');
  });
});

describe('flowValidator structured issues', () => {
  it('associates a node validation issue with the node that caused it', () => {
    const issues = validateFlowIssues(
      [
        {
          id: 'prepare-context',
          position: { x: 0, y: 0 },
          data: {
            type: 'command' as never,
            mcpRefs: ['github'],
            onSuccess: 'end',
            executionContext: [],
            expectedMutations: [],
            producedArtifacts: [],
          },
        } as FlowGraphNode,
        terminalNode(),
      ],
      baseMeta({ startNodeId: 'prepare-context', failureNodeId: 'end' }),
      [],
      [],
    );

    expect(issues).toContainEqual({
      message: 'mcp_refs are allowed only for AI nodes: prepare-context',
      nodeId: 'prepare-context',
    });
  });

  it('links a flow-level reference error to the existing referenced node', () => {
    const issues = validateFlowIssues(
      [nodeWithMutation('src/App.java'), terminalNode()],
      baseMeta({ failureNodeId: 'ai' }),
      [],
      [],
    );

    expect(issues).toContainEqual({
      message: 'failure_node_id must reference terminal node: ai',
      nodeId: 'ai',
    });
  });

  it('links a duplicate ID error to the duplicated node ID', () => {
    const issues = validateFlowIssues(
      [terminalNode(), terminalNode()],
      baseMeta({ startNodeId: 'end', failureNodeId: 'end' }),
      [],
      [],
    );

    expect(issues).toContainEqual({
      message: 'Duplicate node ID: end',
      nodeId: 'end',
    });
  });
});

// Регрессии adversarial-ревью: валидатор обязан зеркалить серверные правила для
// кастомных хендлеров, иначе редактор узнаёт о проблеме только ошибкой 400.
describe('flowValidator custom handler contracts', () => {
  function aiStaticNode(customHandlers: FlowNodeData['customHandlers']): FlowGraphNode {
    const data: FlowNodeData = {
      type: 'ai',
      routingType: 'static',
      onSuccess: 'end',
      instruction: 'Do work',
      customHandlers,
      executionContext: [],
      producedArtifacts: [],
      expectedMutations: [],
    };
    return { id: 'ai', data } as FlowGraphNode;
  }

  it('flagает кастомные хендлеры у ai-static (сервер требует ровно один on_success)', () => {
    const errors = validateFlow(
      [aiStaticNode([{ name: 'on_review', transition: 'end', maxLoopCount: null, sessionPolicy: '' }]), terminalNode()],
      baseMeta({}),
      [],
      [],
    );

    expect(errors.some((err) => err.includes('must contain exactly one handler on_success'))).toBe(true);
  });

  it('не flagает кастомные хендлеры у ai-dynamic', () => {
    const errors = validateFlow(
      [aiStaticNode([{ name: 'on_review', transition: 'end', maxLoopCount: null, sessionPolicy: '' }]), terminalNode()].map(
        (node) => (node.id === 'ai'
          ? { ...node, data: { ...node.data, routingType: 'dynamic' as const } }
          : node),
      ),
      baseMeta({}),
      [],
      [],
    );

    expect(errors.some((err) => err.includes('exactly one handler'))).toBe(false);
  });

  it('требует transition у кастомного хендлера (иначе он молча исчезнет из YAML)', () => {
    const errors = validateFlow(
      [aiStaticNode([{ name: 'on_route_1', transition: '', maxLoopCount: null, sessionPolicy: '' }]), terminalNode()],
      baseMeta({}),
      [],
      [],
    );

    expect(errors.some((err) => err.includes('Handler transition is required for on_route_1'))).toBe(true);
  });

  it('запрещает дубликаты имён кастомных хендлеров', () => {
    const errors = validateFlow(
      [aiStaticNode([
        { name: 'on_clarify', transition: 'end', maxLoopCount: null, sessionPolicy: '' },
        { name: 'on_clarify', transition: 'end', maxLoopCount: null, sessionPolicy: '' },
      ]), terminalNode()],
      baseMeta({}),
      [],
      [],
    );

    expect(errors.some((err) => err.includes('duplicate handler name on_clarify'))).toBe(true);
  });

  it('допускает retry_policy на command (серверная схема его объявляет)', () => {
    const data: FlowNodeData = {
      type: 'command',
      onSuccess: 'end',
      retryPolicy: { attempts: 3, onErrors: ['transient'] },
      executionContext: [],
      producedArtifacts: [],
      expectedMutations: [],
    };
    const errors = validateFlow([{ id: 'cmd', data } as FlowGraphNode, terminalNode()], baseMeta({}), [], []);

    expect(errors.some((err) => err.includes('retry_policy'))).toBe(false);
  });
});

describe('approval graph validation', () => {
  it.each([{ reviewers: ['qa', 'QA'] }, { reviewers: ['TEAM_MEMBER'] }, { assignee: 'ADMIN' }, { allowedRoles: [] }, { rawNode: { allowed_roles: null } }])('leaves assignment validation to backend: %s', fields => {
    const node: FlowGraphNode = { id: 'review', position: { x: 0, y: 0 }, data: { type: 'human_approval', executionContext: [], onApprove: 'end', onRework: { transition: 'review', maxLoopCount: 1, keepChanges: null, sessionPolicy: '' }, ...fields } };
    const issues = validateFlowIssues([node, terminalNode()], baseMeta({ startNodeId: 'review' }), [], []);
    expect(issues.some(issue => issue.nodeId === 'review' && issue.message.includes('value='))).toBe(false);
  });
});

// external_gate требует on_rework (сервер: FlowValidator.validateExternalGate) — общее
// правило «on_rework разрешён не для всех видов» не должно давать ложную ошибку.
describe('flowValidator external_gate on_rework', () => {
  it('does not flag external_gate on_rework as kind-not-allowed', () => {
    const node: FlowGraphNode = {
      id: 'ci-gate',
      position: { x: 0, y: 0 },
      data: {
        type: 'external_gate',
        adapterType: 'jenkins',
        onSuccess: 'end',
        onRework: { transition: 'end', maxLoopCount: 2, keepChanges: true, sessionPolicy: 'resume_previous_session' },
        customHandlers: [{ name: 'on_timeout', transition: 'end', maxLoopCount: null, sessionPolicy: '' }],
        executionContext: [],
        producedArtifacts: [],
        expectedMutations: [],
      },
    };
    const errors = validateFlow([node, terminalNode()], baseMeta({ startNodeId: 'ci-gate' }), [], []);

    expect(errors.some((err) => err.includes('on_rework is allowed only for'))).toBe(false);
  });
});
