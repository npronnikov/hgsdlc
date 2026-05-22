import { render, screen } from '@testing-library/react';
import { describe, expect, it, vi } from 'vitest';
import type { CSSProperties, FC } from 'react';

import { FlowNode } from './FlowNode';
import 'reactflow/dist/style.css';
import '../../../styles/styles.css';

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
  const Handle: FC<HandleProps> = ({ className = '', id, isConnectableEnd, isConnectableStart, position, style, title, type }) => (
    <span
      className={`react-flow__handle ${className}`}
      data-handle-id={id ?? ''}
      data-handle-position={position}
      data-handle-type={type}
      data-is-connectable-end={String(isConnectableEnd)}
      data-is-connectable-start={String(isConnectableStart)}
      data-testid={`handle-${id ?? type}`}
      style={style as CSSProperties}
      title={title}
    />
  );
  return {
    ...actual,
    Handle,
  };
});

describe('FlowNode', () => {
  it('renders an invalid node with a visible validation error count', () => {
    const { container } = render(
      <FlowNode
        id="broken"
        selected={false}
        type="flowNode"
        zIndex={0}
        isConnectable
        xPos={0}
        yPos={0}
        dragging={false}
        data={{
          id: 'broken',
          title: 'Broken node',
          nodeKind: 'ai',
          validationErrorCount: 2,
        }}
      />,
    );

    expect(container.firstElementChild).toHaveClass('is-invalid');
    expect(screen.getByText('2')).toHaveClass('flow-node-validation-badge');
    expect(screen.getByRole('status', { name: '2 problems' })).toBeInTheDocument();
  });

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
    expect(screen.getByTestId('handle-main-source')).toHaveClass('flow-node-handle-unused');
    expect(screen.getByTestId('handle-main-target')).toHaveClass('flow-node-handle-unused');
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

  it('highlights the target node without showing empty connection points while dragging', () => {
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
    for (const handleId of [
      'main-target',
      'rework-target',
      'loop-target',
      'main-source',
      'rework-source',
      'loop-source',
    ]) {
      const handle = screen.getByTestId(`handle-${handleId}`);
      expect(handle).toHaveClass('flow-node-handle-unused');
      expect(handle).not.toHaveClass('flow-node-handle-connection-candidate');
    }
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
          connectionInProgress: true,
          connectionTargetState: 'existing',
          connectionExistingRoutes: ['on_success'],
          handleRouteTypes: {
            mainTarget: 'main',
          },
        }}
      />,
    );

    expect(container.firstElementChild).toHaveClass('is-connection-target-existing');
    expect(screen.getByTestId('handle-main-target')).toHaveClass('flow-node-handle-connection-existing');
    expect(screen.getByTestId('handle-main-target')).toHaveAttribute('title', 'Already connected: on_success');
    const targetHandle = screen.getByTestId('handle-easy-connect-target');
    expect(targetHandle).toHaveAttribute('data-is-connectable-end', 'true');
    expect(getComputedStyle(targetHandle).pointerEvents).toBe('all');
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
          connectionInProgress: true,
          connectionTargetState: 'unavailable',
        }}
      />,
    );

    expect(container.firstElementChild).toHaveClass('is-connection-target-unavailable');
    expect(screen.getByTestId('handle-main-target')).toHaveClass('flow-node-handle-unused');
    expect(screen.getByTestId('handle-main-target')).not.toHaveClass('flow-node-handle-connection-unavailable');
    expect(screen.getByTestId('handle-easy-connect-source')).toHaveAttribute('data-is-connectable-start', 'false');
    const targetHandle = screen.getByTestId('handle-easy-connect-target');
    expect(targetHandle).toHaveAttribute('data-is-connectable-end', 'false');
    expect(getComputedStyle(targetHandle).pointerEvents).toBe('none');
  });

  it('uses the node body for new connections and exposes a dedicated drag grip', () => {
    const { container } = render(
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

    expect(container.querySelector('.flow-node-header')).not.toHaveClass('flow-node-drag-handle');
    expect(screen.getByTitle('Move node')).toHaveClass('flow-node-drag-handle');
    const sourceHandle = screen.getByTestId('handle-easy-connect-source');
    expect(sourceHandle).toHaveClass('flow-node-easy-connect-handle');
    expect(sourceHandle).toHaveAttribute('data-is-connectable-start', 'true');
    expect(sourceHandle).toHaveAttribute('data-is-connectable-end', 'false');
    const sourceHandleStyle = getComputedStyle(sourceHandle);
    expect(sourceHandleStyle.height).toBe('100%');
    expect(sourceHandleStyle.opacity).toBe('0');
    expect(sourceHandleStyle.pointerEvents).toBe('all');
    expect(sourceHandleStyle.width).toBe('100%');
    expect(screen.getByTestId('handle-easy-connect-target')).toHaveAttribute('data-is-connectable-start', 'false');
    expect(screen.getByTestId('handle-easy-connect-target')).toHaveAttribute('data-is-connectable-end', 'false');

    for (const handleId of [
      'main-target',
      'rework-target',
      'loop-target',
      'rework-source',
      'loop-source',
      'main-source',
    ]) {
      const handle = screen.getByTestId(`handle-${handleId}`);
      expect(handle).toHaveAttribute('data-is-connectable-start', 'false');
      expect(handle).toHaveAttribute('data-is-connectable-end', 'false');
    }
  });

  it('switches the node body from a source to an eligible target during connection drag', () => {
    render(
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
          connectionInProgress: true,
          connectionTargetState: 'available',
        }}
      />,
    );

    const sourceHandle = screen.getByTestId('handle-easy-connect-source');
    const targetHandle = screen.getByTestId('handle-easy-connect-target');
    expect(sourceHandle).toHaveAttribute('data-is-connectable-start', 'false');
    expect(getComputedStyle(sourceHandle).pointerEvents).toBe('none');
    expect(targetHandle).toHaveAttribute('data-is-connectable-end', 'true');
    expect(getComputedStyle(targetHandle).pointerEvents).toBe('all');
  });

  it('does not advertise the drag grip when the graph is read-only', () => {
    render(
      <FlowNode
        id="readonly"
        selected={false}
        type="flowNode"
        zIndex={0}
        isConnectable={false}
        xPos={0}
        yPos={0}
        dragging={false}
        data={{
          id: 'readonly',
          title: 'Read only',
          nodeKind: 'ai',
        }}
      />,
    );

    expect(screen.queryByTitle('Move node')).not.toBeInTheDocument();
  });
});
