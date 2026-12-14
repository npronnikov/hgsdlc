import { expect, it, vi } from 'vitest';
import { fireEvent, render, screen } from '@testing-library/react';
import { RunDebugTab } from './RunDebugTab';
import { ExecutionTimeline } from './ExecutionTimeline';
import { TimelineSidePanel } from './TimelineSidePanel';

vi.mock('@domains/runtime/flow-graph', () => ({
  LiveGraph: (props: { selectedNodeId?: string; focusRequest?: { nodeId: string } | null }) => (
    <div data-testid="debug-live-graph" data-selected={props.selectedNodeId}
      data-focused={props.focusRequest?.nodeId} />
  ),
}));

it('keeps the selected attempt and graph focus in sync with Run Console', () => {
  render(<RunDebugTab
    run={{ run_id: 'run-1', flow_snapshot: { nodes: [] }, current_node_id: 'node-a' }}
    nodeExecutions={[]}
    isActive={false}
    selectedRunId="run-1"
    selectedNodeId="node-b"
    graphFocusRequest={{ runId: 'run-1', nodeId: 'node-b', requestId: 1 }}
    onNodeClick={vi.fn()}
  />);
  expect(screen.getByTestId('debug-live-graph')).toHaveAttribute('data-selected', 'node-b');
  expect(screen.getByTestId('debug-live-graph')).toHaveAttribute('data-focused', 'node-b');
});

it('marks the selected timeline attempt and invokes its selection handler', () => {
  const onSelectExec = vi.fn();
  render(<ExecutionTimeline
    nodeExecutions={[{
      node_execution_id: 'attempt-2', node_id: 'node-b', node_kind: 'ai',
      attempt_no: 2, status: 'failed',
    }]}
    selectedNodeExecutionId="attempt-2"
    onSelectExec={onSelectExec}
  />);
  const attempt = screen.getByRole('button', { pressed: true });
  expect(attempt).toHaveClass('run-console-debug-exec-item', 'is-active');
  fireEvent.click(attempt);
  expect(onSelectExec).toHaveBeenCalledWith(expect.objectContaining({ node_execution_id: 'attempt-2' }));
});

it('shows preparation in the debugger timeline and clears it when a run is cancelled', () => {
  const props = { nodeExecutions: [], onSelectExec: vi.fn(), onHide: vi.fn() };
  const { rerender } = render(<TimelineSidePanel {...props} runStatus="created" />);
  expect(screen.getByRole('status')).toHaveTextContent('Preparing workspace and checking out repositories');

  rerender(<TimelineSidePanel {...props} runStatus="cancelled" />);
  expect(screen.queryByText('Preparing workspace and checking out repositories')).not.toBeInTheDocument();
  expect(screen.getByText('No executions yet')).toBeVisible();
});
