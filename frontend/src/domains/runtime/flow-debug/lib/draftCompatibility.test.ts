import { expect, it } from 'vitest';
import { summarizeDraftChanges, summarizeFlowNodes } from './draftCompatibility';

it('identifies added external gates without misreading shifted node paths as edits', () => {
  const before = summarizeFlowNodes([
    { id: 'start', title: 'Start', type: 'ai' },
    { id: 'build', title: 'Build', type: 'command' },
  ]);
  const after = summarizeFlowNodes([
    { id: 'start', title: 'Start', type: 'ai' },
    { id: 'approval', title: 'Approval', type: 'external_gate' },
    { id: 'build', title: 'Build', type: 'command' },
  ]);

  expect(summarizeDraftChanges(['nodes[1].id', 'nodes[1].type', 'nodes[2]'], before, after))
    .toEqual([{ key: 'addedExternalGates', names: 'Approval' }]);
});
