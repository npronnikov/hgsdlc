import { render, screen } from '@testing-library/react';
import { describe, expect, it, vi } from 'vitest';
import type { FC } from 'react';

import { FlowNode } from './FlowNode';

vi.mock('reactflow', async () => {
  const actual = await vi.importActual<typeof import('reactflow')>('reactflow');
  type HandleProps = {
    className?: string;
    id?: string;
    position?: string;
    style?: Record<string, unknown>;
    type: string;
  };
  const Handle: FC<HandleProps> = ({ className = '', id, position, type }) => (
    <span
      className={className}
      data-handle-id={id ?? ''}
      data-handle-position={position}
      data-handle-type={type}
      data-testid={`handle-${id ?? type}`}
    />
  );
  return {
    ...actual,
    Handle,
  };
});

describe('FlowNode', () => {
  it('renders main handles top-bottom and rework handles on the left in top-bottom layout', () => {
    render(
      <FlowNode
        id="review"
        selected={false}
        type="flowNode"
        zIndex={0}
        isConnectable
        xPos={0}
        yPos={0}
        dragging={false}
        data={{
          id: 'review',
          title: 'Review',
          nodeKind: 'human_approval',
          edgeDirection: 'TB',
        }}
      />,
    );

    expect(screen.getByTestId('handle-main-source')).toHaveAttribute('data-handle-position', 'bottom');
    expect(screen.getByTestId('handle-main-target')).toHaveAttribute('data-handle-position', 'top');
    expect(screen.getByTestId('handle-rework-source')).toHaveAttribute('data-handle-position', 'left');
    expect(screen.getByTestId('handle-rework-target')).toHaveAttribute('data-handle-position', 'left');
  });

  it('defaults main handles to top-bottom when edge direction is missing', () => {
    render(
      <FlowNode
        id="review"
        selected={false}
        type="flowNode"
        zIndex={0}
        isConnectable
        xPos={0}
        yPos={0}
        dragging={false}
        data={{
          id: 'review',
          title: 'Review',
          nodeKind: 'human_approval',
        }}
      />,
    );

    expect(screen.getByTestId('handle-main-source')).toHaveAttribute('data-handle-position', 'bottom');
    expect(screen.getByTestId('handle-main-target')).toHaveAttribute('data-handle-position', 'top');
    expect(screen.getByTestId('handle-rework-source')).toHaveAttribute('data-handle-position', 'left');
    expect(screen.getByTestId('handle-rework-target')).toHaveAttribute('data-handle-position', 'left');
  });

  it('colors side handles by the route type currently using them', () => {
    render(
      <FlowNode
        id="review"
        selected={false}
        type="flowNode"
        zIndex={0}
        isConnectable
        xPos={0}
        yPos={0}
        dragging={false}
        data={{
          id: 'review',
          title: 'Review',
          nodeKind: 'human_approval',
          edgeDirection: 'TB',
          handleRouteTypes: {
            loopSource: 'rework',
            loopTarget: 'main',
            reworkSource: 'main',
            reworkTarget: 'rework',
          },
        }}
      />,
    );

    expect(screen.getByTestId('handle-loop-source')).toHaveClass('flow-node-handle-rework');
    expect(screen.getByTestId('handle-loop-target')).toHaveClass('flow-node-handle-main');
    expect(screen.getByTestId('handle-rework-source')).toHaveClass('flow-node-handle-main');
    expect(screen.getByTestId('handle-rework-target')).toHaveClass('flow-node-handle-rework');
  });

  it('marks custom route nodes and handles with a grey custom class', () => {
    const { container } = render(
      <FlowNode
        id="router"
        selected={false}
        type="flowNode"
        zIndex={0}
        isConnectable
        xPos={0}
        yPos={0}
        dragging={false}
        data={{
          id: 'router',
          title: 'Router',
          nodeKind: 'ai',
          edgeDirection: 'TB',
          handleRouteTypes: {
            loopSource: 'custom',
            loopTarget: 'custom',
          },
        }}
      />,
    );

    expect(container.firstElementChild).toHaveClass('flow-node-has-custom-route');
    expect(screen.getByTestId('handle-loop-source')).toHaveClass('flow-node-handle-custom');
    expect(screen.getByTestId('handle-loop-target')).toHaveClass('flow-node-handle-custom');
  });
});
