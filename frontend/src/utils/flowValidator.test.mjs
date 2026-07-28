import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { validateFlow } from './flowValidator.js';

function nodeWithMutation(path, scope = 'project') {
  return {
    id: 'ai',
    data: {
      type: 'command',
      onSuccess: 'end',
      executionContext: [],
      expectedMutations: [{ path, scope, required: true }],
      producedArtifacts: [],
    },
  };
}

function terminalNode() {
  return {
    id: 'end',
    data: {
      type: 'terminal',
      executionContext: [],
    },
  };
}

describe('flowValidator multirepository project paths', () => {
  it('requires alias:path for project paths when multirepository is enabled', () => {
    const errors = validateFlow(
      [nodeWithMutation('src/App.java'), terminalNode()],
      { startNodeId: 'ai', failureNodeId: 'end', codingAgent: 'codex', multirepository: true },
      [],
      [],
    );

    assert.ok(errors.includes('multirepository project path must use alias:path: ai -> src/App.java'));
  });

  it('rejects alias:path for project paths when multirepository is disabled', () => {
    const errors = validateFlow(
      [nodeWithMutation('backend:src/App.java'), terminalNode()],
      { startNodeId: 'ai', failureNodeId: 'end', codingAgent: 'codex', multirepository: false },
      [],
      [],
    );

    assert.ok(errors.includes('single-repository project path must not use alias:path: ai -> backend:src/App.java'));
  });

  it('rejects opencode runtime metadata as a repository alias', () => {
    const errors = validateFlow(
      [nodeWithMutation('.opencode:notes.md'), terminalNode()],
      { startNodeId: 'ai', failureNodeId: 'end', codingAgent: 'opencode', multirepository: true },
      [],
      [],
    );

    assert.ok(errors.includes('repository alias must be a safe folder name: .opencode'));
  });
});

describe('flowValidator cyclic on_success max_loop_count', () => {
  it('accepts cyclic on_success when parsed max_loop_count is present', () => {
    const errors = validateFlow(
      [
        {
          id: 'ai-apply-change-proposal',
          data: {
            type: 'ai',
            routingType: 'static',
            instruction: 'Apply change proposal',
            onSuccess: 'ai-apply-change-proposal',
            onSuccessMaxLoopCount: 5,
            executionContext: [],
            expectedMutations: [],
            producedArtifacts: [],
          },
        },
        terminalNode(),
      ],
      {
        startNodeId: 'ai-apply-change-proposal',
        failureNodeId: 'end',
        codingAgent: 'codex',
      },
      [],
      [],
    );

    assert.ok(!errors.includes('max_loop_count is required for cyclic transition on_success on node: ai-apply-change-proposal'));
  });
});
