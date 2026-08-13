import { describe, it, expect, beforeEach } from 'vitest';
import {
  setFlowEditorLiveState,
  resetFlowEditorLiveState,
  buildFlowEditorChanges,
} from './flowEditorLiveState';

describe('buildFlowEditorChanges (pure store reader)', () => {
  beforeEach(() => {
    resetFlowEditorLiveState();
  });

  it('empty store -> []', () => {
    expect(buildFlowEditorChanges()).toEqual([]);
  });

  it('published snapshot -> single change with live fields', () => {
    setFlowEditorLiveState({
      flowId: 'f-1',
      currentYaml: 'id: f-1\nnodes:\n  - id: n1\n',
      selectedNodeId: 'n1',
      validationErrors: ['missing field'],
    });
    expect(buildFlowEditorChanges()).toEqual([
      {
        currentYaml: 'id: f-1\nnodes:\n  - id: n1\n',
        selectedNodeId: 'n1',
        validationErrors: ['missing field'],
      },
    ]);
  });

  it('reset clears the snapshot -> []', () => {
    setFlowEditorLiveState({
      flowId: 'f-1',
      currentYaml: 'x',
      selectedNodeId: null,
      validationErrors: [],
    });
    expect(buildFlowEditorChanges().length).toBe(1);
    resetFlowEditorLiveState();
    expect(buildFlowEditorChanges()).toEqual([]);
  });

  it('null publish clears the snapshot -> []', () => {
    setFlowEditorLiveState({
      flowId: 'f-1',
      currentYaml: 'x',
      selectedNodeId: null,
      validationErrors: [],
    });
    setFlowEditorLiveState(null);
    expect(buildFlowEditorChanges()).toEqual([]);
  });

  it('head-caps an oversized live yaml', () => {
    const huge = 'x'.repeat(20_000);
    setFlowEditorLiveState({
      flowId: 'f-1',
      currentYaml: huge,
      selectedNodeId: null,
      validationErrors: [],
    });
    const changes = buildFlowEditorChanges();
    expect(changes.length).toBe(1);
    const yaml = changes[0]!.currentYaml!;
    // Cap is 16_000 + truncation marker suffix.
    expect(yaml.length).toBeLessThan(huge.length);
    expect(yaml.startsWith('x'.repeat(16_000))).toBe(true);
    expect(yaml.endsWith('…[truncated]')).toBe(true);
  });

  it('publishes an unsaved brand-new flow (no flowId but has yaml)', () => {
    setFlowEditorLiveState({
      flowId: null,
      currentYaml: 'id: new-flow\n',
      selectedNodeId: null,
      validationErrors: [],
    });
    expect(buildFlowEditorChanges().length).toBe(1);
  });
});
