import { render, screen } from '@testing-library/react';
import { describe, expect, it, vi } from 'vitest';
import { FlowEdge } from './FlowEdge.jsx';

vi.mock('reactflow', () => ({
  BaseEdge: ({ id, path }) => <span data-testid={id} data-path={path} />,
  EdgeLabelRenderer: ({ children }) => <>{children}</>,
  getSmoothStepPath: () => ['M 0,0 L 1,1', 0, 0],
  Position: {
    Bottom: 'bottom',
    Left: 'left',
    Right: 'right',
    Top: 'top',
  },
}));

function renderBackwardEdge(id, parallelEdgeIndex) {
  render(
    <FlowEdge
      id={id}
      sourceX={360}
      sourceY={120}
      targetX={120}
      targetY={120}
      sourcePosition="right"
      targetPosition="left"
      markerEnd="url(#arrow)"
      data={{
        label: id,
        parallelEdgeIndex,
        parallelEdgeCount: 2,
      }}
    />,
  );
}

describe('FlowEdge', () => {
  it('renders parallel backward loops with separate paths', () => {
    renderBackwardEdge('first-loop', 0);
    renderBackwardEdge('second-loop', 1);

    const firstPath = screen.getByTestId('first-loop').dataset.path;
    const secondPath = screen.getByTestId('second-loop').dataset.path;

    expect(firstPath).toBeTruthy();
    expect(secondPath).toBeTruthy();
    expect(secondPath).not.toBe(firstPath);
  });
});
