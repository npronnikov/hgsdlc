import { describe, expect, it } from 'vitest';
import { canOpenDebugRun, type CanOpenDebugRunInput } from './canOpenDebugRun';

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
