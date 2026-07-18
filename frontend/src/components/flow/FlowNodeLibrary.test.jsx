import { fireEvent, render, screen } from '@testing-library/react';
import { describe, expect, it, vi } from 'vitest';
import { FlowNodeLibrary } from './FlowNodeLibrary.jsx';

describe('FlowNodeLibrary', () => {
  it('filters node types and adds the selected type', () => {
    const onAddNode = vi.fn();
    render(<FlowNodeLibrary disabled={false} onAddNode={onAddNode} />);

    expect(screen.getAllByRole('button', { name: /add/i })).toHaveLength(5);
    fireEvent.change(screen.getByPlaceholderText('Filter node types…'), {
      target: { value: 'approval' },
    });

    expect(screen.getByRole('button', { name: 'Add Human Approval Gate' })).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Add AI Executor' })).not.toBeInTheDocument();

    fireEvent.click(screen.getByRole('button', { name: 'Add Human Approval Gate' }));
    expect(onAddNode).toHaveBeenCalledWith('human_approval');
  });

  it('keeps node types visible but disables add actions in readonly mode', () => {
    render(<FlowNodeLibrary disabled onAddNode={vi.fn()} />);

    expect(screen.getByRole('button', { name: 'Add AI Executor' })).toBeDisabled();
    expect(screen.getByRole('button', { name: 'Add Stop Flow' })).toBeDisabled();
  });
});
