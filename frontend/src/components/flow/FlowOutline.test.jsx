import { fireEvent, render, screen } from '@testing-library/react';
import { describe, expect, it, vi } from 'vitest';
import { FlowOutline } from './FlowOutline.jsx';

const nodes = [
  { id: 'analyze', data: { title: 'Analyze request', nodeKind: 'ai' } },
  { id: 'approve', data: { title: 'Approve result', nodeKind: 'human_approval' } },
];

describe('FlowOutline', () => {
  it('shows node count, active selection, and selects a node', () => {
    const onSelectNode = vi.fn();
    render(
      <FlowOutline
        nodes={nodes}
        selectedNodeId="approve"
        onSelectNode={onSelectNode}
      />,
    );

    expect(screen.getByText('2 nodes')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Select node approve' })).toHaveAttribute('aria-current', 'true');

    fireEvent.click(screen.getByRole('button', { name: 'Select node analyze' }));
    expect(onSelectNode).toHaveBeenCalledWith('analyze');
  });

  it('renders an explicit empty state', () => {
    render(<FlowOutline nodes={[]} selectedNodeId={null} onSelectNode={vi.fn()} />);

    expect(screen.getByText('No nodes in this flow.')).toBeInTheDocument();
  });
});
