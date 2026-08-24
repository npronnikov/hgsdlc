/**
 * Перенос frontend/src/components/flow/FlowEdge.test.jsx.
 *
 * v1-контракт 1:1: для двух параллельных backward-рёбер (parallelEdgeIndex 0/1)
 * компонент должен рендерить два разных пути (loop-back geometry), не одинаковых.
 *
 * ReactFlow здесь замокирован заглушками, чтобы тестировать только нашу логику
 * построения пути (buildLoopBackPath) — без реального DOM-react-flow.
 */
import { describe, expect, it, vi } from 'vitest';
import { render, screen } from '@testing-library/react';
import type { FC, ReactElement, ReactNode } from 'react';
import { Position } from 'reactflow';

import { FlowEdge, buildReworkAvoidancePath } from './FlowEdge';

vi.mock('reactflow', async () => {
  const actual = await vi.importActual<typeof import('reactflow')>('reactflow');
  type BaseEdgeProps = { id?: string; markerEnd?: string; path?: string };
  type EdgeLabelRendererProps = { children?: ReactNode };
  const BaseEdge: FC<BaseEdgeProps> = ({ id, markerEnd, path }) => (
    <path data-testid={id} data-marker-end={markerEnd} data-path={path} />
  );
  const EdgeLabelRenderer: FC<EdgeLabelRendererProps> = ({ children }) => <>{children}</>;
  return {
    ...actual,
    BaseEdge,
    EdgeLabelRenderer,
    getSmoothStepPath: () => ['M 0,0 L 1,1', 0, 0],
  };
});

function renderEdge(edge: ReactElement): void {
  const svg = document.createElementNS('http://www.w3.org/2000/svg', 'svg');
  document.body.append(svg);
  render(edge, { container: svg as unknown as HTMLElement });
}

