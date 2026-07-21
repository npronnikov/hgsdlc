import { describe, it, expect } from 'vitest';

import { validateFlow } from './flowValidator';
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
