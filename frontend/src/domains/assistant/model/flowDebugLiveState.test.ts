import { afterEach, describe, expect, it } from 'vitest';
import { buildFlowDebugChanges, setFlowDebugDraftState, setFlowDebugLiveState } from './flowDebugLiveState';
import { derivePageContext } from './pageContext';

describe('debug assistant live context', () => {
  afterEach(() => {
    setFlowDebugLiveState(null);
    setFlowDebugDraftState(null);
  });

  const publish = (): void => setFlowDebugLiveState({
    flowId: 'flow', flowCanonicalName: 'flow@1.2', runId: 'run-1',
    selectedNodeId: 'ai', selectedNodeExecutionId: 'attempt-2', draftDirty: true, tab: 'edit',
  });
  const page = derivePageContext('/flow-debug', '?flowId=flow&runId=run-1');

  it('sends the selected attempt and live draft, including an empty edited document', () => {
    publish();
    setFlowDebugDraftState({ canonicalName: 'flow@1.2', yaml: 'instruction: unsaved' });
    expect(buildFlowDebugChanges(page)).toEqual([{
      flowCanonicalName: 'flow@1.2', selectedNodeId: 'ai', selectedNodeExecutionId: 'attempt-2',
      currentYaml: 'instruction: unsaved', draftDirty: true, tab: 'edit',
    }]);
    setFlowDebugDraftState({ canonicalName: 'flow@1.2', yaml: '' });
    expect(buildFlowDebugChanges(page)[0]?.currentYaml).toBe('');
  });

  it('does not leak previous run, flow or draft-version state during navigation', () => {
    publish();
    expect(buildFlowDebugChanges(derivePageContext('/flow-debug', '?flowId=other&runId=run-1'))).toEqual([]);
    expect(buildFlowDebugChanges(derivePageContext('/flow-debug', '?flowId=flow&runId=run-2'))).toEqual([]);
    setFlowDebugDraftState({ canonicalName: 'flow@1.1', yaml: 'old' });
    expect(buildFlowDebugChanges(page)[0]?.currentYaml).toBeUndefined();
    setFlowDebugLiveState(null);
    expect(buildFlowDebugChanges(page)).toEqual([]);
  });

  it('marks incomplete YAML instead of presenting its head as a full document', () => {
    publish();
    setFlowDebugDraftState({ canonicalName: 'flow@1.2', yaml: 'x'.repeat(20_000) });
    expect(buildFlowDebugChanges(page)[0]?.currentYaml).toBe('x'.repeat(16_000) + '…[truncated]');
  });
});