function renderBackwardEdge(id: string, parallelEdgeIndex: number): void {
  renderEdge(
    <FlowEdge
      id={id}
      source="node-a"
      target="node-b"
      sourceX={360}
      sourceY={120}
      targetX={120}
      targetY={120}
      sourcePosition={Position.Right}
      targetPosition={Position.Left}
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

  it('routes avoided vertical rework loops from side handles and separates parallel paths', () => {
    const first = buildReworkAvoidancePath({
      sourceX: 30,
      sourceY: 360,
      targetX: 30,
      targetY: 100,
      isVerticalFlow: true,
      parallelEdgeIndex: 0,
      nodeBounds: [
        { x: 30, y: 30, width: 300, height: 104 },
        { x: 30, y: 290, width: 300, height: 104 },
        { x: 370, y: 520, width: 300, height: 104 },
      ],
    });
    const second = buildReworkAvoidancePath({
      sourceX: 30,
      sourceY: 360,
      targetX: 30,
      targetY: 100,
      isVerticalFlow: true,
      parallelEdgeIndex: 1,
      nodeBounds: [
        { x: 30, y: 30, width: 300, height: 104 },
        { x: 30, y: 290, width: 300, height: 104 },
        { x: 370, y: 520, width: 300, height: 104 },
      ],
    });

    expect(first.path).toBe('M 30,360 L -34,360 L -34,100 L 30,100');
    expect(second.path).toBe('M 30,360 L -70,360 L -70,100 L 30,100');
    expect(first.path).not.toContain('L 394,');
    expect(second.path).not.toBe(first.path);
  });

  it('routes vertical rework edges through the left lane even when another node is farther left', () => {
    const edge = buildReworkAvoidancePath({
      sourceX: 380,
      sourceY: 308,
      targetX: 380,
      targetY: 64,
      isVerticalFlow: true,
      parallelEdgeIndex: 0,
      nodeBounds: [
        { x: 0, y: 900, width: 300, height: 104 },
        { x: 380, y: 0, width: 300, height: 104 },
        { x: 380, y: 244, width: 300, height: 104 },
      ],
    });

    expect(edge.path).toBe('M 380,308 L 316,308 L 316,64 L 380,64');
  });

  it('renders left-side rework handles through the left lane', () => {
    renderEdge(
      <FlowEdge
        id="rework-left"
        source="review"
        target="implement"
        sourceX={30}
        sourceY={360}
        targetX={30}
        targetY={100}
        sourcePosition={Position.Left}
        targetPosition={Position.Left}
        markerEnd="url(#arrow)"
        data={{
          label: 'on_rework',
          routeType: 'rework',
          avoidNodeOverlap: true,
          nodeBounds: [
            { x: 30, y: 30, width: 300, height: 104 },
            { x: 30, y: 290, width: 300, height: 104 },
          ],
        }}
      />,
    );

    expect(screen.getByTestId('rework-left').dataset.path).toBe('M 30,360 L -34,360 L -34,100 L 30,100');
  });

  it('renders right-side rework handles through the right lane', () => {
    renderEdge(
      <FlowEdge
        id="rework-right"
        source="review"
        target="implement"
        sourceX={330}
        sourceY={360}
        targetX={330}
        targetY={100}
        sourcePosition={Position.Right}
        targetPosition={Position.Right}
        markerEnd="url(#arrow)"
        data={{
          label: 'on_rework',
          routeType: 'rework',
          avoidNodeOverlap: true,
          nodeBounds: [
            { x: 30, y: 30, width: 300, height: 104 },
            { x: 30, y: 290, width: 300, height: 104 },
          ],
        }}
      />,
    );

    expect(screen.getByTestId('rework-right').dataset.path).toBe('M 330,360 L 394,360 L 394,100 L 330,100');
  });

  it('renders right-side custom handles through the right lane', () => {
    renderEdge(
      <FlowEdge
        id="custom-right"
        source="router"
        target="implement"
        sourceX={330}
        sourceY={360}
        targetX={330}
        targetY={100}
        sourcePosition={Position.Right}
        targetPosition={Position.Right}
        markerEnd="url(#arrow)"
        data={{
          label: 'on_bad_spec',
          routeType: 'custom',
          avoidNodeOverlap: true,
          nodeBounds: [
            { x: 30, y: 30, width: 300, height: 104 },
            { x: 30, y: 290, width: 300, height: 104 },
          ],
        }}
      />,
    );

    expect(screen.getByTestId('custom-right').dataset.path).toBe('M 330,360 L 394,360 L 394,100 L 330,100');
  });

  it('renders an explicit arrow marker for rework edges', () => {
    renderEdge(
      <FlowEdge
        id="rework-left"
        source="review"
        target="implement"
        sourceX={30}
        sourceY={360}
        targetX={30}
        targetY={100}
        sourcePosition={Position.Left}
        targetPosition={Position.Left}
        data={{
          label: 'on_rework',
          routeType: 'rework',
          avoidNodeOverlap: true,
          nodeBounds: [
            { x: 30, y: 30, width: 300, height: 104 },
            { x: 30, y: 290, width: 300, height: 104 },
          ],
        }}
      />,
    );

    expect(screen.getByTestId('rework-left').dataset.markerEnd).toBe('url(#flow-edge-marker-rework-left)');
    const marker = screen.getByTestId('flow-edge-marker-rework-left');

    expect(marker).toBeInTheDocument();
    expect(marker).toHaveAttribute('markerUnits', 'userSpaceOnUse');
    expect(marker).toHaveAttribute('markerWidth', '8');
    expect(marker).toHaveAttribute('markerHeight', '8');
  });

  it('renders a tooltip on a highlighted existing connection', () => {
    renderEdge(
      <FlowEdge
        id="existing-success"
        source="source"
        target="target"
        sourceX={0}
        sourceY={0}
        targetX={0}
        targetY={100}
        sourcePosition={Position.Bottom}
        targetPosition={Position.Top}
        data={{
          label: 'on_success',
          existingConnectionTooltip: 'Already connected: on_success',
        }}
      />,
    );

    expect(document.querySelector('svg title')).toHaveTextContent('Already connected: on_success');
    expect(screen.getByText('on_success')).toHaveAttribute('title', 'Already connected: on_success');
  });
});
