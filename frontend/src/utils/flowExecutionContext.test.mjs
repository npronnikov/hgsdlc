import assert from 'node:assert/strict';
import { describe, it } from 'node:test';

import {
  isExecutionContextSourceNodeRequired,
  shouldShowExecutionContextSourceNode,
} from './flowExecutionContext.js';

describe('flow execution context source node visibility', () => {
  it('shows source node selector for run-scoped artifact lookups', () => {
    assert.equal(shouldShowExecutionContextSourceNode('run'), true);
    assert.equal(isExecutionContextSourceNodeRequired('run'), true);
  });

  it('shows source node selector as optional for project-scoped artifact lookups', () => {
    assert.equal(shouldShowExecutionContextSourceNode('project'), true);
    assert.equal(isExecutionContextSourceNodeRequired('project'), false);
  });
});
