import { render, screen } from '@testing-library/react';
import { describe, expect, it, vi } from 'vitest';
import type { FC } from 'react';

import { FlowNode } from './FlowNode';

vi.mock('reactflow', async () => {
  const actual = await vi.importActual<typeof import('reactflow')>('reactflow');
  type HandleProps = {
    className?: string;
    id?: string;
    isConnectableEnd?: boolean;
    isConnectableStart?: boolean;
    position?: string;
    style?: Record<string, unknown>;
    title?: string;
    type: string;
  };
  const Handle: FC<HandleProps> = ({ className = '', id, isConnectableEnd, isConnectableStart, position, title, type }) => (
    <span
      className={className}
      data-handle-id={id ?? ''}
      data-handle-position={position}
      data-handle-type={type}
      data-is-connectable-end={String(isConnectableEnd)}
      data-is-connectable-start={String(isConnectableStart)}
      data-testid={`handle-${id ?? type}`}
      title={title}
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

  it('marks connection target candidates while a connection is being dragged', () => {
    const { container } = render(
      <FlowNode
        id="target"
        selected={false}
        type="flowNode"
        zIndex={0}
        isConnectable
        xPos={0}
        yPos={0}
        dragging={false}
        data={{
          id: 'target',
          title: 'Target',
          nodeKind: 'ai',
          edgeDirection: 'TB',
          connectionTargetState: 'available',
        }}
      />,
    );

    expect(container.firstElementChild).toHaveClass('is-connection-target-available');
    expect(screen.getByTestId('handle-main-target')).toHaveClass('flow-node-handle-connection-candidate');
    expect(screen.getByTestId('handle-rework-target')).toHaveClass('flow-node-handle-connection-candidate');
    expect(screen.getByTestId('handle-loop-target')).toHaveClass('flow-node-handle-connection-candidate');
    expect(screen.getByTestId('handle-main-source')).toHaveClass('flow-node-handle-connection-candidate');
    expect(screen.getByTestId('handle-rework-source')).toHaveClass('flow-node-handle-connection-candidate');
    expect(screen.getByTestId('handle-loop-source')).toHaveClass('flow-node-handle-connection-candidate');
  });

  it('marks an existing connection target and names the occupied route on its handles', () => {
    const { container } = render(
      <FlowNode
        id="target"
        selected={false}
        type="flowNode"
        zIndex={0}
        isConnectable
        xPos={0}
        yPos={0}
        dragging={false}
        data={{
          id: 'target',
          title: 'Target',
          nodeKind: 'ai',
          connectionTargetState: 'existing',
          connectionExistingRoutes: ['on_success'],
        }}
      />,
    );

    expect(container.firstElementChild).toHaveClass('is-connection-target-existing');
    expect(screen.getByTestId('handle-main-target')).toHaveClass('flow-node-handle-connection-existing');
    expect(screen.getByTestId('handle-main-target')).toHaveAttribute('title', 'Already connected: on_success');
  });

  it('dims handles on nodes that cannot receive the dragged connection', () => {
    const { container } = render(
      <FlowNode
        id="source"
        selected={false}
        type="flowNode"
        zIndex={0}
        isConnectable
        xPos={0}
        yPos={0}
        dragging={false}
        data={{
          id: 'source',
          title: 'Source',
          nodeKind: 'ai',
          connectionTargetState: 'unavailable',
        }}
      />,
    );

    expect(container.firstElementChild).toHaveClass('is-connection-target-unavailable');
    expect(screen.getByTestId('handle-main-target')).toHaveClass('flow-node-handle-connection-unavailable');
  });

  it('allows every visible handle to start and receive loose editor connections', () => {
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

    for (const handleId of [
      'main-target',
      'rework-target',
      'loop-target',
      'rework-source',
      'loop-source',
      'main-source',
    ]) {
      const handle = screen.getByTestId(`handle-${handleId}`);
      expect(handle).toHaveAttribute('data-is-connectable-start', 'true');
      expect(handle).toHaveAttribute('data-is-connectable-end', 'true');
    }
  });
});
