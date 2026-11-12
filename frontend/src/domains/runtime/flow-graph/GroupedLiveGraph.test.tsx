import { act, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import type { ReactNode } from 'react';
import type { FlowGraphNode } from '../lib/types';
import { LiveGraph } from './LiveGraph';
import { layoutFlowGroupBlocks } from '../lib/flowElkLayout';

const state = vi.hoisted(() => ({ nodes: [] as FlowGraphNode[], fitView: vi.fn(() => true), setCenter: vi.fn(), updateInternals: vi.fn() }));
vi.mock('../lib/flowElkLayout', async (original) => ({
  ...(await original<typeof import('../lib/flowElkLayout')>()),
  layoutFlowGroupBlocks: vi.fn(async (nodes: FlowGraphNode[]) => nodes),
}));
vi.mock('reactflow', async (original) => ({
  ...(await original<typeof import('reactflow')>()),
  ReactFlowProvider: ({ children }: { children: ReactNode }) => <>{children}</>,
  ReactFlow: ({ nodes }: { nodes: FlowGraphNode[] }) => {
    state.nodes = nodes;
    return <div>{nodes.map((node) => node.data.groupView
      ? <button key={node.id} onClick={node.data.groupView.onToggle}>{node.data.title}:{String(node.data.groupView.collapsed)}:{node.data.runStatus}</button>
      : <span key={node.id}>{node.id}</span>)}</div>;
  },
  useReactFlow: () => ({ fitView: state.fitView, setCenter: state.setCenter }),
  useUpdateNodeInternals: () => state.updateInternals,
  useStore: (selector: (value: unknown) => unknown) => selector({
    nodeInternals: new Map(state.nodes.map((node) => [node.id, { ...node, width: 300, height: 104 }])),
  }),
}));

const snapshot = {
  id: 'flow', groups: [{ id: 'one', title: 'First' }, { id: 'two', title: 'Second' }], start_node_id: 'a',
  nodes: [{ id: 'a', type: 'command', group_id: 'one', on_success: { transition: 'b' } },
    { id: 'b', type: 'command', group_id: 'two', on_success: { transition: 'done' } },
    { id: 'done', type: 'terminal', group_id: 'two' }],
};
const executions = [{ node_id: 'a', started_at: '2026-01-01T00:00:00Z', status: 'running' }];
beforeEach(() => { state.nodes = []; state.fitView.mockClear(); state.setCenter.mockClear(); vi.mocked(layoutFlowGroupBlocks).mockClear(); });

describe('grouped live graphs', () => {
  it('defaults collapsed, keeps expansion through polling and direction, and resets for another run', async () => {
    const props = { flowSnapshot: snapshot, nodeExecutions: executions, activeNodeId: 'a', runStatus: 'running', graphIdentity: 'run-one', isActive: true };
    const { rerender } = render(<LiveGraph {...props} />);
    await waitFor(() => expect(state.nodes).toHaveLength(2));
    expect(screen.queryByText('a')).toBeNull();
    fireEvent.click(screen.getByText('First:true:running'));
    await screen.findByText('a');
    await act(async () => undefined);
    const count = vi.mocked(layoutFlowGroupBlocks).mock.calls.length;
    rerender(<LiveGraph {...props} flowSnapshot={structuredClone(snapshot)} nodeExecutions={[{ ...executions[0]!, status: 'waiting_gate' }]} />);
    expect(screen.getByText('First:false:waiting_gate')).toBeTruthy();
    expect(layoutFlowGroupBlocks).toHaveBeenCalledTimes(count);
    rerender(<LiveGraph {...props} initialDirection="LR" />);
    await waitFor(() => expect(state.nodes.find((node) => node.id === 'a')?.data.edgeDirection).toBe('LR'));
    expect(screen.getByText('First:false:running')).toBeTruthy();
    rerender(<LiveGraph {...props} graphIdentity="run-two" />);
    await screen.findByText('First:true:running');
    expect(screen.queryByText('a')).toBeNull();
  });

  it('expands a hidden timeline target and keeps manual focus until active execution changes', async () => {
    const props = { flowSnapshot: snapshot, nodeExecutions: executions, activeNodeId: 'a', graphIdentity: 'run-one', isActive: true };
    const { rerender } = render(<LiveGraph {...props} />);
    await act(async () => undefined);
    const focusRequest = { nodeId: 'b', requestId: 1 };
    rerender(<LiveGraph {...props} focusRequest={focusRequest} />);
    await waitFor(() => expect(state.fitView).toHaveBeenCalledWith(expect.objectContaining({ nodes: [expect.objectContaining({ id: 'b' })] })));
    const calls = state.setCenter.mock.calls.length;
    rerender(<LiveGraph {...props} flowSnapshot={structuredClone(snapshot)} focusRequest={focusRequest} />);
    expect(state.setCenter).toHaveBeenCalledTimes(calls);
    rerender(<LiveGraph {...props} activeNodeId="b" focusRequest={focusRequest} />);
    await waitFor(() => expect(state.setCenter.mock.calls.length).toBeGreaterThan(calls));
  });
});
