import { render, screen } from '@testing-library/react';
import type { FC, ReactElement, ReactNode } from 'react';
import { Position } from 'reactflow';
import { describe, expect, it, vi } from 'vitest';

import { FlowEdge } from './FlowEdge';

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

describe('FlowEdge', () => {
  it('renders precomputed routing geometry without graph-wide routing in the component', () => {
    renderEdge(
      <FlowEdge
        id="precomputed-feedback"
        source="late"
        target="early"
        sourceX={330}
        sourceY={500}
        targetX={330}
        targetY={100}
        sourcePosition={Position.Right}
        targetPosition={Position.Right}
        data={{
          label: 'on_rework',
          routeType: 'rework',
          avoidNodeOverlap: true,
          nodeBounds: [{ x: 500, y: 200, width: 300, height: 104 }],
          geometry: {
            points: [
              { x: 330, y: 500 },
              { x: 720, y: 500 },
              { x: 720, y: 100 },
              { x: 330, y: 100 },
            ],
            labelPosition: { x: 500, y: 486 },
            side: 'right',
            lane: 1,
          },
        }}
      />,
    );

    expect(screen.getByTestId('precomputed-feedback').dataset.path)
      .toBe('M 330,500 L 720,500 L 720,100 L 330,100');
    expect(screen.getByText('on_rework')).toHaveStyle({
      transform: 'translate(-50%, -50%) translate(500px, 486px)',
    });
  });

  it('snaps precomputed feedback geometry to moving handles without rerouting the graph', () => {
    renderEdge(
      <FlowEdge
        id="moving-feedback"
        source="late"
        target="early"
        sourceX={430}
        sourceY={550}
        targetX={330}
        targetY={100}
        sourcePosition={Position.Right}
        targetPosition={Position.Right}
        data={{
          routeType: 'rework',
          geometry: {
            points: [{ x: 330, y: 500 }, { x: 720, y: 500 }, { x: 720, y: 100 }, { x: 330, y: 100 }],
          },
        }}
      />,
    );

    expect(screen.getByTestId('moving-feedback').dataset.path)
      .toBe('M 430,550 L 720,550 L 720,100 L 330,100');
  });

  it('snaps precomputed forward geometry to freshly measured handles', () => {
    renderEdge(
      <FlowEdge
        id="measured-forward"
        source="decision"
        target="inline"
        sourceX={512}
        sourceY={106}
        targetX={682}
        targetY={302}
        sourcePosition={Position.Bottom}
        targetPosition={Position.Top}
        data={{
          label: 'on_inline',
          routeType: 'custom',
          routingKind: 'forward',
          geometry: {
            points: [
              { x: 510, y: 104 },
              { x: 510, y: 204 },
              { x: 680, y: 204 },
              { x: 680, y: 300 },
            ],
          },
        }}
      />,
    );

    expect(screen.getByTestId('measured-forward').dataset.path)
      .toBe('M 512,106 L 512,204 L 682,204 L 682,302');
  });

  it('snaps subpixel geometry endpoints exactly to handles without moving an allocated label', () => {
    renderEdge(
      <FlowEdge
        id="subpixel-feedback"
        source="late"
        target="early"
        sourceX={330}
        sourceY={500}
        targetX={330}
        targetY={100}
        sourcePosition={Position.Right}
        targetPosition={Position.Right}
        label="on_rework"
        data={{
          label: 'on_rework',
          routeType: 'rework',
          geometry: {
            points: [
              { x: 330.5, y: 500.5 },
              { x: 720, y: 500.5 },
              { x: 720, y: 100.5 },
              { x: 330.5, y: 100.5 },
            ],
            labelPosition: { x: 500, y: 486 },
          },
        }}
      />,
    );

    expect(screen.getByTestId('subpixel-feedback').dataset.path)
      .toBe('M 330,500 L 720,500 L 720,100 L 330,100');
    expect(screen.getByText('on_rework')).toHaveStyle({
      transform: 'translate(-50%, -50%) translate(500px, 486px)',
    });
  });

  it('keeps malformed backward fallback loops visually separate', () => {
    const renderFallback = (id: string, parallelEdgeIndex: number): void => renderEdge(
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
        data={{ parallelEdgeIndex }}
      />,
    );
    renderFallback('first-loop', 0);
    renderFallback('second-loop', 1);

    expect(screen.getByTestId('first-loop').dataset.path).toBeTruthy();
    expect(screen.getByTestId('second-loop').dataset.path)
      .not.toBe(screen.getByTestId('first-loop').dataset.path);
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
        data={{ label: 'on_rework', routeType: 'rework' }}
      />,
    );

    expect(screen.getByTestId('rework-left').dataset.markerEnd).toBe('url(#flow-edge-marker-rework-left)');
    expect(screen.getByTestId('flow-edge-marker-rework-left')).toHaveAttribute('markerUnits', 'userSpaceOnUse');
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
