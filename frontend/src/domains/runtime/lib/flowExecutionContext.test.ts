import { describe, it, expect } from 'vitest';

import {
  isExecutionContextSourceNodeRequired,
  shouldShowExecutionContextSourceNode,
} from './flowExecutionContext';

describe('flow execution context source node visibility', () => {
  it('shows source node selector for run-scoped artifact lookups', () => {
    expect(shouldShowExecutionContextSourceNode('run')).toBe(true);
    expect(isExecutionContextSourceNodeRequired('run')).toBe(true);
  });

  it('shows source node selector as optional for project-scoped artifact lookups', () => {
    expect(shouldShowExecutionContextSourceNode('project')).toBe(true);
    expect(isExecutionContextSourceNodeRequired('project')).toBe(false);
  });
});
